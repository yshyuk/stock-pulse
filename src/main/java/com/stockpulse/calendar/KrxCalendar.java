package com.stockpulse.calendar;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Days the Korean stock market is closed: weekends, public holidays (substitutes included), Labour
 * Day and the year-end closure (12-31, or the last business day before it).
 *
 * <p>The list is maintained by hand, once a year, from the government's 월력요항 and the KRX notice.
 * Only weekday closures are listed. One-off closures (elections, 임시공휴일) must be added when
 * announced, as must any exceptional delayed openings. A year missing from the list falls
 * back to weekend-only; {@link #covers} lets the
 * batch say so instead of drifting silently.
 */
public final class KrxCalendar {

    private static final int LAST_COVERED_YEAR = 2027;

    private static final Set<LocalDate> CLOSED_WEEKDAYS = Stream.of(
            // 2026
            "2026-01-01",                               // 신정
            "2026-02-16", "2026-02-17", "2026-02-18",   // 설날
            "2026-03-02",                               // 삼일절 대체
            "2026-05-01",                               // 노동절
            "2026-05-05",                               // 어린이날
            "2026-05-25",                               // 부처님오신날 대체
            "2026-06-03",                               // 지방선거
            "2026-07-17",                               // 제헌절
            "2026-08-17",                               // 광복절 대체
            "2026-09-24", "2026-09-25",                 // 추석
            "2026-10-05",                               // 개천절 대체
            "2026-10-09",                               // 한글날
            "2026-12-25",                               // 성탄절
            "2026-12-31",                               // 연말 휴장
            // 2027
            "2027-01-01",                               // 신정
            "2027-02-08", "2027-02-09",                 // 설날, 대체
            "2027-03-01",                               // 삼일절
            "2027-05-03",                               // 노동절 대체
            "2027-05-05",                               // 어린이날
            "2027-05-13",                               // 부처님오신날
            "2027-07-19",                               // 제헌절 대체
            "2027-08-16",                               // 광복절 대체
            "2027-09-14", "2027-09-15", "2027-09-16",   // 추석
            "2027-10-04",                               // 개천절 대체
            "2027-10-11",                               // 한글날 대체
            "2027-12-27",                               // 성탄절 대체
            "2027-12-31"                                // 연말 휴장
    ).map(LocalDate::parse).collect(Collectors.toUnmodifiableSet());

    // KRX regular-session opening delays, maintained with the annual market calendar.
    // 2027 notice: https://kind.krx.co.kr/external/2026/12/17/000119/20261216003059/99303.htm
    private static final Map<LocalDate, LocalTime> DELAYED_OPENS = Map.of(
            LocalDate.of(2027, 1, 4), LocalTime.of(10, 0));

    /** Never open before an announced delayed opening or the configured session start. */
    public static LocalTime regularSessionOpen(LocalDate date, LocalTime configuredOpen) {
        LocalTime delayedOpen = DELAYED_OPENS.getOrDefault(date, configuredOpen);
        return delayedOpen.isAfter(configuredOpen) ? delayedOpen : configuredOpen;
    }

    private KrxCalendar() {
    }

    public static boolean isTradingDay(LocalDate date) {
        DayOfWeek day = date.getDayOfWeek();
        return day != DayOfWeek.SATURDAY && day != DayOfWeek.SUNDAY && !CLOSED_WEEKDAYS.contains(date);
    }

    /** Most recent trading day strictly before {@code date}. */
    public static LocalDate previousTradingDay(LocalDate date) {
        LocalDate d = date.minusDays(1);
        while (!isTradingDay(d)) {
            d = d.minusDays(1);
        }
        return d;
    }

    /** False once {@code date} is past the last year whose holidays are listed. */
    public static boolean covers(LocalDate date) {
        return date.getYear() <= LAST_COVERED_YEAR;
    }

    public static int lastCoveredYear() {
        return LAST_COVERED_YEAR;
    }
}
