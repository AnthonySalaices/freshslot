package dev.freshslot.tests.support;

import java.time.Instant;
import java.time.LocalDate;

/**
 * Cross-RUN isolation for exact-counter rows. {@link V2TestData}'s sequence
 * guarantees no two tests in one JVM share a date — but the app under test is
 * long-lived, and a fresh run's random-start sequence can re-draw a (store,
 * date) an earlier run already dented (bookings, holds, mutation counters).
 * Rows that assert absolute numbers (booked/remaining/U, snapshot seqs, the
 * 25-mutation counter) therefore verify their claim before relying on it:
 * draw, inspect, redraw on the rare collision.
 *
 * <p>This is a read-only guard — it books nothing and never mutates state.
 * (The capacity read may lazily sweep a stale hold left by a previous run;
 * that is the release the row wants completed anyway.)
 */
public final class V2Isolation {

    private static final int MAX_DRAWS = 25;

    private V2Isolation() {
    }

    /** A unique date on which every named (store, serviceType, start) window is untouched. */
    public static LocalDate virginWindowDate(SeedStores store, String serviceType, String... startHHmms) {
        return draw(store, serviceType, startHHmms, false);
    }

    /**
     * A unique date with an untouched RX 14:00 window AND an empty snapshot
     * ledger for (store, date) — the precondition for exact seq arithmetic.
     */
    public static LocalDate virginSnapshotDate(SeedStores store) {
        return draw(store, "RX_DELIVERY", new String[] {"1400"}, true);
    }

    private static LocalDate draw(
            SeedStores store, String serviceType, String[] startHHmms, boolean requireNoSnapshots) {
        for (int attempt = 0; attempt < MAX_DRAWS; attempt++) {
            LocalDate date = V2TestData.uniqueDate();
            Instant clock = V2Bookings.defaultClock(store, date, serviceType);
            if (!allUntouched(clock, store, date, serviceType, startHHmms)) {
                continue; // a previous run owned this date - redraw
            }
            if (requireNoSnapshots && !FreshSlotV2Api.listSnapshots(clock, store.storeId(), date)
                    .then().statusCode(200).extract().jsonPath().getList("snapshots").isEmpty()) {
                continue;
            }
            return date;
        }
        throw new AssertionError(
                "no virgin (" + store + ", " + serviceType + ") date in "
                        + MAX_DRAWS + " draws - consider restarting the app with a fresh database");
    }

    /**
     * A whole-day guard for rows that count or fill windows across a grid: a
     * {@link V2TestData#dateFor(String)} draw on which every named window is
     * untouched. Exact ISO specs (the shared read-only fixture dates) pass
     * through unguarded. Windows that do not exist on a candidate day (Sunday
     * hours, drone envelopes, non-offered types) answer non-200 and cannot be
     * dirty, so they are skipped.
     */
    public static LocalDate virginDayDate(
            SeedStores store, String serviceType, String dateSpec, String... startHHmms) {
        if (dateSpec != null && !dateSpec.isBlank() && dateSpec.contains("-")) {
            return V2TestData.dateFor(dateSpec); // pinned fixture date - shared by design
        }
        for (int attempt = 0; attempt < MAX_DRAWS; attempt++) {
            LocalDate date = V2TestData.dateFor(dateSpec == null ? "" : dateSpec);
            Instant clock = V2Bookings.defaultClock(store, date, serviceType);
            if (allUntouched(clock, store, date, serviceType, startHHmms)) {
                return date;
            }
        }
        throw new AssertionError(
                "no virgin (" + store + ", " + serviceType + ") day in "
                        + MAX_DRAWS + " draws - consider restarting the app with a fresh database");
    }

    /** Hourly grid starts, e.g. {@code grid(8, 18)} = 0800..1800. */
    public static String[] grid(int fromHour, int toHourInclusive) {
        String[] starts = new String[toHourInclusive - fromHour + 1];
        for (int hour = fromHour; hour <= toHourInclusive; hour++) {
            starts[hour - fromHour] = "%02d00".formatted(hour);
        }
        return starts;
    }

    private static boolean allUntouched(
            Instant clock, SeedStores store, LocalDate date, String serviceType, String[] starts) {
        for (String start : starts) {
            String windowId = WindowIds.windowId(store, date, serviceType, start);
            var capacity = FreshSlotV2Api.capacity(clock, windowId);
            if (capacity.statusCode() != 200) {
                continue; // no such window that day - nothing to be dirty
            }
            if (capacity.jsonPath().getInt("booked") != 0) {
                return false;
            }
        }
        return true;
    }
}
