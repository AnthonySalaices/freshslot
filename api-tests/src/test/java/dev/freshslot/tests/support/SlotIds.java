package dev.freshslot.tests.support;

import java.time.LocalDate;

/**
 * Builds the API's deterministic slot ids: {@code slot-<date>-<zip>-<serviceType>-<HH>}.
 * Slot identity is part of FreshSlot's public contract, which is what makes
 * fully black-box capacity and reschedule tests possible.
 */
public final class SlotIds {

    private SlotIds() {
    }

    public static String slotId(LocalDate date, String zip, String serviceType, int startHour) {
        return "slot-%s-%s-%s-%02d".formatted(date, zip, serviceType, startHour);
    }
}
