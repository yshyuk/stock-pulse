package com.stockpulse.batch;

import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.event.ApplicationFailedEvent;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.mock.env.MockEnvironment;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

class StartupFailureAlerterTest {

    private final List<String[]> posts = new ArrayList<>();
    private final StartupFailureAlerter alerter = new StartupFailureAlerter((url, body) -> posts.add(new String[]{url, body}));

    private static final Exception PORT_IN_USE = new IllegalStateException("Failed to start bean 'webServerStartStop'",
            new org.springframework.boot.web.server.PortInUseException(8080,
                    new java.net.BindException("Address already in use")));

    private ApplicationFailedEvent event(MockEnvironment env) {
        GenericApplicationContext ctx = new GenericApplicationContext();
        ctx.setEnvironment(env);
        return new ApplicationFailedEvent(new SpringApplication(), new String[0], ctx, PORT_IN_USE);
    }

    @Test
    void sendsRootCauseToOpsTelegramAndDiscord() {
        MockEnvironment env = new MockEnvironment()
                .withProperty("stockpulse.notification.ops.telegram.bot-token", "T")
                .withProperty("stockpulse.notification.ops.telegram.chat-id", "42")
                .withProperty("stockpulse.notification.ops.discord.webhook-url", "https://discord.test/hook")
                .withProperty("stockpulse.notification.telegram.bot-token", "OWN");

        alerter.onApplicationEvent(event(env));

        assertThat(posts).hasSize(2);
        assertThat(posts.get(0)[0]).isEqualTo("https://api.telegram.org/botT/sendMessage");
        assertThat(posts.get(0)[1]).contains("\"chat_id\":\"42\"", "🚨 위험 · stock-pulse · 배치 시작 실패",
                "Port 8080 is already in use", "BindException: Address already in use");
        assertThat(posts.get(1)[0]).isEqualTo("https://discord.test/hook");
    }

    @Test
    void fallsBackToOwnChannelsWithoutOps() {
        MockEnvironment env = new MockEnvironment()
                .withProperty("stockpulse.notification.telegram.bot-token", "OWN")
                .withProperty("stockpulse.notification.telegram.chat-id", "7");

        alerter.onApplicationEvent(event(env));

        assertThat(posts).hasSize(1);
        assertThat(posts.get(0)[0]).contains("botOWN");
    }

    @Test
    void silentOutsideBatchRun() {
        MockEnvironment env = new MockEnvironment()
                .withProperty("stockpulse.batch.auto-run", "false")
                .withProperty("stockpulse.notification.telegram.bot-token", "OWN")
                .withProperty("stockpulse.notification.telegram.chat-id", "7");

        alerter.onApplicationEvent(event(env));

        assertThat(posts).isEmpty();
    }

    @Test
    void deliveryFailureNeverEscapes() {
        StartupFailureAlerter failing = new StartupFailureAlerter((u, b) -> { throw new IllegalStateException("x"); });
        MockEnvironment env = new MockEnvironment()
                .withProperty("stockpulse.notification.telegram.bot-token", "OWN")
                .withProperty("stockpulse.notification.telegram.chat-id", "7");

        assertThatCode(() -> failing.onApplicationEvent(event(env))).doesNotThrowAnyException();
    }

    @Test
    void jsonEscapesQuotesAndNewlines() {
        assertThat(StartupFailureAlerter.json("a\"b\nc")).isEqualTo("\"a\\\"b\\nc\"");
    }
}
