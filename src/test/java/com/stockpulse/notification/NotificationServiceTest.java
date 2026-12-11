package com.stockpulse.notification;

import com.stockpulse.config.StockPulseProperties;
import com.stockpulse.notification.NotificationMessage.Severity;
import com.stockpulse.notification.channel.DiscordNotifier;
import com.stockpulse.notification.channel.TelegramNotifier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

class NotificationServiceTest {

    /** Records what the own-channel path receives. */
    static class RecordingNotifier implements Notifier {
        final List<NotificationMessage> sent = new ArrayList<>();
        @Override public String channel() { return "own"; }
        @Override public boolean isEnabled() { return true; }
        @Override public void send(NotificationMessage message) { sent.add(message); }
    }

    private StockPulseProperties props;
    private RecordingNotifier own;
    private TelegramNotifier telegram;
    private DiscordNotifier discord;
    private NotificationService service;

    @BeforeEach
    void setUp() {
        props = new StockPulseProperties();
        own = new RecordingNotifier();
        telegram = mock(TelegramNotifier.class);
        discord = mock(DiscordNotifier.class);
        service = new NotificationService(List.of(own), props, telegram, discord);
    }

    private void configureOpsTelegram() {
        props.getNotification().getOps().getTelegram().setBotToken("test-token");
        props.getNotification().getOps().getTelegram().setChatId("999");
    }

    private void configureOpsDiscord() {
        props.getNotification().getOps().getDiscord().setWebhookUrl("https://discord.com/api/webhooks/0/test");
    }

    private static NotificationMessage msg(Severity s) {
        return NotificationMessage.builder().severity(s).title("t").body("b").build();
    }

    @Test
    void failureGoesToOpsOnlyWhenConfigured() {
        configureOpsTelegram();
        configureOpsDiscord();

        service.broadcast(msg(Severity.FAILURE));
        service.broadcast(msg(Severity.WARNING));

        assertThat(own.sent).isEmpty();
        verify(telegram, org.mockito.Mockito.times(2)).send(any(NotificationMessage.class),
                any(StockPulseProperties.Telegram.class));
        verify(discord, org.mockito.Mockito.times(2)).send(any(NotificationMessage.class),
                any(StockPulseProperties.Discord.class));
    }

    @Test
    void successNeverGoesToOps() {
        configureOpsTelegram();
        configureOpsDiscord();

        service.broadcast(msg(Severity.SUCCESS));

        assertThat(own.sent).hasSize(1);
        verify(telegram, never()).send(any(NotificationMessage.class), any(StockPulseProperties.Telegram.class));
        verify(discord, never()).send(any(NotificationMessage.class), any(StockPulseProperties.Discord.class));
    }

    @Test
    void failureFallsBackWhenOpsEmpty() {
        service.broadcast(msg(Severity.FAILURE));

        assertThat(own.sent).hasSize(1);
        verify(telegram, never()).send(any(NotificationMessage.class), any(StockPulseProperties.Telegram.class));
    }

    @Test
    void opsPartialConfigSendsOnlyConfigured() {
        configureOpsDiscord();

        service.broadcast(msg(Severity.FAILURE));

        assertThat(own.sent).isEmpty();
        verify(discord).send(any(NotificationMessage.class), any(StockPulseProperties.Discord.class));
        verify(telegram, never()).send(any(NotificationMessage.class), any(StockPulseProperties.Telegram.class));
    }

    @Test
    void opsSendExceptionIsSwallowed() {
        configureOpsTelegram();
        configureOpsDiscord();
        doThrow(new RuntimeException("401 for /bottest-token/sendMessage")).when(telegram)
                .send(any(NotificationMessage.class), any(StockPulseProperties.Telegram.class));

        assertThatCode(() -> service.broadcast(msg(Severity.FAILURE))).doesNotThrowAnyException();
        assertThatCode(() -> service.notifyOps("x")).doesNotThrowAnyException();
        // the other ops target is still tried
        verify(discord, org.mockito.Mockito.times(2)).send(any(NotificationMessage.class),
                any(StockPulseProperties.Discord.class));
    }

    @Test
    void notifyOpsIsNoOpWhenNotConfigured() {
        service.notifyOps("something");

        assertThat(own.sent).isEmpty();
        verify(telegram, never()).send(any(NotificationMessage.class), any(StockPulseProperties.Telegram.class));
        verify(discord, never()).send(any(NotificationMessage.class), any(StockPulseProperties.Discord.class));
    }

    @Test
    void notifyOpsPrefixesAndTruncates() {
        configureOpsDiscord();

        service.notifyOps("가".repeat(5000));

        ArgumentCaptor<NotificationMessage> sent = ArgumentCaptor.forClass(NotificationMessage.class);
        verify(discord).send(sent.capture(), any(StockPulseProperties.Discord.class));
        String text = sent.getValue().getBody();
        assertThat(text).startsWith("⚠️ 주의 · stock-pulse · ");
        assertThat(text.length()).isEqualTo(1000);
        assertThat(own.sent).isEmpty();
    }

