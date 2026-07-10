package dev.freshslot.stub;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * All business logic and in-memory state. Methods that touch reservation/capacity
 * state are synchronized: the stub trades throughput for the strict atomicity the
 * test suite's invariants assert (capacity never exceeded, reschedule-all-or-nothing).
 */
public class FreshSlotService {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm");

    private final Map<String, Reservation> reservations = new HashMap<>();
    private final Map<String, Integer> reservedBySlot = new HashMap<>();

    // ---------------------------------------------------------------- slots

    public Map<String, Object> listSlots(String dateRaw, String zip, String serviceTypeRaw, Instant now) {
        if (dateRaw == null || dateRaw.isBlank()) {
            throw ApiException.validation("Query parameter 'date' is required (YYYY-MM-DD)");
        }
        LocalDate date;
        try {
            date = LocalDate.parse(dateRaw);
        } catch (Exception e) {
            throw ApiException.validation("Query parameter 'date' must be YYYY-MM-DD, got: " + dateRaw);
        }
        if (!Rules.isValidZip(zip)) {
            throw ApiException.validation("Query parameter 'zip' must be a 5-digit ZIP code");
        }
        ServiceType serviceType = ServiceType.parse(serviceTypeRaw);
        if (serviceType == null) {
            throw ApiException.validation("Query parameter 'serviceType' must be DELIVERY or PICKUP");
        }

        ZoneId zone = Rules.zoneFor(zip);
        boolean blackout = Rules.BLACKOUT_DATES.contains(date);
        LocalDate today = now.atZone(zone).toLocalDate();
        boolean beyondHorizon = date.isAfter(today.plusDays(Rules.PREMIUM_HORIZON_DAYS));

        List<Map<String, Object>> slots = new ArrayList<>();
        if (!blackout && !beyondHorizon) {
            for (int hour = Rules.FIRST_SLOT_HOUR; hour <= Rules.LAST_SLOT_HOUR; hour++) {
                SlotId slot = new SlotId(date, zip, serviceType, hour);
                if (now.isAfter(slot.cutoffAt().toInstant())) {
                    continue; // past cutoff (this also filters out every slot of a past date)
                }
                int remaining = remainingFor(slot);
                if (remaining <= 0) {
                    continue;
                }
                slots.add(slotJson(slot, remaining));
            }
        }

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("date", date.toString());
        body.put("zip", zip);
        body.put("serviceType", serviceType.name());
        body.put("timezone", zone.getId());
        body.put("blackout", blackout);
        body.put("slots", slots);
        return body;
    }

    public Map<String, Object> capacity(String slotIdRaw) {
        SlotId slot = SlotId.parse(slotIdRaw);
        if (slot == null || Rules.BLACKOUT_DATES.contains(slot.date())) {
            throw ApiException.slotNotFound(slotIdRaw);
        }
        int reserved = reservedFor(slot.value());
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("slotId", slot.value());
        body.put("capacity", slot.capacity());
        body.put("reserved", reserved);
        body.put("remaining", slot.capacity() - reserved);
        return body;
    }

    // ------------------------------------------------------------ reservations

    public synchronized Map<String, Object> reserve(Map<String, Object> req, Instant now) {
        String slotIdRaw = stringField(req, "slotId");
        String customerId = stringField(req, "customerId");
        String tierRaw = stringField(req, "customerTier");
        if (slotIdRaw == null || slotIdRaw.isBlank()) {
            throw ApiException.validation("Body field 'slotId' is required");
        }
        if (customerId == null || customerId.isBlank()) {
            throw ApiException.validation("Body field 'customerId' is required");
        }
        CustomerTier tier = CustomerTier.parse(tierRaw);
        if (tier == null) {
            throw ApiException.validation("Body field 'customerTier' must be STANDARD or PREMIUM");
        }

        SlotId slot = validateBookableSlot(slotIdRaw, tier, now);

        Reservation res = new Reservation(
                "res-" + UUID.randomUUID(), slot.value(), customerId, tier, now);
        reservations.put(res.reservationId, res);
        reservedBySlot.merge(slot.value(), 1, Integer::sum);
        return reservationJson(res);
    }

    public synchronized Map<String, Object> getReservation(String id) {
        Reservation res = reservations.get(id);
        if (res == null) {
            throw ApiException.reservationNotFound(id);
        }
        return reservationJson(res);
    }

