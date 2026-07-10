package dev.freshslot.tests.support;

import dev.freshslot.tests.http.Api;
import io.restassured.response.Response;

import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;

/**
 * Thin request helpers for the six FreshSlot endpoints. Deliberately no
 * assertions and no retries in here — tests own their expectations.
 */
public final class FreshSlotApi {

    private FreshSlotApi() {
    }

    public static Response listSlots(Instant clock, LocalDate date, String zip, String serviceType) {
        return Api.specAt(clock)
                .queryParam("date", date.toString())
                .queryParam("zip", zip)
                .queryParam("serviceType", serviceType)
                .get("/v1/slots");
    }

    public static Response reserve(Instant clock, String slotId, String customerId, String tier) {
        Map<String, Object> body = new HashMap<>();
        body.put("slotId", slotId);
        body.put("customerId", customerId);
        body.put("customerTier", tier);
        return Api.specAt(clock).body(body).post("/v1/reservations");
    }

    public static Response getReservation(String reservationId) {
        return Api.spec().get("/v1/reservations/{id}", reservationId);
    }

    public static Response reschedule(Instant clock, String reservationId, String newSlotId) {
        return Api.specAt(clock)
                .body(Map.of("newSlotId", newSlotId))
                .put("/v1/reservations/{id}/reschedule", reservationId);
    }

    public static Response cancel(String reservationId) {
        return Api.spec().delete("/v1/reservations/{id}", reservationId);
    }

    public static Response capacity(String slotId) {
        return Api.spec().get("/v1/capacity/{slotId}", slotId);
    }

    /** Books a slot and returns the reservation id, failing the test on any non-201. */
    public static String mustReserve(Instant clock, String slotId, String customerId, String tier) {
        Response response = reserve(clock, slotId, customerId, tier);
        if (response.statusCode() != 201) {
            throw new AssertionError("Setup booking failed for " + slotId + ": HTTP "
                    + response.statusCode() + " " + response.asString());
        }
        return response.jsonPath().getString("reservationId");
    }
}
