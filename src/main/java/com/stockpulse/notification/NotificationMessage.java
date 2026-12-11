package com.stockpulse.notification;

import com.stockpulse.notification.AlertForm.AlertLevel;
import lombok.Builder;
import lombok.Value;

/**
 * A channel-agnostic message handed to a {@link Notifier}.
 *
 * <p>Carries a short title/summary plus the (possibly long) body. The optional
 * {@code attachmentPath} lets a notifier upload the full report as a file when the body
 * is too long to send inline; otherwise notifiers split the body as needed.
 *
 * <p>{@code opsLevel}/{@code keyword} describe a problem alert (defaults: FAILURE→DANGER,
 * WARNING→CAUTION, SUCCESS→none); {@code silent} asks the channel not to make a sound. After
 * {@link NotificationService} formats an alert, {@code body} is the finished alert text and
 * {@code opsLevel} tells Discord to render it as an embed on the shared ops webhook.
 */
@Value
public class NotificationMessage {

    Severity severity;
    String title;
    String body;

    /** Optional path to a file to attach (e.g. the .md report). Nullable. */
    String attachmentPath;

    /** Alert level for FAILURE/WARNING messages; null for non-alerts. */
    AlertLevel opsLevel;
    /** Short alert keyword (first line); falls back to the title. Nullable. */
    String keyword;
    boolean silent;

    @Builder
    private NotificationMessage(Severity severity, String title, String body, String attachmentPath,
                                AlertLevel opsLevel, String keyword, boolean silent) {
        this.severity = severity;
        this.title = title;
        this.body = body;
        this.attachmentPath = attachmentPath;
        this.opsLevel = opsLevel != null ? opsLevel : defaultLevel(severity);
        this.keyword = keyword;
        this.silent = silent;
    }

    private static AlertLevel defaultLevel(Severity severity) {
        if (severity == Severity.FAILURE) {
            return AlertLevel.DANGER;
        }
        if (severity == Severity.WARNING) {
            return AlertLevel.CAUTION;
        }
        return null;
    }

    public enum Severity {
        SUCCESS,
        /** Nothing is broken yet, but it will be unless someone acts. */
        WARNING,
        FAILURE
    }
}
