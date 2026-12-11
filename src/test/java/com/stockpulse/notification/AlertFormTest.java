package com.stockpulse.notification;

import com.stockpulse.notification.AlertForm.AlertLevel;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class AlertFormTest {

    private static final Instant NOW = Instant.parse("2026-12-11T00:12:00Z");

    @Test
    void formatMatchesGolden() {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("볼 곳", "/data/stock-api/log/app.log");
        fields.put("무슨 일", "IllegalStateException: boom");
        fields.put("언제", "2026-12-11T00:12:00Z");

        String text = AlertForm.format(AlertLevel.DANGER, "stock-pulse", "스케줄러 오류 반복",
                "평가 루프가 예외로 멈춤", fields, NOW);

        assertThat(text).isEqualTo("🚨 위험 · stock-pulse · 스케줄러 오류 반복\n"
                + "평가 루프가 예외로 멈춤\n"
                + "\n"
                + "무슨 일: IllegalStateException: boom\n"
                + "언제: 2026-12-11 09:12 KST\n"
                + "볼 곳: /data/stock-api/log/app.log");
    }

    @Test
    void truncateKeepsHead() {
        Map<String, String> fields = Map.of("무슨 일", "가".repeat(5000));

        String text = AlertForm.format(AlertLevel.CAUTION, "stock-pulse", "키워드", "요약", fields, NOW);

        assertThat(text.codePointCount(0, text.length())).isEqualTo(1000);
        String[] lines = text.split("\n");
        assertThat(lines[0]).isEqualTo("⚠️ 주의 · stock-pulse · 키워드");
        assertThat(lines[1]).isEqualTo("요약");
        assertThat(text).endsWith("…");
    }

    @Test
    void truncatesOverlongFirstLineOnly() {
        String text = AlertForm.format(AlertLevel.DANGER, "stock-pulse", "키".repeat(3000), "요약",
                Map.of("무슨 일", "x"), NOW);

        assertThat(text.codePointCount(0, text.length())).isEqualTo(1000);
        assertThat(text).doesNotContain("\n");
    }

    @Test
    void omitsEmptyParts() {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("무슨 일", "");
        fields.put("영향", null);
        fields.put("할 일", "재시도");

        String text = AlertForm.format(AlertLevel.RECOVERY, "stock-pulse", "복구", "", fields, NOW);

        assertThat(text).isEqualTo("✅ 복구 · stock-pulse · 복구\n\n언제: 2026-12-11 09:12 KST\n할 일: 재시도");
        assertThat(text).doesNotContain("무슨 일").doesNotContain("영향").doesNotContain("· ·");
    }

    @Test
    void firstLineOnlyWhenNothingElse() {
        assertThat(AlertForm.format(AlertLevel.CAUTION, "stock-pulse", "키워드", null, null, NOW))
                .isEqualTo("⚠️ 주의 · stock-pulse · 키워드");
        assertThat(AlertForm.format(AlertLevel.CAUTION, "stock-pulse", "키워드", "요약", Map.of(), NOW))
                .isEqualTo("⚠️ 주의 · stock-pulse · 키워드\n요약");
    }

    @Test
    void whenDefaultsToSendTimeInKstWhenOtherFieldPresent() {
        String text = AlertForm.format(AlertLevel.DANGER, "stock-pulse", "k", null,
                Map.of("영향", "리포트 지연"), Instant.parse("2026-12-10T20:30:00Z"));

        assertThat(text).contains("언제: 2026-12-11 05:30 KST");
    }
}
