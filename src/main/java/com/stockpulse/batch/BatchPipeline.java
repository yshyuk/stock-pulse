package com.stockpulse.batch;

import com.stockpulse.analysis.AnalysisResult;
import com.stockpulse.analysis.ReportAnalyzer;
import com.stockpulse.calendar.KrxCalendar;
import com.stockpulse.collector.CollectionResult;
import com.stockpulse.collector.CollectorService;
import com.stockpulse.config.StockPulseProperties;
import com.stockpulse.credential.CredentialExpiryChecker;
import com.stockpulse.domain.Disclosure;
import com.stockpulse.domain.RawData;
import com.stockpulse.domain.Report;
import com.stockpulse.domain.StockMetric;
import com.stockpulse.market.DailyMarketSnapshot;
import com.stockpulse.market.MarketStage;
import com.stockpulse.notification.AlertForm;
import com.stockpulse.notification.NotificationMessage;
import com.stockpulse.notification.NotificationService;
import com.stockpulse.processor.DisclosureProcessor;
import com.stockpulse.processor.MetricProcessor;
import com.stockpulse.intraday.review.IntradayReviewReporter;
import com.stockpulse.plan.MarketContext;
import com.stockpulse.plan.PlanStage;
import com.stockpulse.plan.TradingPlan;
import com.stockpulse.plan.dispatch.DispatchResult;
import com.stockpulse.plan.dispatch.PlanDispatcher;
import com.stockpulse.report.ReportService;
import com.stockpulse.report.dispatch.ReportDispatchResult;
import com.stockpulse.report.dispatch.ReportDispatcher;
import com.stockpulse.report.dispatch.ReportPayloadBuilder;
import com.stockpulse.screening.ScreeningResult;
import com.stockpulse.screening.ScreeningStage;
import com.stockpulse.storage.ReportStore;
import com.stockpulse.timeseries.DailyStockSnapshot;
import com.stockpulse.timeseries.SnapshotService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * Orchestrates the dawn pipeline as a single pass:
 *
 * <pre>
 *   collect -> process -> [empty-run guard] -> render report -> (analyze) -> store
 *           -> plan hand-off -> report hand-off -> notify
 * </pre>
 *
 * <p>The empty-run guard is what stops a misconfigured run from succeeding quietly: no prices on
 * a trading day fails the batch, no prices on a weekend exits without a report.
 *
 * <p>On success it broadcasts a SUCCESS notification with the report; on any failure it
 * broadcasts a FAILURE notification (no silent failures) and rethrows so the caller can
 * exit with a non-zero code.
 */
@Slf4j
@Component
public class BatchPipeline {

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    /** The market's calendar: "today" for the report hand-off is the KST date. */
    private static final ZoneId KST = ZoneId.of("Asia/Seoul");

    /** How long before the holiday list runs out to start saying so. */
    private static final int CALENDAR_NOTICE_DAYS = 14;

    private final CredentialExpiryChecker credentialExpiryChecker;
    private final CollectorService collectorService;
    private final MetricProcessor metricProcessor;
    private final DisclosureProcessor disclosureProcessor;
    private final SnapshotService snapshotService;
    private final EmptyRunPolicy emptyRunPolicy;
    private final MarketStage marketStage;
    private final PlanStage planStage;
    private final PlanDispatcher planDispatcher;
    private final IntradayReviewReporter intradayReviewReporter;
    private final ScreeningStage screeningStage;
    private final ReportService reportService;
    private final ReportAnalyzer reportAnalyzer;
    private final ReportPayloadBuilder reportPayloadBuilder;
    private final ReportDispatcher reportDispatcher;
    private final List<ReportStore> reportStores;
    private final NotificationService notificationService;
    private final StockPulseProperties properties;
    private final Clock clock;

