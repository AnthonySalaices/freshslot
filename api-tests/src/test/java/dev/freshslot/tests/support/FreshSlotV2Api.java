package dev.freshslot.tests.support;

import dev.freshslot.tests.http.Api;
import io.restassured.response.Response;
import io.restassured.specification.RequestSpecification;

import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;

/**
 * Thin request helpers for the FreshSlot 2.0 endpoints — the v2 twin of
 * {@link FreshSlotApi}. Deliberately no assertions and no retries in here;
 * tests own their expectations.
 *
 * <p>Both test headers are per-request: {@code X-Test-Clock} (as v1) and the
 * new {@code X-Test-Weather} (PRD 8 R-8e — the injectable sky, mirroring the
 * injectable clock).
 */
public final class FreshSlotV2Api {

    /** Header the test-clock profile honors to pin the weather source per request. */
    public static final String TEST_WEATHER_HEADER = "X-Test-Weather";

    /** Replay-protection header for the four POSTs of PRD 12 R-12e. */
    public static final String IDEMPOTENCY_KEY_HEADER = "Idempotency-Key";

    private FreshSlotV2Api() {
    }

    // ---- store catalog reads (PRD 6) ----

    public static Response listStores() {
        return Api.spec().get("/v2/stores");
    }

    public static Response getStore(String storeId) {
        return Api.spec().get("/v2/stores/{id}", storeId);
    }

    public static Response resolve(String zip, String serviceType) {
        return Api.spec()
                .queryParam("zip", zip)
                .queryParam("serviceType", serviceType)
                .get("/v2/stores/resolve");
    }

    // ---- availability (store-scoped and zip-resolved) ----

    public static Response storeAvailability(Instant clock, String storeId, LocalDate date, String serviceType) {
        return storeAvailability(clock, null, storeId, date, serviceType, null);
    }

    public static Response storeAvailability(
            Instant clock, String weather, String storeId, LocalDate date, String serviceType, String serviceCode) {
        RequestSpecification request = specAt(clock, weather)
                .queryParam("date", date.toString())
                .queryParam("serviceType", serviceType);
        if (serviceCode != null) {
            request.queryParam("serviceCode", serviceCode);
        }
        return request.get("/v2/stores/{id}/availability", storeId);
    }

    /**
     * Availability with an explicit {@code tier} query parameter (fee quotes are
     * per-tier, PRD 14 R-14c). A null clock sends NO test header — the request
     * uses the app's real clock and is cache-eligible (PRD 16 R-16f).
     */
    public static Response storeAvailabilityTiered(
            Instant clock, String storeId, LocalDate date, String serviceType, String tier, String serviceCode) {
        RequestSpecification request = specAt(clock, null)
                .queryParam("date", date.toString())
                .queryParam("serviceType", serviceType);
        if (tier != null) {
            request.queryParam("tier", tier);
        }
        if (serviceCode != null) {
            request.queryParam("serviceCode", serviceCode);
        }
        return request.get("/v2/stores/{id}/availability", storeId);
    }

    public static Response zipAvailability(Instant clock, String zip, LocalDate date, String serviceType) {
        return specAt(clock, null)
                .queryParam("zip", zip)
                .queryParam("date", date.toString())
                .queryParam("serviceType", serviceType)
                .get("/v2/availability");
    }

    // ---- v2 reservations (PRDs 7–11) ----

    /** Base booking body; tests add the per-type fields (payload, rxRef, serviceCode…). */
    public static Map<String, Object> reservationBody(String windowId, String customerId, String tier) {
        Map<String, Object> body = new HashMap<>();
        body.put("windowId", windowId);
        body.put("customerId", customerId);
        body.put("customerTier", tier);
        return body;
    }

    public static Response reserve(Instant clock, Map<String, Object> body) {
        return reserve(clock, null, body);
    }

    public static Response reserve(Instant clock, String weather, Map<String, Object> body) {
        return specAt(clock, weather).body(body).post("/v2/reservations");
    }

    /** Booking POST carrying an Idempotency-Key (PRD 12 R-12e). */
    public static Response reserveKeyed(Instant clock, String idempotencyKey, Map<String, Object> body) {
        return specAt(clock, null)
                .header(IDEMPOTENCY_KEY_HEADER, idempotencyKey)
                .body(body)
                .post("/v2/reservations");
    }

    /** Books a window and returns the reservation id, failing the test on any non-201. */
    public static String mustReserve(Instant clock, Map<String, Object> body) {
        Response response = reserve(clock, body);
        if (response.statusCode() != 201) {
            throw new AssertionError("Setup booking failed for " + body.get("windowId") + ": HTTP "
                    + response.statusCode() + " " + response.asString());
        }
        return response.jsonPath().getString("reservationId");
    }

    public static Response getReservation(String reservationId) {
        return Api.spec().get("/v2/reservations/{id}", reservationId);
    }

    public static Response reschedule(Instant clock, String reservationId, String newWindowId) {
        return specAt(clock, null)
                .body(Map.of("newWindowId", newWindowId))
                .put("/v2/reservations/{id}/reschedule", reservationId);
    }

