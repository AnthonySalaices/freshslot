package dev.freshslot.tests.support;

import java.time.Instant;
import java.time.LocalDate;

/**
 * Fixed instants the suite pins via the X-Test-Clock header so every run — today
 * or in five years — evaluates the same time-based rules against the same "now".
 *
 * <p>In a real black-box setup the application under test won't accept a clock
 * header; there the equivalent tests compute request times relative to the real
 * clock, or the app exposes a time-travel hook in pre-production. See README.
 */
public final class TestClocks {

    private TestClocks() {
    }

    /** Monday 2026-03-02 15:00 UTC = 09:00 in Chicago, 10:00 in New York, 07:00 in LA. */
    public static final Instant BASE = Instant.parse("2026-03-02T15:00:00Z");

    /** The local date in the Chicago region at {@link #BASE}. */
    public static final LocalDate BASE_DATE_CHICAGO = LocalDate.of(2026, 3, 2);

    /** Two days out from BASE — inside every tier's booking horizon. */
    public static final LocalDate NEAR_DATE = LocalDate.of(2026, 3, 4);

    /** Two days before the 2026-11-26 blackout. */
    public static final Instant BEFORE_BLACKOUT = Instant.parse("2026-11-24T12:00:00Z");

    public static final LocalDate BLACKOUT_DATE = LocalDate.of(2026, 11, 26);
}
