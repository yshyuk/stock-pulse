package com.stockpulse.intraday;

import com.stockpulse.calendar.KrxCalendar;
import com.stockpulse.config.IntradayProperties;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;

/**
 * Korean market session/clock helper (Asia/Seoul, fixed). Decides trading-day, in-session,
 * cleanup, and shutdown moments from the injected {@link Clock} and configured session times.
 *
 * <p>Trading days come from {@link KrxCalendar} (weekends and holidays). Time is never read
 * via {@code now()} directly — always through the injected clock.
 */
@Component
public class MarketClock {

    public static final ZoneId KST = ZoneId.of("Asia/Seoul");

    private final IntradayProperties properties;
    private final Clock clock;

    public MarketClock(IntradayProperties properties, Clock clock) {
        this.properties = properties;
        this.clock = clock;
    }

    public LocalDate today() {
        return LocalDate.now(clock.withZone(KST));
    }

    public boolean isTradingDay(LocalDate date) {
        return KrxCalendar.isTradingDay(date);
    }

    /** True while the market is open on a trading day: [open, close] in KST. */
    public boolean isWithinSession(Instant instant) {
        LocalDate date = dateAt(instant);
        if (!isTradingDay(date)) {
            return false;
        }
        LocalTime t = timeAt(instant);
        IntradayProperties.Session s = properties.getSession();
        LocalTime open = KrxCalendar.regularSessionOpen(date, s.getOpen());
        return !t.isBefore(open) && !t.isAfter(s.getClose());
    }

    /** True at/after the unfilled-order cleanup time on a trading day. */
    public boolean isCleanupTime(Instant instant) {
        return isTradingDay(dateAt(instant)) && !timeAt(instant).isBefore(properties.getSession().getCleanup());
    }

    /** True at/after the session-end shutdown time. */
    public boolean isPastSessionEnd(Instant instant) {
        return !timeAt(instant).isBefore(properties.getSession().getEnd());
    }

    private LocalDate dateAt(Instant instant) {
        return instant.atZone(KST).toLocalDate();
    }

    private LocalTime timeAt(Instant instant) {
        return instant.atZone(KST).toLocalTime();
    }
}