    public static Response cancel(String reservationId) {
        return Api.spec().delete("/v2/reservations/{id}", reservationId);
    }

    /**
     * Cancel with a pinned clock. Cancellation is time-sensitive whenever a
     * waitlist is watching: the promotion hold's 900 s TTL and the
     * cutoff-still-ahead scan both run on the REQUEST clock (R-13c/R-13d), so
     * rows that walk promotions must cancel on their own pinned timeline.
     */
    public static Response cancelAt(Instant clock, String reservationId) {
        return specAt(clock, null).delete("/v2/reservations/{id}", reservationId);
    }

    // ---- capacity and pools (PRD 7) ----

    public static Response capacity(Instant clock, String windowId) {
        return specAt(clock, null).get("/v2/capacity/{windowId}", windowId);
    }

    public static Response pools(Instant clock, String storeId, LocalDate date) {
        return specAt(clock, null)
                .queryParam("date", date.toString())
                .get("/v2/stores/{id}/pools", storeId);
    }

    // ---- cart holds (PRD 12) ----

    public static Response createHold(Instant clock, Map<String, Object> body) {
        return specAt(clock, null).body(body).post("/v2/holds");
    }

    public static Response createHoldKeyed(Instant clock, String idempotencyKey, Map<String, Object> body) {
        return specAt(clock, null)
                .header(IDEMPOTENCY_KEY_HEADER, idempotencyKey)
                .body(body)
                .post("/v2/holds");
    }

    /** Creates a hold and returns its id, failing the test on any non-201. */
    public static String mustCreateHold(Instant clock, Map<String, Object> body) {
        Response response = createHold(clock, body);
        if (response.statusCode() != 201) {
            throw new AssertionError("Setup hold failed for " + body.get("windowId") + ": HTTP "
                    + response.statusCode() + " " + response.asString());
        }
        return response.jsonPath().getString("holdId");
    }

    public static Response getHold(Instant clock, String holdId) {
        return specAt(clock, null).get("/v2/holds/{id}", holdId);
    }

    public static Response confirmHold(Instant clock, String holdId) {
        return specAt(clock, null).post("/v2/holds/{id}/confirm", holdId);
    }

    public static Response confirmHoldKeyed(Instant clock, String idempotencyKey, String holdId) {
        return specAt(clock, null)
                .header(IDEMPOTENCY_KEY_HEADER, idempotencyKey)
                .post("/v2/holds/{id}/confirm", holdId);
    }

    public static Response deleteHold(Instant clock, String holdId) {
        return specAt(clock, null).delete("/v2/holds/{id}", holdId);
    }

    // ---- waitlists (PRD 13) ----

    public static Response joinWaitlist(Instant clock, Map<String, Object> body) {
        return specAt(clock, null).body(body).post("/v2/waitlist");
    }

    /** Joins a waitlist and returns the entry id, failing the test on any non-201. */
    public static String mustJoinWaitlist(Instant clock, Map<String, Object> body) {
        Response response = joinWaitlist(clock, body);
        if (response.statusCode() != 201) {
            throw new AssertionError("Setup waitlist join failed for " + body.get("windowId") + ": HTTP "
                    + response.statusCode() + " " + response.asString());
        }
        return response.jsonPath().getString("waitlistId");
    }

    public static Response getWaitlistEntry(Instant clock, String waitlistId) {
        return specAt(clock, null).get("/v2/waitlist/{id}", waitlistId);
    }

    public static Response leaveWaitlist(Instant clock, String waitlistId) {
        return specAt(clock, null).delete("/v2/waitlist/{id}", waitlistId);
    }

    // ---- capacity snapshots (PRD 15) ----

    public static Response createSnapshot(Instant clock, String storeId, String date) {
        return specAt(clock, null)
                .queryParam("date", date)
                .post("/v2/stores/{id}/snapshots", storeId);
    }

    public static Response listSnapshots(Instant clock, String storeId, LocalDate date) {
        return specAt(clock, null)
                .queryParam("date", date.toString())
                .get("/v2/stores/{id}/snapshots", storeId);
    }

    public static Response getSnapshot(Instant clock, String storeId, String snapshotId) {
        return specAt(clock, null).get("/v2/stores/{id}/snapshots/{snapshotId}", storeId, snapshotId);
    }

    // ---- weather admin (PRD 8) ----

    public static Response getWeather(String storeId) {
        return Api.spec().get("/v2/admin/weather/{storeId}", storeId);
    }

    public static Response setWeather(String storeId, String condition) {
        return Api.spec()
                .body(Map.of("condition", condition))
                .put("/v2/admin/weather/{storeId}", storeId);
    }

    // ---- header plumbing ----

    private static RequestSpecification specAt(Instant clock, String weather) {
        RequestSpecification spec = clock == null ? Api.spec() : Api.specAt(clock);
        if (weather != null) {
            spec.header(TEST_WEATHER_HEADER, weather);
        }
        return spec;
    }
}