    @Test
    @org.junit.jupiter.api.extension.ExtendWith(org.springframework.boot.test.system.OutputCaptureExtension.class)
    void ownChannelFailureLogsOnlyExceptionClass(org.springframework.boot.test.system.CapturedOutput output) {
        Notifier failing = new Notifier() {
            @Override public String channel() { return "telegram"; }
            @Override public boolean isEnabled() { return true; }
            @Override public void send(NotificationMessage message) {
                throw new IllegalStateException("I/O error on POST https://api.telegram.org/botSECRET123:abc/sendMessage");
            }
        };
        service = new NotificationService(List.of(failing), props, telegram, discord);

        assertThatCode(() -> service.broadcast(msg(Severity.SUCCESS))).doesNotThrowAnyException();

        assertThat(output.getAll()).contains("IllegalStateException");
        assertThat(output.getAll()).doesNotContain("SECRET123");
    }

    private NotificationMessage captureDiscord() {
        ArgumentCaptor<NotificationMessage> sent = ArgumentCaptor.forClass(NotificationMessage.class);
        verify(discord).send(sent.capture(), any(StockPulseProperties.Discord.class));
        return sent.getValue();
    }

    @Test
    void opsFailureIsDangerEmbedNotSilent() {
        configureOpsTelegram();
        configureOpsDiscord();

        service.broadcast(NotificationMessage.builder().severity(Severity.FAILURE)
                .title("❌ StockPulse 배치 실패").keyword("배치 실패").body("원인: boom").build());

        NotificationMessage m = captureDiscord();
        assertThat(m.getOpsLevel()).isEqualTo(AlertForm.AlertLevel.DANGER);
        assertThat(m.isSilent()).isFalse();
        assertThat(m.getBody()).startsWith("🚨 위험 · stock-pulse · 배치 실패\n")
                .contains("무슨 일: 원인: boom").contains("KST");
        assertThat(m.getTitle()).isEmpty();
        ArgumentCaptor<NotificationMessage> tg = ArgumentCaptor.forClass(NotificationMessage.class);
        verify(telegram).send(tg.capture(), any(StockPulseProperties.Telegram.class));
        assertThat(tg.getValue().isSilent()).isFalse();
    }

    @Test
    void notifyOpsIsCautionSilent() {
        configureOpsDiscord();

        service.notifyOps("리포트 일부 실패: 플랜 전송 실패");

        NotificationMessage m = captureDiscord();
        assertThat(m.getOpsLevel()).isEqualTo(AlertForm.AlertLevel.CAUTION);
        assertThat(m.isSilent()).isTrue();
        assertThat(m.getBody()).startsWith("⚠️ 주의 · stock-pulse · ");
    }

    @Test
    void keyExpiryIsDanger() {
        configureOpsDiscord();

        service.broadcast(NotificationMessage.builder().severity(Severity.WARNING)
                .opsLevel(AlertForm.AlertLevel.DANGER).keyword("인증키 만료 예정").title("🔑 x").body("b").build());

        NotificationMessage m = captureDiscord();
        assertThat(m.getOpsLevel()).isEqualTo(AlertForm.AlertLevel.DANGER);
        assertThat(m.isSilent()).isFalse();
        assertThat(m.getBody()).startsWith("🚨 위험 · stock-pulse · 인증키 만료 예정");
    }

    @Test
    void defaultOpsLevelFollowsSeverity() {
        assertThat(msg(Severity.FAILURE).getOpsLevel()).isEqualTo(AlertForm.AlertLevel.DANGER);
        assertThat(msg(Severity.WARNING).getOpsLevel()).isEqualTo(AlertForm.AlertLevel.CAUTION);
        assertThat(msg(Severity.SUCCESS).getOpsLevel()).isNull();
        assertThat(msg(Severity.SUCCESS).isSilent()).isFalse();
    }

    @Test
    void partialOpsKeepsSilent() {
        configureOpsTelegram();

        service.notifyOps("x");

        ArgumentCaptor<NotificationMessage> tg = ArgumentCaptor.forClass(NotificationMessage.class);
        verify(telegram).send(tg.capture(), any(StockPulseProperties.Telegram.class));
        assertThat(tg.getValue().isSilent()).isTrue();
        verify(discord, never()).send(any(NotificationMessage.class), any(StockPulseProperties.Discord.class));
    }

    @Test
    void fallbackToOwnChannelSendsSameAlertText() {
        service.broadcast(NotificationMessage.builder().severity(Severity.WARNING).keyword("k").body("b").build());

        assertThat(own.sent).hasSize(1);
        assertThat(own.sent.get(0).getBody()).startsWith("⚠️ 주의 · stock-pulse · k");
        assertThat(own.sent.get(0).isSilent()).isTrue();
    }
}