    public BatchPipeline(CredentialExpiryChecker credentialExpiryChecker,
                         CollectorService collectorService,
                         MetricProcessor metricProcessor,
                         DisclosureProcessor disclosureProcessor,
                         SnapshotService snapshotService,
                         EmptyRunPolicy emptyRunPolicy,
                         MarketStage marketStage,
                         PlanStage planStage,
                         PlanDispatcher planDispatcher,
                         IntradayReviewReporter intradayReviewReporter,
                         ScreeningStage screeningStage,
                         ReportService reportService,
                         ReportAnalyzer reportAnalyzer,
                         ReportPayloadBuilder reportPayloadBuilder,
                         ReportDispatcher reportDispatcher,
                         List<ReportStore> reportStores,
                         NotificationService notificationService,
                         StockPulseProperties properties,
                         Clock clock) {
        this.credentialExpiryChecker = credentialExpiryChecker;
        this.collectorService = collectorService;
        this.metricProcessor = metricProcessor;
        this.disclosureProcessor = disclosureProcessor;
        this.snapshotService = snapshotService;
        this.emptyRunPolicy = emptyRunPolicy;
        this.marketStage = marketStage;
        this.planStage = planStage;
        this.planDispatcher = planDispatcher;
        this.intradayReviewReporter = intradayReviewReporter;
        this.screeningStage = screeningStage;
        this.reportService = reportService;
        this.reportAnalyzer = reportAnalyzer;
        this.reportPayloadBuilder = reportPayloadBuilder;
        this.reportDispatcher = reportDispatcher;
        this.reportStores = reportStores;
        this.notificationService = notificationService;
        this.properties = properties;
        this.clock = clock;
    }

    /**
     * Runs the whole pipeline once.
     *
     * @throws Exception if any stage fails (after a FAILURE notification has been sent)
     */
    public void run() throws Exception {
        run(LocalDate.now(clock));
    }

