package dev.freshslot.tests.support;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;

/**
 * Builders for well-formed v2 booking bodies with each type's required fields
 * (TECH-SPEC §2.6): drones need payload + dropoff (default: 1.00 lbs to the
 * store's own coordinates — 0.00 mi, always in range), RX needs an opaque
 * rxRef, AUTO_CARE a menu serviceCode. Tests override or remove fields to
 * probe the per-row rule; setup bookings use these defaults verbatim.
 */
public final class V2Bookings {

    private V2Bookings() {
    }

    public static Map<String, Object> body(
            SeedStores store, LocalDate date, String serviceType, String startHHmm, String tier) {
        return body(store, date, serviceType, startHHmm, tier, "OIL_CHANGE");
    }

    public static Map<String, Object> body(
            SeedStores store, LocalDate date, String serviceType, String startHHmm, String tier,
            String serviceCode) {
        String windowId = WindowIds.windowId(store, date, serviceType, startHHmm);
        Map<String, Object> body =
                FreshSlotV2Api.reservationBody(windowId, Ids.uniqueCustomerId(), tier);
        switch (serviceType) {
            case "DRONE_DELIVERY" -> {
                body.put("payloadLbs", 1.00);
                body.put("dropoffLat", store.lat());
                body.put("dropoffLon", store.lon());
            }
            case "RX_DELIVERY" -> body.put("rxRef", V2TestData.uniqueRxRef());
            case "AUTO_CARE" -> body.put("serviceCode", serviceCode);
            default -> {
                // DELIVERY / PICKUP / ON_DEMAND carry no per-type fields.
            }
        }
        return body;
    }

    /**
     * A clock instant that makes an untouched row's horizon and cutoff arithmetic
     * pass in the store's zone: ON_DEMAND is today-only (clock 06:00 on the target
     * date itself, before every window's order-by instant); everything else books
     * two days out at 09:00 — inside both tiers' horizons, ahead of every cutoff.
     */
    public static Instant defaultClock(SeedStores store, LocalDate date, String serviceType) {
        return "ON_DEMAND".equals(serviceType)
                ? V2TestData.clockAt(date, "06:00", store.zone())
                : V2TestData.clockDaysBefore(date, 2, "09:00", store.zone());
    }
}
