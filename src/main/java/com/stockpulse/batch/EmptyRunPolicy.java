package com.stockpulse.batch;

import com.stockpulse.calendar.KrxCalendar;
import org.springframework.stereotype.Component;

import java.time.LocalDate;

/**
 * Decides what a run with no collected prices means.
 *
 * <p>Why this exists: the batch previously treated "collected nothing" exactly like a normal run —
 * exit 0, SUCCESS notification, a report saying there was no data. A misconfiguration (no price
 * source enabled) was therefore indistinguishable from a quiet day, and went unnoticed until
 * someone read the numbers closely. Silence is the one outcome this batch must never produce.
 *
 * <p>Against that, launchd fires every calendar day, so ~115 days a year legitimately have no
 * data. Failing on all of them would train the operator to ignore failure alerts, which is the
 * same bug wearing a different hat. So days the market is closed ({@link KrxCalendar}) skip
 * quietly, and a trading day with nothing is a real failure.
 *
 * <p>The decision is made on the RUN DATE, not on today, so re-running a missed weekday still
 * demands data even when executed on a Sunday.
 */
@Component
public class EmptyRunPolicy {

    public enum Decision {
        /** Data present — run normally. */
        PROCEED,
        /** Non-trading day. Exit 0 without a report or notification, whatever was collected. */
        SKIP,
        /** No data on a trading day. Something is broken — fail loudly. */
        FAIL
    }

    public Decision decide(LocalDate runDate, int priceMetricCount) {
        // A closed day is skipped whatever arrives. The KRX source walks back to the last session
        // with data, so a Saturday run DOES collect prices — Friday's. Storing them under
        // Saturday's date creates a phantom row: Friday's close then appears three times
        // (Sat, Sun, Mon), and derived metrics count ROWS rather than dates, so every 20-day
        // figure silently shifts. Holidays do the same: 2026-12-25 and 12-28 both stored the
        // 12-24 session. There is no report to make on a day the market never opened.
        if (!KrxCalendar.isTradingDay(runDate)) {
            return Decision.SKIP;
        }
        return priceMetricCount > 0 ? Decision.PROCEED : Decision.FAIL;
    }
}
