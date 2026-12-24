package com.stockpulse.batch;

import com.stockpulse.notification.AlertForm;
import com.stockpulse.notification.AlertForm.AlertLevel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationFailedEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.BiConsumer;

/**
 * Sends one ops alert when the batch dies before its pipeline starts.
 *
 * <p>The pipeline reports its own failures through {@code NotificationService}, but a context
 * startup failure (port in use, DB down, bad config) happens before any bean exists, so the batch
 * used to exit 1 in silence. On 2026-12-22/23 the only signal was stock-api's REPORT_MISSING
 * alert 30 minutes later, with no hint of the cause. This listener is registered through
 * {@code META-INF/spring.factories} so it fires even when the context never finished refreshing,
 * and it talks to Telegram/Discord with the JDK HTTP client instead of Spring beans.
 *
 * <p>Targets follow the ops routing rule: the ops channel when any ops value is set, else the
 * own Telegram/Discord. Never throws; logs only the channel name (URLs embed secrets).
 */
public class StartupFailureAlerter implements ApplicationListener<ApplicationFailedEvent> {

    private static final Logger log = LoggerFactory.getLogger(StartupFailureAlerter.class);
    private static final Duration TIMEOUT = Duration.ofSeconds(10);

    private final BiConsumer<String, String> poster;

    public StartupFailureAlerter() {
        this(StartupFailureAlerter::post);
    }

    StartupFailureAlerter(BiConsumer<String, String> poster) {
        this.poster = poster;
    }

    @Override
    public void onApplicationEvent(ApplicationFailedEvent event) {
        try {
            // Without a context the environment was never prepared; fall back to raw env vars.
            Environment env = event.getApplicationContext() != null
                    ? event.getApplicationContext().getEnvironment() : null;
            if (!isBatchRun(env)) {
                return;
            }
            alert(env, message(event.getException()));
        } catch (Exception e) {
            log.error("[startup-alert] could not send ({})", e.getClass().getSimpleName());
        }
    }

    static boolean isBatchRun(Environment env) {
        if (env == null) {
            return !"false".equalsIgnoreCase(System.getenv("STOCKPULSE_BATCH_AUTO_RUN"));
        }
        return env.getProperty("stockpulse.batch.auto-run", Boolean.class, true)
                && !env.acceptsProfiles(Profiles.of("intraday"));
    }

    static String message(Throwable failure) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("무슨 일", "배치가 시작 단계에서 종료됐습니다 — " + rootCause(failure));
        fields.put("영향", "오늘 리포트가 생성·발송되지 않습니다(stock-api 일일 플랜은 REPORT_MISSING)");
        fields.put("할 일", "원인 해소 뒤 배치를 수동 실행");
        fields.put("볼 곳", "/Users/Shared/stock-pulse/logs/stdout.log");
        return AlertForm.format(AlertLevel.DANGER, AlertForm.SOURCE, "배치 시작 실패", null, fields, Instant.now());
    }

    /**
     * The deepest cause plus the exception wrapping it. The deepest one alone is often too generic:
     * a port clash ends in "BindException: Address already in use", and only its wrapper
     * (PortInUseException) names the port.
     */
    static String rootCause(Throwable failure) {
        if (failure == null) {
            return "원인 미상";
        }
        Throwable wrapper = null;
        Throwable root = failure;
        while (root.getCause() != null && root.getCause() != root) {
            wrapper = root;
            root = root.getCause();
        }
        return wrapper == null ? describe(root) : describe(wrapper) + " ← " + describe(root);
    }

    private static String describe(Throwable t) {
        String msg = t.getMessage();
        String text = t.getClass().getSimpleName() + (msg == null || msg.isBlank() ? "" : ": " + msg.strip());
        return text.length() > 200 ? text.substring(0, 200) + "…" : text;
    }

    private void alert(Environment env, String text) {
        String opsToken = value(env, "stockpulse.notification.ops.telegram.bot-token", "OPS_TELEGRAM_BOT_TOKEN");
        String opsChat = value(env, "stockpulse.notification.ops.telegram.chat-id", "OPS_TELEGRAM_CHAT_ID");
        String opsHook = value(env, "stockpulse.notification.ops.discord.webhook-url", "OPS_DISCORD_WEBHOOK_URL");
        boolean ops = !opsToken.isEmpty() || !opsChat.isEmpty() || !opsHook.isEmpty();
        String token = ops ? opsToken : value(env, "stockpulse.notification.telegram.bot-token", "TELEGRAM_BOT_TOKEN");
        String chat = ops ? opsChat : value(env, "stockpulse.notification.telegram.chat-id", "TELEGRAM_CHAT_ID");
        String hook = ops ? opsHook : value(env, "stockpulse.notification.discord.webhook-url", "DISCORD_WEBHOOK_URL");

        boolean sent = false;
        if (!token.isEmpty() && !chat.isEmpty()) {
            sent = true;
            send("telegram", "https://api.telegram.org/bot" + token + "/sendMessage",
                    "{\"chat_id\":" + json(chat) + ",\"text\":" + json(text) + "}");
        }
        if (!hook.isEmpty()) {
            sent = true;
            send("discord", hook, "{\"content\":" + json(text) + "}");
        }
        if (!sent) {
            log.warn("[startup-alert] no notification channel configured — alert not delivered");
        }
    }

    private void send(String channel, String url, String body) {
        try {
            poster.accept(url, body);
            log.info("[startup-alert] {} alert sent", channel);
        } catch (Exception e) {
            log.error("[startup-alert] {} failed to deliver ({})", channel, e.getClass().getSimpleName());
        }
    }

    private static void post(String url, String body) {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(TIMEOUT)
                    .header("Content-Type", "application/json; charset=utf-8")
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                    .build();
            HttpResponse<Void> response = HttpClient.newBuilder().connectTimeout(TIMEOUT).build()
                    .send(request, HttpResponse.BodyHandlers.discarding());
            if (response.statusCode() >= 300) {
                throw new IllegalStateException("HTTP " + response.statusCode());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted");
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e.getClass().getSimpleName());
        }
    }

    private static String value(Environment env, String property, String envVar) {
        String v = env != null ? env.getProperty(property) : System.getenv(envVar);
        return v == null ? "" : v.strip();
    }

    static String json(String s) {
        StringBuilder sb = new StringBuilder("\"");
        for (char c : s.toCharArray()) {
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.append('"').toString();
    }
}
