package com.stockpulse.notification.channel;

import com.stockpulse.config.StockPulseProperties;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.stockpulse.notification.AlertForm;
import com.stockpulse.notification.MessageSplitter;
import com.stockpulse.notification.NotificationMessage;
import com.stockpulse.notification.Notifier;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.MediaType;
import org.springframework.http.client.MultipartBodyBuilder;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.reactive.function.BodyInserters;
import org.springframework.web.reactive.function.client.WebClient;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Discord delivery via an incoming webhook URL (outbound).
 *
 * <p>Enabled only when a webhook URL is configured (env-injected). For a long report we
 * upload the rendered file as a multipart attachment with a short content line; otherwise
 * the content is split into {@value #MAX_MESSAGE_CHARS}-char chunks.
 */
@Slf4j
@Component
public class DiscordNotifier implements Notifier {

    /** Discord caps a webhook message content at 2000 chars; split beyond this. */
    private static final int MAX_MESSAGE_CHARS = 2000;

    private static final ObjectMapper JSON = new ObjectMapper();

    private final StockPulseProperties properties;
    private final WebClient webClient;

    public DiscordNotifier(StockPulseProperties properties, WebClient webClient) {
        this.properties = properties;
        this.webClient = webClient;
    }

    @Override
    public String channel() {
        return "discord";
    }

    @Override
    public boolean isEnabled() {
        return isConfigured(properties.getNotification().getDiscord());
    }

    /** Whether the given destination has a webhook url. */
    public static boolean isConfigured(StockPulseProperties.Discord d) {
        return d != null && StringUtils.hasText(d.getWebhookUrl());
    }

    @Override
    public void send(NotificationMessage message) {
        StockPulseProperties.Discord own = properties.getNotification().getDiscord();
        if (!isConfigured(own)) {
            log.warn("[notify:discord] not configured (webhook url missing) — skipping");
            return;
        }
        // Own channel: an alert falling back here goes out as plain content, never as an embed.
        sendPlain(message, own.getWebhookUrl());
    }

    /** Send to an explicit destination (e.g. the shared ops channel) instead of the own channel. */
    public void send(NotificationMessage message, StockPulseProperties.Discord target) {
        if (!isConfigured(target)) {
            log.warn("[notify:discord] not configured (webhook url missing) — skipping");
            return;
        }
        String url = target.getWebhookUrl();
        AlertForm.AlertLevel level = AlertForm.AlertLevel.fromFirstLine(message.getBody());
        if (level != null && (message.getTitle() == null || message.getTitle().isEmpty())) {
            sendEmbed(url, message.getBody(), level, message.isSilent());
            log.info("[notify:discord] sent alert embed");
            return;
        }
        sendPlain(message, url);
    }

    private void sendPlain(NotificationMessage message, String url) {
        String header = message.getTitle() == null ? "" : message.getTitle();

        Path attachment = resolveAttachment(message);
        if (attachment != null) {
            sendWithFile(url, truncate(header, MAX_MESSAGE_CHARS), attachment, message.isSilent());
            log.info("[notify:discord] sent report file '{}'", attachment.getFileName());
            return;
        }

        String full = header.isEmpty() ? nz(message.getBody()) : header + "\n\n" + nz(message.getBody());
        List<String> chunks = MessageSplitter.split(full, MAX_MESSAGE_CHARS);
        for (String chunk : chunks) {
            sendContent(url, chunk, message.isSilent());
        }
        log.info("[notify:discord] sent {} message chunk(s)", chunks.size());
    }

    private void sendEmbed(String url, String text, AlertForm.AlertLevel level, boolean silent) {
        String[] parts = AlertForm.splitForEmbed(text);
        Map<String, Object> embed = new LinkedHashMap<>();
        embed.put("title", parts[0]);
        if (!parts[1].isEmpty()) {
            embed.put("description", parts[1]);
        }
        embed.put("color", level.color());
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("embeds", List.of(embed));
        if (silent) {
            payload.put("flags", AlertForm.SUPPRESS_NOTIFICATIONS);
        }
        post(url, payload);
    }

    private void sendContent(String url, String content, boolean silent) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("content", content);
        if (silent) {
            payload.put("flags", AlertForm.SUPPRESS_NOTIFICATIONS);
        }
        post(url, payload);
    }

    private void post(String url, Map<String, Object> payload) {
        webClient.post()
                .uri(url)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(payload)
                .retrieve()
                .toBodilessEntity()
                .block();
    }

    private void sendWithFile(String url, String content, Path file, boolean silent) {
        MultipartBodyBuilder builder = new MultipartBodyBuilder();
        if (silent) {
            Map<String, Object> payload = new LinkedHashMap<>();
            if (StringUtils.hasText(content)) {
                payload.put("content", content);
            }
            payload.put("flags", AlertForm.SUPPRESS_NOTIFICATIONS);
            builder.part("payload_json", toJson(payload), MediaType.APPLICATION_JSON);
        } else if (StringUtils.hasText(content)) {
            builder.part("content", content);
        }
        builder.part("files[0]", new FileSystemResource(file));
        webClient.post()
                .uri(url)
                .contentType(MediaType.MULTIPART_FORM_DATA)
                .body(BodyInserters.fromMultipartData(builder.build()))
                .retrieve()
                .toBodilessEntity()
                .block();
    }

    private static String toJson(Map<String, Object> payload) {
        try {
            return JSON.writeValueAsString(payload);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("could not serialize discord payload", e);
        }
    }

    private Path resolveAttachment(NotificationMessage message) {
        if (!StringUtils.hasText(message.getAttachmentPath())) {
            return null;
        }
        Path p = Path.of(message.getAttachmentPath());
        return Files.exists(p) ? p : null;
    }

    private String truncate(String s, int max) {
        if (s == null) {
            return "";
        }
        return s.length() <= max ? s : s.substring(0, max);
    }

    private String nz(String s) {
        return s == null ? "" : s;
    }
}