    public synchronized Map<String, Object> reschedule(String id, Map<String, Object> req, Instant now) {
        Reservation res = reservations.get(id);
        if (res == null) {
            throw ApiException.reservationNotFound(id);
        }
        if (!"CONFIRMED".equals(res.status)) {
            throw ApiException.reservationCancelled(id);
        }
        String newSlotIdRaw = stringField(req, "newSlotId");
        if (newSlotIdRaw == null || newSlotIdRaw.isBlank()) {
            throw ApiException.validation("Body field 'newSlotId' is required");
        }
        if (newSlotIdRaw.equals(res.slotId)) {
            return reservationJson(res); // no-op reschedule to the same slot
        }

        // Validate the target slot completely BEFORE touching any state: a failed
        // reschedule must leave the original reservation and both slots untouched.
        SlotId newSlot = validateBookableSlot(newSlotIdRaw, res.customerTier, now);

        reservedBySlot.merge(res.slotId, -1, Integer::sum);
        reservedBySlot.merge(newSlot.value(), 1, Integer::sum);
        res.rescheduledFrom = res.slotId;
        res.slotId = newSlot.value();
        res.updatedAt = now;
        return reservationJson(res);
    }

    public synchronized boolean cancel(String id) {
        Reservation res = reservations.get(id);
        if (res == null) {
            throw ApiException.reservationNotFound(id);
        }
        if ("CANCELLED".equals(res.status)) {
            return false; // idempotent: already cancelled, capacity already released
        }
        res.status = "CANCELLED";
        reservedBySlot.merge(res.slotId, -1, Integer::sum);
        return true;
    }

    // ---------------------------------------------------------------- rules

    /**
     * Shared validation chain for booking and rescheduling. Precedence (documented
     * in docs/business-rules.md): slot existence -> blackout -> horizon -> cutoff -> capacity.
     */
    private SlotId validateBookableSlot(String slotIdRaw, CustomerTier tier, Instant now) {
        SlotId slot = SlotId.parse(slotIdRaw);
        if (slot == null) {
            throw ApiException.slotNotFound(slotIdRaw);
        }
        if (Rules.BLACKOUT_DATES.contains(slot.date())) {
            throw ApiException.blackout(slot.value());
        }
        LocalDate today = now.atZone(slot.zone()).toLocalDate();
        int horizonDays = Rules.horizonDaysFor(tier);
        if (slot.date().isAfter(today.plusDays(horizonDays))) {
            throw ApiException.horizonExceeded(tier, horizonDays);
        }
        if (now.isAfter(slot.cutoffAt().toInstant())) {
            throw ApiException.cutoffPassed(slot.value());
        }
        if (remainingFor(slot) <= 0) {
            throw ApiException.slotFull(slot.value());
        }
        return slot;
    }

    private int reservedFor(String slotId) {
        return reservedBySlot.getOrDefault(slotId, 0);
    }

    private int remainingFor(SlotId slot) {
        return slot.capacity() - reservedFor(slot.value());
    }

    // ------------------------------------------------------------- rendering

    private Map<String, Object> slotJson(SlotId slot, int remaining) {
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("slotId", slot.value());
        json.put("date", slot.date().toString());
        json.put("startTime", slot.startAt().toLocalTime().format(TIME));
        json.put("endTime", slot.endAt().toLocalTime().format(TIME));
        json.put("timezone", slot.zone().getId());
        json.put("zip", slot.zip());
        json.put("serviceType", slot.serviceType().name());
        json.put("capacity", slot.capacity());
        json.put("remaining", remaining);
        json.put("cutoffAt", slot.cutoffAt().toOffsetDateTime().toString());
        return json;
    }

    private Map<String, Object> reservationJson(Reservation res) {
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("reservationId", res.reservationId);
        json.put("slotId", res.slotId);
        json.put("customerId", res.customerId);
        json.put("customerTier", res.customerTier.name());
        json.put("status", res.status);
        json.put("rescheduledFrom", res.rescheduledFrom);
        json.put("createdAt", res.createdAt.toString());
        json.put("updatedAt", res.updatedAt.toString());
        return json;
    }

    private static String stringField(Map<String, Object> body, String field) {
        Object value = body.get(field);
        return value instanceof String s ? s : null;
    }
}
