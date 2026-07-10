package dev.freshslot.stub;

import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Set;

/**
 * The single source of truth for FreshSlot's business rules.
 *
 * <p>Everything here is deliberately deterministic so the black-box test suite in
 * {@code api-tests} can compute expected outcomes without inspecting server state.
 * The same constants are documented in {@code docs/business-rules.md}.
 */
public final class Rules {

    private Rules() {
    }

    /** Slots start hourly, on the hour, from 08:00 through 20:00 local time (13 slots/day). */
    public static final int FIRST_SLOT_HOUR = 8;
    public static final int LAST_SLOT_HOUR = 20;

    /** Default per-slot capacity. */
    public static final int DEFAULT_CAPACITY = 3;

    /**
     * The 08:00 slot each day is a low-capacity "flash" slot (capacity 1).
     * It exists so capacity-exhaustion tests are cheap to set up.
     */
    public static final int FLASH_SLOT_HOUR = 8;
    public static final int FLASH_SLOT_CAPACITY = 1;

    /** Orders must be placed at least this long before slot start (inclusive boundary). */
    public static final Duration DELIVERY_CUTOFF = Duration.ofHours(2);
    public static final Duration PICKUP_CUTOFF = Duration.ofHours(1);

    /** How far out (in days, in the slot's local timezone) each customer tier may book. */
    public static final int STANDARD_HORIZON_DAYS = 3;
    public static final int PREMIUM_HORIZON_DAYS = 7;

    /** No slots exist on these dates; reservations targeting them are rejected. */
    public static final Set<LocalDate> BLACKOUT_DATES = Set.of(
            LocalDate.of(2026, 11, 26),   // Thanksgiving 2026
            LocalDate.of(2026, 12, 25),   // Christmas 2026
            LocalDate.of(2027, 1, 1),     // New Year's Day 2027
            LocalDate.of(2027, 7, 4));    // Independence Day 2027

    public static Duration cutoffFor(ServiceType serviceType) {
        return serviceType == ServiceType.DELIVERY ? DELIVERY_CUTOFF : PICKUP_CUTOFF;
    }

    public static int horizonDaysFor(CustomerTier tier) {
        return tier == CustomerTier.PREMIUM ? PREMIUM_HORIZON_DAYS : STANDARD_HORIZON_DAYS;
    }

    public static int capacityFor(int startHour) {
        return startHour == FLASH_SLOT_HOUR ? FLASH_SLOT_CAPACITY : DEFAULT_CAPACITY;
    }

    /**
     * Deterministic ZIP-to-timezone mapping, loosely modeled on US ZIP geography.
     * ZIPs starting with "85" (Arizona) get America/Phoenix — the classic no-DST edge case.
     */
    public static ZoneId zoneFor(String zip) {
        if (zip.startsWith("85")) {
            return ZoneId.of("America/Phoenix");
        }
        return switch (zip.charAt(0)) {
            case '0', '1', '2', '3' -> ZoneId.of("America/New_York");
            case '4', '5', '6', '7' -> ZoneId.of("America/Chicago");
            case '8' -> ZoneId.of("America/Denver");
            default -> ZoneId.of("America/Los_Angeles");
        };
    }

    public static boolean isValidZip(String zip) {
        return zip != null && zip.matches("\\d{5}");
    }
}
