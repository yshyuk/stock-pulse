package com.stockpulse.intraday.poll;

import com.stockpulse.config.IntradayProperties;
import com.stockpulse.intraday.IntradayEngine;
import com.stockpulse.intraday.MarketClock;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationContext;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;

class QuotePollerSessionTest {

    @Test
    void delayedOpenDoesNotTickEarly() {
        IntradayEngine engine = mock(IntradayEngine.class);
        when(engine.isActive()).thenReturn(true);
        // 2027-01-04 09:59:59 KST
        Instant now = Instant.parse("2027-01-04T00:59:59Z");
        Clock clock = Clock.fixed(now, ZoneOffset.UTC);
        QuotePoller poller = new QuotePoller(engine,
                new MarketClock(new IntradayProperties(), clock),
                mock(ApplicationContext.class), clock);

        poller.poll();

        verify(engine, never()).tick(any(Instant.class), anyBoolean());
        verify(engine, never()).eodCleanup();
    }

    @Test
    void delayedOpenTicksAtTenKst() {
        IntradayEngine engine = mock(IntradayEngine.class);
        when(engine.isActive()).thenReturn(true);
        // 2027-01-04 10:00:00 KST
        Instant now = Instant.parse("2027-01-04T01:00:00Z");
        Clock clock = Clock.fixed(now, ZoneOffset.UTC);
        QuotePoller poller = new QuotePoller(engine,
                new MarketClock(new IntradayProperties(), clock),
                mock(ApplicationContext.class), clock);

        poller.poll();

        verify(engine).tick(now, true);
        verify(engine, never()).eodCleanup();
    }
}
