package com.stockpulse.intraday;

import com.stockpulse.broker.BrokerClient;
import com.stockpulse.broker.BrokerMode;
import com.stockpulse.config.BrokerProperties;
import com.stockpulse.intraday.order.OrderService;
import com.stockpulse.intraday.recon.ReconciliationService;
import com.stockpulse.intraday.position.PositionManager;
import com.stockpulse.intraday.signal.SignalEvaluator;
import com.stockpulse.notification.AlertForm;
import com.stockpulse.notification.NotificationMessage;
import com.stockpulse.notification.NotificationService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.LocalDate;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class IntradayEngineAlertLevelTest {

    @Test
    void noPlanAlertIsCautionNotDanger() {
        PlanLoader planLoader = mock(PlanLoader.class);
        MarketClock marketClock = mock(MarketClock.class);
        BrokerClient broker = mock(BrokerClient.class);
        NotificationService notifier = mock(NotificationService.class);
        BrokerProperties props = new BrokerProperties();
        props.setMode(BrokerMode.PAPER);
        LocalDate day = LocalDate.of(2026, 7, 16);
        when(marketClock.today()).thenReturn(day);
        when(marketClock.isTradingDay(day)).thenReturn(true);
        when(planLoader.load(day)).thenReturn(Optional.empty());
        when(broker.name()).thenReturn("fake");

        IntradayEngine engine = new IntradayEngine(planLoader, mock(OrderService.class),
                mock(PositionManager.class), mock(ReconciliationService.class), broker,
                mock(SignalEvaluator.class), marketClock, mock(KillSwitch.class), props, notifier);
        engine.initialize();

        ArgumentCaptor<NotificationMessage> captor = ArgumentCaptor.forClass(NotificationMessage.class);
        verify(notifier).broadcast(captor.capture());
        assertThat(captor.getValue().getTitle()).contains("플랜 없음");
        assertThat(captor.getValue().getOpsLevel()).isEqualTo(AlertForm.AlertLevel.CAUTION);
    }
}
