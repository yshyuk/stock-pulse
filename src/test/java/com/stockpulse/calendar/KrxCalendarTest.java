package com.stockpulse.calendar;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

class KrxCalendarTest {

    @ParameterizedTest
    @ValueSource(strings = {
            // KRX 가 실제로 0건을 돌려준 날 (운영 로그)
            "2026-09-24", "2026-09-25", "2026-10-05", "2026-10-09", "2026-12-25",
            // 연말 휴장일은 공휴일이 아니라 KRX 규정이다
            "2026-12-31", "2027-12-31",
            // 2027 대체공휴일
            "2027-02-09", "2027-05-03", "2027-07-19", "2027-08-16", "2027-10-04", "2027-10-11", "2027-12-27"})
    void theMarketIsClosedOnHolidays(LocalDate date) {
        assertThat(KrxCalendar.isTradingDay(date)).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"2026-12-30", "2027-01-04", "2027-02-10", "2027-12-30"})
    void ordinaryWeekdaysAreTradingDays(LocalDate date) {
        assertThat(KrxCalendar.isTradingDay(date)).isTrue();
    }

    @Test
    void weekendsAreClosed() {
        assertThat(KrxCalendar.isTradingDay(LocalDate.of(2027, 1, 2))).isFalse();
        assertThat(KrxCalendar.isTradingDay(LocalDate.of(2027, 1, 3))).isFalse();
    }

    @Test
    void has16WeekdayClosuresIn2027() {
        // 하나를 빠뜨리거나 주말 날짜를 잘못 넣으면 이 수가 어긋난다.
        long closedWeekdays = LocalDate.of(2027, 1, 1).datesUntil(LocalDate.of(2028, 1, 1))
                .filter(d -> d.getDayOfWeek().getValue() <= 5)
                .filter(d -> !KrxCalendar.isTradingDay(d))
                .count();
        assertThat(closedWeekdays).isEqualTo(16);
    }

    @Test
    void previousTradingDaySkipsTheYearEndClosure() {
        assertThat(KrxCalendar.previousTradingDay(LocalDate.of(2027, 1, 4)))
                .isEqualTo(LocalDate.of(2026, 12, 30));
    }

    @Test
    void saysWhenTheHolidayListRunsOut() {
        assertThat(KrxCalendar.covers(LocalDate.of(2027, 12, 31))).isTrue();
        assertThat(KrxCalendar.covers(LocalDate.of(2028, 1, 1))).isFalse();
    }
}
