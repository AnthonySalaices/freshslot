package dev.freshslot.stub;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeParseException;

/**
 * Slot identity is fully deterministic: {@code slot-<date>-<zip>-<serviceType>-<HH>},
 * e.g. {@code slot-2026-03-03-60601-DELIVERY-08}. A slot "exists" if its id is
 * structurally valid and its date is not a blackout date — there is no hidden catalog.
 */
public record SlotId(LocalDate date, String zip, ServiceType serviceType, int startHour) {

    public static SlotId parse(String raw) {
        if (raw == null) {
            return null;
        }
        // slot-YYYY-MM-DD-zip-TYPE-HH  ->  split into exactly 7 dash-separated pieces
        String[] parts = raw.split("-");
        if (parts.length != 7 || !"slot".equals(parts[0])) {
            return null;
        }
        try {
            LocalDate date = LocalDate.parse(parts[1] + "-" + parts[2] + "-" + parts[3]);
            String zip = parts[4];
            ServiceType type = ServiceType.parse(parts[5]);
            int hour = Integer.parseInt(parts[6]);
            if (!Rules.isValidZip(zip) || type == null
                    || hour < Rules.FIRST_SLOT_HOUR || hour > Rules.LAST_SLOT_HOUR) {
                return null;
            }
            return new SlotId(date, zip, type, hour);
        } catch (DateTimeParseException | NumberFormatException e) {
            return null;
        }
    }

    public static String format(LocalDate date, String zip, ServiceType serviceType, int startHour) {
        return "slot-%s-%s-%s-%02d".formatted(date, zip, serviceType, startHour);
    }

    public String value() {
        return format(date, zip, serviceType, startHour);
    }

    public ZoneId zone() {
        return Rules.zoneFor(zip);
    }

    public ZonedDateTime startAt() {
        return ZonedDateTime.of(date, LocalTime.of(startHour, 0), zone());
    }

    public ZonedDateTime endAt() {
        return startAt().plusHours(1);
    }

    public ZonedDateTime cutoffAt() {
        return startAt().minus(Rules.cutoffFor(serviceType));
    }

    public int capacity() {
        return Rules.capacityFor(startHour);
    }
}