    /**
     * Runs the whole pipeline once for an explicit run date. A re-run for a past date
     * (via {@code --stockpulse.run-date}) re-computes and upserts that day's snapshots
     * and report idempotently.
     *
     * @throws Exception if any stage fails (after a FAILURE notification has been sent)
     */
    public void run(LocalDate runDate) throws Exception {
        Instant start = Instant.now();
        log.info("==== StockPulse batch pipeline START (runDate={}) ====", runDate);
        try {
            // 0) credentials: advance notice, before anything that could fail because of one.
            //    Runs on every day including weekends — a key expiring on a Saturday still needs
            //    the same lead time, and this has nothing to do with whether the market opened.
            notifyCredentialWarnings(runDate);

            // 1) collect
            CollectionResult collected = collectorService.collectAll(runDate);
            List<RawData> raw = collected.items();
            boolean degraded = collected.hasRequiredFailure();

            // 2) process (objective metrics + disclosures)
            List<StockMetric> metrics = metricProcessor.process(raw);
            List<Disclosure> disclosures = disclosureProcessor.process(raw);

            // 2a) no prices at all? Decide BEFORE doing any further work. A run that collected
            //     nothing must never look like a normal run — that is exactly how hard-coded
            //     sample data once reached a production report unnoticed.
            switch (emptyRunPolicy.decide(runDate, metrics.size())) {
                case SKIP -> {
                    // Prices may well have been collected — the KRX source walks back to the
                    // last real session — but a non-trading day has no report to make, and
                    // storing another copy of that session under today's date would corrupt
                    // the time series.
                    log.info("==== StockPulse batch SKIPPED: {} is a non-trading day "
                            + "({} price metric(s) discarded) ====", runDate, metrics.size());
                    return;
                }
                case FAIL -> throw new IllegalStateException(
                        "No price data collected for trading day " + runDate + " — "
                                + noPriceCause(collected)
                                + " Collected " + raw.size() + " raw item(s) from all sources.");
                case PROCEED -> { /* normal path */ }
            }

            // 2b) time-series: upsert daily snapshots + derived metrics (idempotent on runDate)
            List<DailyStockSnapshot> snapshots = snapshotService.record(runDate, metrics);

            // 2b') market indicators: upsert index/FX/supply-demand snapshots + build plan context
            List<DailyMarketSnapshot> marketSnapshots = marketStage.recordFrom(runDate, raw);
            MarketContext marketContext = MarketContext.from(marketSnapshots);

            // 2c) plan: deterministic rule-based signal candidates (plan-only, no orders).
            //     Skipped when a required source failed (F-13) — no plan on untrustworthy data.
            //     Other plan failures are non-fatal (enrichment): the batch still succeeds.
            TradingPlan plan = degraded ? null : planStage.generateAndStore(runDate, snapshots, marketContext);
            if (degraded) {
                log.warn("[pipeline] degraded run (failed required sources: {}) — plan skipped",
                        collected.failedRequiredSources());
            }

            // 2d) screening: narrow what reaches the (token-billed) report and second-stage
            //      analysis. Cost control only — the plan stage above deliberately still sees
            //      every snapshot, so a capped report never silently drops a plan candidate.
            ScreeningResult screened = screeningStage.select(snapshots, metrics);

            // 3) render report (Markdown), then append market context / plan / intraday-review sections
            Report report = reportService.generate(screened.metrics(), disclosures, runDate);
            report = appendSection(report, screeningStage.summaryMarkdown(screened));
            report = appendSection(report, marketStage.summaryMarkdown(marketSnapshots));
            // M4 feedback loop: yesterday's intraday execution results in this morning's report.
            report = appendSection(report, intradayReviewReporter.morningSection(runDate));
            if (degraded) {
                report = withDegradedWarning(report, collected.failedRequiredSources());
            }
            if (plan != null) {
                report = withPlanSummary(report, planStage.summaryMarkdown(plan));
            }

            // 4) second-stage analysis seam (NoOp by default; Claude API when enabled).
            //    If analysis was performed, fold its text into the report so storage and
            //    notification carry it too.
            AnalysisResult analysis = reportAnalyzer.analyze(report);
            log.info("[pipeline] analysis performed={}", analysis.isPerformed());
            if (analysis.isPerformed()) {
                report = withAnalysis(report, analysis);
                // Attach the same analysis to the plan as an advisory (reference only; the
                // deterministic execution fields stay untouched). Enrichment — never fatal.
                if (plan != null) {
                    plan = planStage.attachAdvisory(plan, "claude", analysis.getAnalysis(), Instant.now(clock));
                }
            }

            // 5) store to all sinks (file + db). Only a required store's failure stops the run.
            List<String> storeFailures = storeReport(report);

            // 5b) hand the finished plan (advisory included, for audit) to the external execution
            //     consumer. Best-effort by design: a delivery failure means "no agent signals
            //     downstream today", never a failed batch and never a forced order.
            DispatchResult dispatch = planDispatcher.dispatch(plan);

            // 5c) hand the SAME report that was just stored to stock-api (daily PAPER strategy
            //     input). Result-confirming but never fatal: the outcome goes into the message below.
            ReportDispatchResult reportDispatch =
                    dispatchReport(runDate, degraded, collected.sessionDate(), report, screened);

            // 6) notify success — surfacing a failed hand-off, which is otherwise invisible
            notificationService.broadcast(successMessage(
                    report, screened, start, storeFailures, dispatch, reportDispatch));

            // 6b) partial failure: the report went to the own channel; also leave one line in the
            //     shared ops channel (a no-op when ops is not configured — the report already
            //     carries the warning).
            notifyPartialFailure(degraded, collected, storeFailures, dispatch);
            notifyCalendarRunningOut(runDate);

            log.info("==== StockPulse batch pipeline SUCCESS in {} ====", elapsed(start));
        } catch (Exception e) {
            log.error("==== StockPulse batch pipeline FAILED: {} ====", e.getMessage(), e);
            // Never fail silently.
            safeNotifyFailure(e, start);
            throw e;
        }
    }

