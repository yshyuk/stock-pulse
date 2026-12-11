package com.stockpulse.notification;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The shared alert text format (same result in every repository): a first line
 * {@code {level} · {source} · {keyword}}, an optional summary line, a blank line and then the
 * labelled fields. Empty parts are dropped; the whole text is capped at {@value #MAX_LEN}
 * characters with the head kept. Times are always rendered in KST.
 */
public final class AlertForm {

    public static final String SOURCE = "stock-pulse";
    public static final int MAX_LEN = 1000;
    public static final int TITLE_LIMIT = 256;
    /** Discord message flag: suppress notifications. */
    public static final int SUPPRESS_NOTIFICATIONS = 4096;

    private static final ZoneId KST = ZoneId.of("Asia/Seoul");
    private static final DateTimeFormatter KST_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'KST'");
    private static final List<String> FIELD_ORDER = List.of("무슨 일", "언제", "영향", "할 일", "볼 곳");
    private static final String WHEN = "언제";

    private AlertForm() {
    }

    public enum AlertLevel {
        DANGER("🚨 위험", 0xE53935),
        CAUTION("⚠️ 주의", 0xFBC02D),
        RECOVERY("✅ 복구", 0x43A047);

        private final String label;
        private final int color;

        AlertLevel(String label, int color) {
            this.label = label;
            this.color = color;
        }

        public String label() {
            return label;
        }

        public int color() {
            return color;
        }

        /** Only danger makes a sound. */
        public boolean silent() {
            return this != DANGER;
        }

        /** Level of an alert text's first line, or null when the text is not an alert. */
        public static AlertLevel fromFirstLine(String text) {
            if (text == null) {
                return null;
            }
            for (AlertLevel l : values()) {
                if (text.startsWith(l.label + " · ")) {
                    return l;
                }
            }
            return null;
        }
    }

    public static String format(AlertLevel level, String source, String keyword, String summary,
                                Map<String, String> fields, Instant now) {
        Map<String, String> kept = new LinkedHashMap<>();
        if (fields != null) {
            fields.forEach((k, v) -> {
                if (v != null && !v.isEmpty()) {
                    kept.put(k, v);
                }
            });
        }
        if (!kept.isEmpty() && !kept.containsKey(WHEN)) {
            kept.put(WHEN, (now != null ? now : Instant.now()).toString());
        }
        String head = level.label + " · " + source + " · " + keyword;
        StringBuilder sb = new StringBuilder(head);
        if (summary != null && !summary.isEmpty()) {
            sb.append('\n').append(summary);
        }
        boolean first = true;
        for (String key : FIELD_ORDER) {
            String value = kept.get(key);
            if (value == null) {
                continue;
            }
            if (first) {
                sb.append("\n");
                first = false;
            }
            sb.append('\n').append(key).append(": ").append(WHEN.equals(key) ? kst(value) : value);
        }
        String text = sb.toString();
        if (length(text) <= MAX_LEN) {
            return text;
        }
        if (length(head) >= MAX_LEN - 1) {
            return head(head, MAX_LEN);
        }
        return head(text, MAX_LEN - 1) + "…";
    }

    /** Embed title (first line, capped) and description (everything after line 1, leading newlines stripped). */
    public static String[] splitForEmbed(String text) {
        int nl = text.indexOf('\n');
        String title = nl < 0 ? text : text.substring(0, nl);
        String description = nl < 0 ? "" : text.substring(nl + 1).replaceFirst("^\\n+", "");
        return new String[] {head(title, TITLE_LIMIT), description};
    }

    private static int length(String s) {
        return s.codePointCount(0, s.length());
    }

    private static String head(String s, int codePoints) {
        if (length(s) <= codePoints) {
            return s;
        }
        return s.substring(0, s.offsetByCodePoints(0, codePoints));
    }

    private static String kst(String value) {
        String v = value.strip();
        try {
            return KST_FORMAT.format(Instant.parse(v).atZone(KST));
        } catch (Exception ignored) {
            // fall through to offset form
        }
        try {
            return KST_FORMAT.format(OffsetDateTime.parse(v).atZoneSameInstant(KST));
        } catch (Exception ignored) {
            return value;
        }
    }
}
