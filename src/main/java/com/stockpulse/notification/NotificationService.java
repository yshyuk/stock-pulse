package com.stockpulse.notification;

import com.stockpulse.config.StockPulseProperties;
import com.stockpulse.notification.AlertForm.AlertLevel;
import com.stockpulse.notification.channel.DiscordNotifier;
import com.stockpulse.notification.channel.TelegramNotifier;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Fans a message out to every enabled {@link Notifier}.
 *
 * <p>Used by the batch to report both SUCCESS (with the report) and FAILURE (so failures
 * are never silent). A failure to deliver on one channel is logged and does not stop the
 * others, nor does it change the batch exit code by itself.
 *
 * <p>Ops routing: when any {@code stockpulse.notification.ops.*} value is configured, FAILURE
 * and WARNING go only to the configured ops targets (never to the own channels); SUCCESS always
 * goes to the own channels. With no ops values everything behaves as a plain broadcast. The ops
 * targets are plain config objects sent through the channel notifiers' overloads, so no extra
 * {@link Notifier} bean exists that could double-send.
 */
@Slf4j
@Service
public class NotificationService {

    private final List<Notifier> notifiers;
    private final StockPulseProperties properties;
    private final TelegramNotifier telegram;
    private final DiscordNotifier discord;

    public NotificationService(List<Notifier> notifiers, StockPulseProperties properties,
                               TelegramNotifier telegram, DiscordNotifier discord) {
        this.notifiers = notifiers;
        this.properties = properties;
        this.telegram = telegram;
        this.discord = discord;
    }

    public void broadcast(NotificationMessage message) {
        boolean problem = message.getSeverity() == NotificationMessage.Severity.FAILURE
                || message.getSeverity() == NotificationMessage.Severity.WARNING;
        if (!problem) {
            broadcastOwn(message);
            return;
        }
        if (opsConfigured()) {
            NotificationMessage alert = alertMessage(message);
            if (alert == null) {
                log.error("[notify:ops] could not format alert — message not delivered");
                return;
            }
            sendOps(alert);
            return;
        }
        // Own-channel fallback carries the same alert text (as plain content), same silence rule.
        NotificationMessage alert = alertMessage(message);
        broadcastOwn(alert != null ? alert : message);
    }

    /**
     * One line for the shared ops channel (e.g. a partial failure whose result already went to
     * the own channel). A no-op when ops is not configured: the result message carries the warning.
     */
    public void notifyOps(String line) {
        if (!opsConfigured()) {
            return;
        }
        // "키워드: 내용" -> keyword + 무슨 일; a line without a short "키워드: " head gets a generic keyword.
        String text = line == null ? "" : line;
        int colon = text.indexOf(": ");
        String keyword = colon > 0 && colon <= 40 ? text.substring(0, colon) : "일부 실패";
        if (colon > 0 && colon <= 40) {
            text = text.substring(colon + 2);
        }
        NotificationMessage alert = alertMessage(NotificationMessage.builder()
                .severity(NotificationMessage.Severity.WARNING)
                .keyword(keyword)
                .title("")
                .body(text)
                .build());
        if (alert == null) {
            log.error("[notify:ops] could not format alert — message not delivered");
            return;
        }
        sendOps(alert);
    }

    private void broadcastOwn(NotificationMessage message) {
        boolean anyEnabled = false;
        for (Notifier notifier : notifiers) {
            if (!notifier.isEnabled()) {
                continue;
            }
            anyEnabled = true;
            try {
                notifier.send(message);
            } catch (Exception e) {
                // Class name only: the message/stack can embed the bot token URL (/bot<token>/).
                log.error("[notify] channel '{}' failed to deliver ({})", notifier.channel(),
                        e.getClass().getSimpleName());
            }
        }
        if (!anyEnabled) {
            // Still surface the outcome somewhere if no channel is configured.
            log.warn("[notify] no notifier enabled — message not delivered: severity={} title='{}'",
                    message.getSeverity(), message.getTitle());
        }
    }

    private boolean opsTelegramConfigured() {
        return TelegramNotifier.isConfigured(properties.getNotification().getOps().getTelegram());
    }

    private boolean opsDiscordConfigured() {
        return DiscordNotifier.isConfigured(properties.getNotification().getOps().getDiscord());
    }

    /** True when any ops value is set — even a half-set Telegram pair counts as "ops is on". */
    private boolean opsConfigured() {
        StockPulseProperties.Ops ops = properties.getNotification().getOps();
        return hasText(ops.getTelegram().getBotToken()) || hasText(ops.getTelegram().getChatId())
                || hasText(ops.getDiscord().getWebhookUrl());
    }

    private static boolean hasText(String s) {
        return s != null && !s.isBlank();
    }

    /**
     * Turns a problem message into the shared alert text (title+body folded into "무슨 일").
     * Never throws: returns null if formatting fails, so a bad input cannot escape the sender.
     */
    private NotificationMessage alertMessage(NotificationMessage m) {
        try {
            String title = m.getTitle() == null ? "" : m.getTitle();
            String body = m.getBody() == null ? "" : m.getBody();
            String keyword = hasText(m.getKeyword()) ? m.getKeyword()
                    : title.replaceFirst("^[^\\p{L}\\p{N}]+", "").strip();
            if (keyword.isEmpty()) {
                keyword = "알림";
            }
            Map<String, String> fields = new LinkedHashMap<>();
            fields.put("무슨 일", body);
            AlertLevel level = m.getOpsLevel();
            String text = AlertForm.format(level, AlertForm.SOURCE, keyword, null, fields, Instant.now());
            return NotificationMessage.builder()
                    .severity(m.getSeverity())
                    .opsLevel(level)
                    .keyword(keyword)
                    .silent(level.silent())
                    .title("")
                    .body(text)
                    .build();
        } catch (Exception e) {
            log.error("[notify:ops] alert format failed ({})", e.getClass().getSimpleName());
            return null;
        }
    }

    /** Never throws; logs only the channel name (exception text can embed the bot token URL). */
    private void sendOps(NotificationMessage message) {
        StockPulseProperties.Ops ops = properties.getNotification().getOps();
        boolean tried = false;
        if (opsTelegramConfigured()) {
            tried = true;
            try {
                telegram.send(message, ops.getTelegram());
            } catch (Exception e) {
                log.error("[notify:ops] telegram failed to deliver ({})", e.getClass().getSimpleName());
            }
        }
        if (opsDiscordConfigured()) {
            tried = true;
            try {
                discord.send(message, ops.getDiscord());
            } catch (Exception e) {
                log.error("[notify:ops] discord failed to deliver ({})", e.getClass().getSimpleName());
            }
        }
        if (!tried) {
            log.warn("[notify:ops] ops values are set but incomplete — message not delivered");
        }
    }
}
