package dev.freshslot.tests.support;

import java.security.SecureRandom;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.Month;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;

/**
 * Unique per-test target dates for the v2 surface. Unlike v1 (where a fresh ZIP
 * isolates a test), 2.0 stores are a FIXED shared seed — isolation comes from the
 * other key dimension: v2 windows are keyed by (store, date, type), so a test that
 * owns a unique future date owns every window on it and rows stay independent
 * under the suite's 8-way parallelism.
 *
 * <p>Dates come from a non-repeating sequence (random start, prime stride) over a
 * ~2.9-year future range (2027-02-01 .. 2029-12-31), exactly the {@link Ids}
 * discipline. The sequence never returns a global blackout date (PRD 5 R-5e) or a
 * seeded per-store holiday-override date (PRD 6 R-6f) — those are deliberate
 * fixtures pinned by dedicated rows, never accidental collateral.
 */
public final class V2TestData {

    /** First allocatable date — safely past the 2027-01-01 blackout. */
    private static final LocalDate START = LocalDate.of(2027, 2, 1);
    /** Days in the allocation range (through 2029-12-31). */
    private static final int SPAN = 1064;
    private static final int STRIDE = 7_919; // prime, coprime with SPAN -> full-cycle sequence
    private static final AtomicInteger SEQ =
            new AtomicInteger(new SecureRandom().nextInt(SPAN));

    /** Global blackouts (v1-seeded) + seed holiday overrides — never handed out. */
    private static final Set<LocalDate> EXCLUDED = Set.of(
            LocalDate.of(2026, 11, 26), LocalDate.of(2026, 12, 25),
            LocalDate.of(2027, 1, 1), LocalDate.of(2027, 7, 4),
            LocalDate.of(2026, 12, 24), LocalDate.of(2026, 9, 7));

    private V2TestData() {
    }

    /** A unique Monday–Saturday date (default store hours 07:00–22:00 apply). */
    public static LocalDate uniqueDate() {
        return uniqueDate(d -> d.getDayOfWeek() != DayOfWeek.SUNDAY);
    }

    /** A unique date on the given day of week (Sunday hours differ: 09:00–19:00). */
    public static LocalDate uniqueDate(DayOfWeek dayOfWeek) {
        return uniqueDate(d -> d.getDayOfWeek() == dayOfWeek);
    }

    /**
     * A unique Monday–Saturday date in the given month (drone twilight envelopes
     * are per-month, PRD 8 R-8d).
     */
    public static LocalDate uniqueDateInMonth(Month month) {
        return uniqueDate(d -> d.getMonth() == month && d.getDayOfWeek() != DayOfWeek.SUNDAY);
    }

    private static LocalDate uniqueDate(Predicate<LocalDate> constraint) {
        // Each draw consumes a sequence position, so filtered draws stay non-repeating.
        for (int i = 0; i < SPAN; i++) {
            LocalDate candidate =
                    START.plusDays(Math.floorMod(SEQ.getAndAdd(STRIDE), SPAN));
            if (!EXCLUDED.contains(candidate) && constraint.test(candidate)) {
                return candidate;
            }
        }
        throw new IllegalStateException("date allocation range exhausted");
    }

    /**
     * Resolves a decision-table {@code dateSpec} cell: empty → a unique Mon–Sat
     * date; a day-of-week name → a unique date on that day; a month name → a
     * unique Mon–Sat date in that month; an ISO date → that exact date (only for
     * the seeded fixture dates — blackouts and holiday overrides — whose rows
     * are read-only or expected rejections, so sharing them is safe).
     */
    public static LocalDate dateFor(String spec) {
        if (spec == null || spec.isBlank()) {
            return uniqueDate();
        }
        try {
            return uniqueDate(DayOfWeek.valueOf(spec));
        } catch (IllegalArgumentException notADayOfWeek) {
            try {
                return uniqueDateInMonth(Month.valueOf(spec));
            } catch (IllegalArgumentException notAMonth) {
                return LocalDate.parse(spec);
            }
        }
    }

    /**
     * The instant at which a wall clock in {@code zone} reads {@code localTime} on
     * {@code date}. Every v2 rule (horizon, cutoff, "today") is evaluated in the
     * STORE's timezone (PRD 6 R-6g), so decision-table rows pin their clock as
     * store-local wall time relative to the row's allocated target date.
     */
    public static Instant clockAt(LocalDate date, String localTime, ZoneId zone) {
        return ZonedDateTime.of(date, LocalTime.parse(localTime), zone).toInstant();
    }

    /** {@link #clockAt} shifted {@code daysBefore} days ahead of the target date. */
    public static Instant clockDaysBefore(LocalDate target, int daysBefore, String localTime, ZoneId zone) {
        return clockAt(target.minusDays(daysBefore), localTime, zone);
    }

    /** A unique, well-formed rxRef (opaque by contract, PRD 9 R-9e). */
    public static String uniqueRxRef() {
        return "rx_" + Long.toHexString(System.nanoTime())
                + "_" + Math.floorMod(SEQ.getAndAdd(STRIDE), SPAN);
    }
}