    /**
     * Sends credential expiry warnings as their own message.
     *
     * <p>Deliberately not folded into the success notification: that one carries the whole report
     * and a line about a key would be lost in it. Never fatal — failing the batch because we
     * could not warn about a future problem would be its own bug.
     */
    private void notifyCredentialWarnings(LocalDate runDate) {
        try {
            List<String> warnings = credentialExpiryChecker.warnings(runDate);
            if (warnings.isEmpty()) {
                return;
            }
            notificationService.broadcast(NotificationMessage.builder()
                    .severity(NotificationMessage.Severity.WARNING)
                    .opsLevel(AlertForm.AlertLevel.DANGER)
                    .keyword("인증키 만료 예정")
                    .title("🔑 StockPulse 인증키 만료 예정")
                    .body(String.join("\n\n", warnings)
                            + "\n\n재발급: https://openapi.krx.co.kr (마이페이지 > API 인증키 신청)\n"
                            + "인증키 발급 후 '서비스 이용 > API 이용신청'까지 해야 실제로 호출됩니다.")
                    .build());
        } catch (Exception e) {
            log.error("[pipeline] credential expiry check failed: {}", e.getMessage(), e);
        }
    }

    /**
     * Step 5c. Decides whether the report may go out, then sends it. Every refusal is a SKIPPED
     * with a reason rather than a guess:
     * <ul>
     *   <li>degraded — the prices are untrustworthy, same rule as the plan (F-13)</li>
     *   <li>rerun of past date — the payload is keyed by TODAY ({@code pulse-<tradeDate>}), so a
     *       backfill would publish old data under today's report id</li>
     *   <li>session date unavailable — {@code dataAsOf} must be the session the prices came from,
     *       which only a source that knows it (KRX) can say; approximating it is wrong after holidays</li>
     * </ul>
     * Anything thrown here becomes FAILED — the batch never fails because of this hand-off.
     */
    private ReportDispatchResult dispatchReport(LocalDate runDate, boolean degraded, LocalDate sessionDate,
                                                Report report, ScreeningResult screened) {
        try {
            if (!reportDispatcher.isEnabled()) {
                return ReportDispatchResult.skipped(ReportDispatchResult.DISABLED);
            }
            LocalDate today = LocalDate.ofInstant(clock.instant(), KST);
            ReportDispatchResult skip = null;
            if (degraded) {
                skip = ReportDispatchResult.skipped("degraded");
            } else if (!runDate.equals(today)) {
                skip = ReportDispatchResult.skipped("rerun of past date");
            } else if (sessionDate == null) {
                skip = ReportDispatchResult.skipped("session date unavailable");
            }
            if (skip != null) {
                log.warn("[pipeline] report dispatch skipped: {} (runDate={}, today={}, session={})",
                        skip.reason(), runDate, today, sessionDate);
                return skip;
            }
            return reportDispatcher.dispatch(reportPayloadBuilder.build(report, screened, sessionDate, today));
        } catch (Exception e) {
            log.error("[pipeline] report dispatch failed: {}", e.getMessage(), e);
            return ReportDispatchResult.failed(0, e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    /**
     * Saves to every store. A required store's failure is thrown; an optional one's is returned as
     * "name — reason" so the caller can report it.
     */
    private List<String> storeReport(Report report) {
        List<String> failures = new ArrayList<>();
        for (ReportStore store : reportStores) {
            try {
                store.save(report);
            } catch (RuntimeException e) {
                if (store.isRequired()) {
                    throw e;
                }
                log.error("[pipeline] optional report store '{}' failed: {}", store.storeName(), e.getMessage(), e);
                failures.add(store.storeName() + " — " + e.getClass().getSimpleName() + ": " + e.getMessage());
            }
        }
        return failures;
    }

    /** Returns a copy of the report with an extra section appended (no-op for blank text). */
    private Report appendSection(Report report, String section) {
        if (section == null || section.isBlank()) {
            return report;
        }
        return Report.builder()
                .reportDate(report.getReportDate())
                .format(report.getFormat())
                .content(report.getContent() + section)
                .generatedAt(report.getGeneratedAt())
                .build();
    }

    /** Returns a copy of the report with a degraded-run warning section appended. */
    private Report withDegradedWarning(Report report, List<String> failedSources) {
        String warning = "\n\n---\n## ⚠️ 데이터 경고 (일부 소스 실패)\n\n"
                + "필수 데이터 소스가 실패해 이번 실행은 **degraded** 상태입니다. "
                + "신뢰할 수 없는 데이터로 플랜을 만들지 않도록 **오늘의 플랜은 생성되지 않았습니다**.\n\n"
                + "- 실패한 필수 소스: " + String.join(", ", failedSources) + "\n";
        return Report.builder()
                .reportDate(report.getReportDate())
                .format(report.getFormat())
                .content(report.getContent() + warning)
                .generatedAt(report.getGeneratedAt())
                .build();
    }

    /** Returns a copy of the report with the plan summary section appended. */
    private Report withPlanSummary(Report report, String summaryMarkdown) {
        String enriched = report.getContent() + summaryMarkdown;
        return Report.builder()
                .reportDate(report.getReportDate())
                .format(report.getFormat())
                .content(enriched)
                .generatedAt(report.getGeneratedAt())
                .build();
    }

    /** Returns a copy of the report with the second-stage analysis appended as a section. */
    private Report withAnalysis(Report report, AnalysisResult analysis) {
        String enriched = report.getContent()
                + "\n\n---\n## 2차 분석 (Claude)\n\n" + analysis.getAnalysis() + "\n";
        return Report.builder()
                .reportDate(report.getReportDate())
                .format(report.getFormat())
                .content(enriched)
                .generatedAt(report.getGeneratedAt())
                .build();
    }

    private NotificationMessage successMessage(Report report, ScreeningResult screened, Instant start,
                                               List<String> storeFailures, DispatchResult dispatch, ReportDispatchResult reportDispatch) {
        Path reportFile = Path.of(properties.getReportDir())
                .resolve(report.getReportDate().format(DATE) + report.getFormat().fileExtension());
        String title = "📊 리포트 · " + AlertForm.SOURCE + " · " + report.getReportDate().format(DATE) + " 아침 리포트";
        String body = "종목 " + stockCountNotice(screened) + ", 소요 " + elapsed(start)
                + storeNotice(storeFailures) + dispatchNotice(dispatch) + reportDispatchNotice(reportDispatch)
                + "\n\n" + report.getContent();
        return NotificationMessage.builder()
                .severity(NotificationMessage.Severity.SUCCESS)
                .title(title)
                .body(body)
                .silent(true)
                .attachmentPath(reportFile.toAbsolutePath().toString())
                .build();
    }

    /** "N건" normally; "전체 N건 중 M건" once screening is actually narrowing the list. */
    private String stockCountNotice(ScreeningResult screened) {
        int shown = screened.metrics().size();
        if (shown == screened.totalEvaluated()) {
            return shown + "건";
        }
        return "전체 " + screened.totalEvaluated() + "건 중 " + shown + "건";
    }

    private String storeNotice(List<String> storeFailures) {
        return storeFailures.isEmpty() ? "" : "\n\n⚠️ 리포트 저장 실패: " + String.join("; ", storeFailures);
    }

    /**
     * One line about the plan hand-off, but only when it FAILED. A successful or skipped
     * dispatch is the expected state and does not need to compete for attention in the report.
     */
    private String dispatchNotice(DispatchResult dispatch) {
        if (dispatch == null || !dispatch.isFailed()) {
            return "";
        }
        return "\n\n⚠️ 플랜 전송 실패 (" + dispatch.attempts() + "회 시도) — 오늘 실행 시스템에 "
                + "agent 신호가 전달되지 않았습니다. 원인: " + dispatch.reason();
    }

    /**
     * One line about the report hand-off whenever it is switched on — including CREATED, because
     * the api's verdict (DUPLICATE, CONFLICT on a changed re-run) is the thing to confirm.
     * Nothing when the feature is off, which is the default.
     */
    private String reportDispatchNotice(ReportDispatchResult result) {
        if (result == null || result.isDisabled()) {
            return "";
        }
        boolean ok = result.status() == ReportDispatchResult.Status.CREATED
                || result.status() == ReportDispatchResult.Status.DUPLICATE;
        String line = "\n\n" + (ok ? "📨" : "⚠️") + " 리포트 전송(stock-api): " + result.status();
        if (result.attempts() > 0) {
            line += " (" + result.attempts() + "회 시도)";
        }
        if (result.reason() != null) {
            line += " — " + result.reason();
        }
        return line;
    }

    /**
     * Why there are no prices. A source that was enabled but FAILED is a different problem — and
     * a different fix — from no source being enabled; the message used to always say the latter.
     */
    static String noPriceCause(CollectionResult collected) {
        if (collected.hasRequiredFailure()) {
            List<String> parts = new ArrayList<>();
            for (String name : collected.failedRequiredSources()) {
                String reason = collected.failureReasons().get(name);
                parts.add(reason == null ? name : name + ": " + reason);
            }
            return "required price source(s) failed: " + String.join("; ", parts) + ".";
        }
        return "no price source returned data; check that one is enabled (NAVER_ENABLED / KRX_ALL_ENABLED).";
    }

    private void notifyPartialFailure(boolean degraded, CollectionResult collected,
                                      List<String> storeFailures, DispatchResult dispatch) {
        try {
            if (!storeFailures.isEmpty()) {
                notificationService.notifyOps("리포트 일부 실패: 리포트 저장 실패 — " + String.join("; ", storeFailures));
            }
            if (degraded) {
                notificationService.notifyOps("리포트 일부 실패: 필수 데이터 소스 실패(degraded) — "
                        + String.join(", ", collected.failedRequiredSources()));
            } else if (dispatch != null && dispatch.isFailed()) {
                notificationService.notifyOps("리포트 일부 실패: 플랜 전송 실패 (" + dispatch.attempts()
                        + "회 시도) — " + dispatch.reason());
            }
        } catch (Exception e) {
            log.error("[pipeline] failed to send ops line: {}", e.getClass().getSimpleName());
        }
    }

    /** Past the listed years a holiday looks like a trading day again and duplicates a session. */
    private void notifyCalendarRunningOut(LocalDate runDate) {
        if (KrxCalendar.covers(runDate.plusDays(CALENDAR_NOTICE_DAYS))) {
            return;
        }
        log.warn("[pipeline] KRX holiday list ends with {}", KrxCalendar.lastCoveredYear());
        try {
            notificationService.notifyOps("휴장일 목록이 " + KrxCalendar.lastCoveredYear()
                    + "년까지만 있습니다. KrxCalendar 에 다음 해 휴장일을 추가하세요.");
        } catch (Exception e) {
            log.error("[pipeline] failed to send ops line: {}", e.getClass().getSimpleName());
        }
    }

    private void safeNotifyFailure(Exception e, Instant start) {
        try {
            String title = "❌ StockPulse 배치 실패";
            String body = "소요 " + elapsed(start) + "\n원인: " + e.getClass().getSimpleName() + ": " + e.getMessage();
            notificationService.broadcast(NotificationMessage.builder()
                    .severity(NotificationMessage.Severity.FAILURE)
                    .opsLevel(AlertForm.AlertLevel.DANGER)
                    .keyword("배치 실패")
                    .title(title)
                    .body(body)
                    .build());
        } catch (Exception notifyError) {
            log.error("[pipeline] failed to send FAILURE notification: {}", notifyError.getMessage(), notifyError);
        }
    }

    private String elapsed(Instant start) {
        Duration d = Duration.between(start, Instant.now());
        return d.toMillis() + "ms";
    }
}
