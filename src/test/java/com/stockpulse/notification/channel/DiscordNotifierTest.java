package com.stockpulse.notification.channel;

import com.stockpulse.config.StockPulseProperties;
import com.stockpulse.notification.NotificationMessage;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.web.reactive.function.client.WebClient;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class DiscordNotifierTest {

    private MockWebServer server;
    private StockPulseProperties props;

    @BeforeEach
    void setUp() throws IOException {
        server = new MockWebServer();
        server.start();
        props = new StockPulseProperties();
        props.getNotification().getDiscord().setWebhookUrl(server.url("/webhook/abc").toString());
    }

    @AfterEach
    void tearDown() throws IOException {
        server.shutdown();
    }

    private DiscordNotifier notifier() {
        return new DiscordNotifier(props, WebClient.builder().build());
    }

    @Test
    void sendsJsonContentWhenNoAttachment() throws InterruptedException {
        server.enqueue(new MockResponse().setResponseCode(204));

        notifier().send(NotificationMessage.builder()
                .severity(NotificationMessage.Severity.FAILURE)
                .title("❌ failed")
                .body("reason")
                .build());

        RecordedRequest req = server.takeRequest();
        assertThat(req.getPath()).isEqualTo("/webhook/abc");
        assertThat(req.getHeader("Content-Type")).startsWith("application/json");
        assertThat(req.getBody().readUtf8()).contains("content").contains("failed");
    }

    @Test
    void sendsMultipartFileWhenAttachmentPresent(@TempDir Path tmp) throws Exception {
        Path report = tmp.resolve("2026-06-21.md");
        Files.writeString(report, "# report body");
        server.enqueue(new MockResponse().setResponseCode(204));

        notifier().send(NotificationMessage.builder()
                .severity(NotificationMessage.Severity.SUCCESS)
                .title("✅ done")
                .attachmentPath(report.toString())
                .build());

        RecordedRequest req = server.takeRequest();
        assertThat(req.getHeader("Content-Type")).startsWith("multipart/form-data");
    }

    private StockPulseProperties.Discord target() {
        StockPulseProperties.Discord d = new StockPulseProperties.Discord();
        d.setWebhookUrl(server.url("/webhook/ops").toString());
        return d;
    }

    @Test
    void opsEmbedColorAndFlags() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(204));
        server.enqueue(new MockResponse().setResponseCode(204));
        server.enqueue(new MockResponse().setResponseCode(204));
        server.enqueue(new MockResponse().setResponseCode(204));
        String text = "{L}\n요약\n\n무슨 일: x";

        notifier().send(NotificationMessage.builder().severity(NotificationMessage.Severity.FAILURE)
                .opsLevel(com.stockpulse.notification.AlertForm.AlertLevel.DANGER)
                .title("").body(text.replace("{L}", "🚨 위험 · stock-pulse · k")).build(), target());
        notifier().send(NotificationMessage.builder().severity(NotificationMessage.Severity.WARNING)
                .opsLevel(com.stockpulse.notification.AlertForm.AlertLevel.CAUTION).silent(true)
                .title("").body("⚠️ 주의 · stock-pulse · k\n\n무슨 일: x").build(), target());
        notifier().send(NotificationMessage.builder().severity(NotificationMessage.Severity.WARNING)
                .opsLevel(com.stockpulse.notification.AlertForm.AlertLevel.RECOVERY).silent(true)
                .title("").body("✅ 복구 · stock-pulse · k").build(), target());
        notifier().send(NotificationMessage.builder().severity(NotificationMessage.Severity.SUCCESS)
                .title("📊 리포트 · stock-pulse · t").body("본문").silent(true).build());

        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var danger = mapper.readTree(server.takeRequest().getBody().readUtf8());
        assertThat(danger.get("embeds").get(0).get("title").asText()).isEqualTo("🚨 위험 · stock-pulse · k");
        assertThat(danger.get("embeds").get(0).get("description").asText()).isEqualTo("요약\n\n무슨 일: x");
        assertThat(danger.get("embeds").get(0).get("color").asInt()).isEqualTo(0xE53935);
        assertThat(danger.has("flags")).isFalse();
        assertThat(danger.has("content")).isFalse();

        var caution = mapper.readTree(server.takeRequest().getBody().readUtf8());
        assertThat(caution.get("embeds").get(0).get("description").asText()).isEqualTo("무슨 일: x");
        assertThat(caution.get("embeds").get(0).get("color").asInt()).isEqualTo(0xFBC02D);
        assertThat(caution.get("flags").asInt()).isEqualTo(4096);

        var recovery = mapper.readTree(server.takeRequest().getBody().readUtf8());
        assertThat(recovery.get("embeds").get(0).get("color").asInt()).isEqualTo(0x43A047);
        assertThat(recovery.get("embeds").get(0).has("description")).isFalse();

        var report = mapper.readTree(server.takeRequest().getBody().readUtf8());
        assertThat(report.get("content").asText()).startsWith("📊 리포트");
        assertThat(report.get("flags").asInt()).isEqualTo(4096);
        assertThat(report.has("embeds")).isFalse();
    }

    @Test
    void silentFileUploadCarriesFlagsInPayloadJson(@TempDir Path tmp) throws Exception {
        Path report = tmp.resolve("r.md");
        Files.writeString(report, "# report body");
        server.enqueue(new MockResponse().setResponseCode(204));

        notifier().send(NotificationMessage.builder().severity(NotificationMessage.Severity.SUCCESS)
                .title("📊 리포트 · stock-pulse · t").attachmentPath(report.toString()).silent(true).build());

        String body = server.takeRequest().getBody().readUtf8();
        assertThat(body).contains("payload_json").contains("\"flags\":4096");
    }
}
