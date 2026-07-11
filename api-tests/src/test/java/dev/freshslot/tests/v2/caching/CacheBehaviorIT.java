package dev.freshslot.tests.v2.caching;

import dev.freshslot.tests.dto.v2.V2AvailabilityDto;
import dev.freshslot.tests.dto.v2.V2WindowDto;
import dev.freshslot.tests.http.Api;
import dev.freshslot.tests.support.FreshSlotV2Api;
import dev.freshslot.tests.support.Ids;
import dev.freshslot.tests.support.SeedStores;
import dev.freshslot.tests.support.SlotIds;
import io.restassured.response.Response;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * PRD 16 — the L2 read cache, tested against the app's REAL clock. These are
 * the only tests in the extended tier that send NEITHER test header: pinned
 * clocks or skies answer BYPASS (R-16f) and never populate entries, so cache
 * semantics are observable only clock-less, on near-real-time dates (the
 * store-local tomorrow).
 *
 * <p>Parallel-safety design: each method owns one seed store, so no other
 * method's mutations can evict its keys (evictions are (store, date, type)
 * prefixes), and every decision-table test in the suite BYPASSes. Bookings made
 * here are cancelled afterwards so repeated runs find capacity intact. The one
 * timing tolerance: where a HIT is expected, a MISS is retried exactly once
 * (the 30 s TTL can lapse between populate and read under CI pauses); a
 * missing read-your-writes dent is NEVER tolerated (R-16e bound 1 is 0 s).
 */
@Tag("extended")
class CacheBehaviorIT {

    private static final String CACHE_HEADER = "X-Cache-Status";

    /** AC-16.1 + AC-16.2 (availability TTL): MISS, then HIT byte-identical, then MISS after 30 s. */
    @Test
    void missThenHitThenTtlExpiry() throws InterruptedException {
        SeedStores store = SeedStores.STORE_0101;
        LocalDate tomorrow = tomorrowAt(store);
        evictByBookAndCancel(store, tomorrow, "RX_DELIVERY");

        Response miss = read(store, tomorrow, "RX_DELIVERY");
        assertThat(miss.getHeader(CACHE_HEADER)).as("first read after eviction").isEqualTo("MISS");
        Response hit = read(store, tomorrow, "RX_DELIVERY");
        if (!"HIT".equals(hit.getHeader(CACHE_HEADER))) {
            // The documented single tolerance: under full-suite load a concurrent
            // eviction (e.g. a v1 test randomly drawing this store's seed ZIP) or a
            // TTL lapse can fall between the pair. The re-read must hit the entry
            // the fresh MISS just wrote.
            miss = hit;
            hit = read(store, tomorrow, "RX_DELIVERY");
        }
        assertThat(hit.getHeader(CACHE_HEADER)).as("immediate re-read").isEqualTo("HIT");
        assertThat(hit.asString()).as("identical bodies (AC-16.1)").isEqualTo(miss.asString());

        Thread.sleep(31_000); // the 30 s TTL runs on the app's system clock - it cannot be pinned
        assertThat(read(store, tomorrow, "RX_DELIVERY").getHeader(CACHE_HEADER))
                .as("a read past the 30 s TTL recomputes (AC-16.2)").isEqualTo("MISS");
    }

    /** AC-16.6: either test header answers BYPASS and neither serves nor creates an entry. */
    @Test
    void bypassNeitherReadsNorWritesTheCache() {
        SeedStores store = SeedStores.STORE_0850;
        LocalDate tomorrow = tomorrowAt(store);
        evictByBookAndCancel(store, tomorrow, "RX_DELIVERY");

        Response pinnedClock = FreshSlotV2Api.storeAvailability(
                Instant.now(), store.storeId(), tomorrow, "RX_DELIVERY");
        assertThat(pinnedClock.getHeader(CACHE_HEADER)).as("X-Test-Clock read").isEqualTo("BYPASS");

        assertThat(read(store, tomorrow, "RX_DELIVERY").getHeader(CACHE_HEADER))
                .as("BYPASS never populated - the plain read is a MISS").isEqualTo("MISS");

        Response pinnedSky = FreshSlotV2Api.storeAvailability(
                null, "CLEAR", store.storeId(), tomorrow, "RX_DELIVERY", null);
        assertThat(pinnedSky.getHeader(CACHE_HEADER)).as("X-Test-Weather read").isEqualTo("BYPASS");

        assertThat(readExpectingHit(store, tomorrow, "RX_DELIVERY").getHeader(CACHE_HEADER))
                .as("the entry the MISS created is still live - BYPASS did not disturb it")
                .isEqualTo("HIT");
    }

    /** AC-16.4 + AC-16.3 (booking + cancel eviction): writes are visible at 0 s, always. */
    @Test
    void readYourWritesShowsTheDentImmediately() {
        SeedStores store = SeedStores.STORE_0940;
        LocalDate tomorrow = tomorrowAt(store);

        V2WindowDto target = anyOpenWindow(read(store, tomorrow, "RX_DELIVERY"));
        int before = target.remaining();

        Map<String, Object> body = FreshSlotV2Api.reservationBody(
                target.windowId(), Ids.uniqueCustomerId(), "STANDARD");
        body.put("rxRef", "rx_cache_" + System.nanoTime());
        Response booked = FreshSlotV2Api.reserve(null, body); // clock-less: a real mutation
        assertThat(booked.statusCode()).isEqualTo(201);
        String reservationId = booked.jsonPath().getString("reservationId");
        try {
            Response after = read(store, tomorrow, "RX_DELIVERY");
            assertThat(after.getHeader(CACHE_HEADER))
                    .as("synchronous eviction: the next read recomputes (AC-16.3)").isEqualTo("MISS");
            assertThat(remainingOf(after, target.windowId()))
                    .as("the dent is visible at 0 s - never tolerated missing (R-16e.1)")
                    .isEqualTo(before - 1);
        } finally {
            FreshSlotV2Api.cancel(reservationId).then().statusCode(204);
        }
        Response freed = read(store, tomorrow, "RX_DELIVERY");
        assertThat(freed.getHeader(CACHE_HEADER)).as("cancel evicts too").isEqualTo("MISS");
        assertThat(remainingOf(freed, target.windowId()))
                .as("my cancel is never hidden behind a cached read (AC-16.4)").isEqualTo(before);
    }

    /** AC-16.3 (v1 bridge) + AC-16.9: a v1 booking evicts the v2 pair listing; v1 is never cached. */
    @Test
    void v1BookingCrossEvictsTheV2PairListing() {
        SeedStores store = SeedStores.STORE_0785;
        LocalDate tomorrow = tomorrowAt(store);

        Response warm = readExpectingHit(store, tomorrow, "DELIVERY");
        assertThat(warm.getHeader(CACHE_HEADER)).isEqualTo("HIT");
        V2WindowDto target = anyOpenWindow(warm);
        int hour = Integer.parseInt(target.startTime().substring(0, 2));
        String slotId = SlotIds.slotId(tomorrow, store.zip(), "DELIVERY", hour);

        // Clock-less v1 booking, raw spec: also proves v1 carries no cache header.
        Response v1Booked = Api.spec()
                .body(Map.of("slotId", slotId, "customerId", Ids.uniqueCustomerId(),
                        "customerTier", "STANDARD"))
                .post("/v1/reservations");
        assertThat(v1Booked.statusCode()).isEqualTo(201);
        assertThat(v1Booked.getHeader(CACHE_HEADER))
                .as("v1 responses carry no X-Cache-Status (AC-16.9)").isNull();
        String v1ReservationId = v1Booked.jsonPath().getString("reservationId");
        try {
            Response after = read(store, tomorrow, "DELIVERY");
            assertThat(after.getHeader(CACHE_HEADER))
                    .as("one ledger: the bridge evicted the v2 keys (R-16d)").isEqualTo("MISS");
            assertThat(remainingOf(after, target.windowId()))
                    .as("the v1 booking dents the v2 view").isEqualTo(target.remaining() - 1);
        } finally {
            cancelV1(v1ReservationId);
        }
    }

    /** AC-16.7: a durable weather-source change evicts DRONE keys only. */
    @Test
    void weatherChangeEvictsDroneKeysOnly() {
        SeedStores store = SeedStores.STORE_0460;
        LocalDate tomorrow = tomorrowAt(store);
        try {
            assertThat(readExpectingHit(store, tomorrow, "DRONE_DELIVERY").getHeader(CACHE_HEADER))
                    .isEqualTo("HIT");
            assertThat(readExpectingHit(store, tomorrow, "RX_DELIVERY").getHeader(CACHE_HEADER))
                    .isEqualTo("HIT");

            FreshSlotV2Api.setWeather(store.storeId(), "HIGH_WINDS").then().statusCode(200);

            assertThat(read(store, tomorrow, "DRONE_DELIVERY").getHeader(CACHE_HEADER))
                    .as("every DRONE key for the store evicted").isEqualTo("MISS");
            // The 30s TTL can lapse between the warm-up and this read under
            // full-suite load, which is indistinguishable from eviction in one
            // sample. One re-warm + fresh durable weather change bounds the
            // window to milliseconds: true over-eviction reproduces on the
            // retry, a TTL lapse cannot.
            Response rxAfter = read(store, tomorrow, "RX_DELIVERY");
            if (!"HIT".equals(rxAfter.getHeader(CACHE_HEADER))) {
                read(store, tomorrow, "RX_DELIVERY"); // MISS repopulates the key
                FreshSlotV2Api.setWeather(store.storeId(), "THUNDERSTORM").then().statusCode(200);
                rxAfter = read(store, tomorrow, "RX_DELIVERY");
            }
            assertThat(rxAfter.getHeader(CACHE_HEADER))
                    .as("other types' entries survive").isEqualTo("HIT");
        } finally {
            FreshSlotV2Api.setWeather(store.storeId(), "CLEAR").then().statusCode(200);
        }
    }

    /** AC-16.5: tier is in the key — STANDARD never warms PREMIUM, fee blocks never leak. */
    @Test
    void tierKeyingNeverLeaksAcrossTiers() {
        SeedStores store = SeedStores.STORE_0202;
        LocalDate tomorrow = tomorrowAt(store);
        evictByBookAndCancel(store, tomorrow, "DRONE_DELIVERY");

        Response standard = read(store, tomorrow, "DRONE_DELIVERY");
        assertThat(standard.getHeader(CACHE_HEADER)).isEqualTo("MISS");
        assertThat(readExpectingHit(store, tomorrow, "DRONE_DELIVERY").getHeader(CACHE_HEADER))
                .as("STANDARD key warm").isEqualTo("HIT");

        Response premium = readTiered(store, tomorrow, "DRONE_DELIVERY", "PREMIUM");
        assertThat(premium.getHeader(CACHE_HEADER))
                .as("a warm STANDARD entry never serves PREMIUM").isEqualTo("MISS");
        assertThat(anyOpenWindow(premium).fees().baseFee())
                .as("PREMIUM sees its own half-up 5.00 quote").isEqualTo("5.00");
        assertThat(anyOpenWindow(standard).fees().baseFee())
                .as("STANDARD saw the 9.99 quote").isEqualTo("9.99");
    }

    /**
     * AC-16.8, the deterministically-testable part: time rules are recomputed
     * on every read, so neither a MISS nor a HIT for the store-local TODAY may
     * offer a window whose cutoff has already passed. (Catching a cutoff that
     * crosses BETWEEN two warm reads needs a boundary-straddling wall clock we
     * cannot pin — the cache would answer BYPASS — so that half is asserted as
     * a subset relation instead of an exact drop.)
     */
    @Test
    void warmReadsNeverOfferAPastCutoffWindow() {
        SeedStores store = SeedStores.STORE_0101;
        LocalDate today = LocalDate.now(store.zone());

        Response first = read(store, today, "RX_DELIVERY");
        Response second = read(store, today, "RX_DELIVERY");
        for (Response response : new Response[] {first, second}) {
            Instant readAt = Instant.now();
            for (V2WindowDto window : response.as(V2AvailabilityDto.class).windows()) {
                // cutoffAt is the ISO offset form (minute precision), e.g. 2026-07-11T07:00-04:00
                assertThat(java.time.OffsetDateTime.parse(window.cutoffAt()).toInstant())
                        .as("no served window may be past its cutoff (R-16c), status %s",
                                response.getHeader(CACHE_HEADER))
                        .isAfter(readAt.minusSeconds(60));
            }
        }
        assertThat(second.as(V2AvailabilityDto.class).windows().stream().map(V2WindowDto::windowId))
                .as("a warm read can only ever drop windows, never resurrect them")
                .allMatch(id -> first.asString().contains(id));
    }

    // ---- helpers ----

    private static LocalDate tomorrowAt(SeedStores store) {
        return LocalDate.now(store.zone()).plusDays(1);
    }

    /** Plain clock-less availability read — the only cache-eligible request shape. */
    private static Response read(SeedStores store, LocalDate date, String serviceType) {
        return FreshSlotV2Api.storeAvailability(null, store.storeId(), date, serviceType);
    }

    private static Response readTiered(SeedStores store, LocalDate date, String serviceType, String tier) {
        return FreshSlotV2Api.storeAvailabilityTiered(null, store.storeId(), date, serviceType, tier, null);
    }

    /**
     * A read that must be a HIT. One MISS is tolerated with a single re-read —
     * and ONLY here: the populate happened over real network time and the 30 s
     * TTL can lapse under load. The re-read must then hit its fresh entry.
     */
    private static Response readExpectingHit(SeedStores store, LocalDate date, String serviceType) {
        Response response = read(store, date, serviceType);
        if (!"HIT".equals(response.getHeader(CACHE_HEADER))) {
            response = read(store, date, serviceType);
        }
        return response;
    }

    /**
     * Deterministic MISS setup: a booking-and-cancel pair on the target scope
     * synchronously evicts every (store, date, type) key (R-16d) and leaves
     * capacity exactly as found.
     */
    private static void evictByBookAndCancel(SeedStores store, LocalDate date, String serviceType) {
        V2WindowDto window = anyOpenWindow(read(store, date, serviceType));
        Map<String, Object> body = FreshSlotV2Api.reservationBody(
                window.windowId(), Ids.uniqueCustomerId(), "STANDARD");
        if ("RX_DELIVERY".equals(serviceType)) {
            body.put("rxRef", "rx_cache_" + System.nanoTime());
        } else if ("DRONE_DELIVERY".equals(serviceType)) {
            body.put("payloadLbs", 1.00);
            body.put("dropoffLat", store.lat());
            body.put("dropoffLon", store.lon());
        }
        Response booked = FreshSlotV2Api.reserve(null, body);
        assertThat(booked.statusCode())
                .as("evictor booking on %s".formatted(window.windowId())).isEqualTo(201);
        FreshSlotV2Api.cancel(booked.jsonPath().getString("reservationId")).then().statusCode(204);
    }

    private static V2WindowDto anyOpenWindow(Response listed) {
        assertThat(listed.statusCode()).isEqualTo(200);
        return listed.as(V2AvailabilityDto.class).windows().stream()
                .filter(window -> window.remaining() != null && window.remaining() > 0)
                .reduce((first, second) -> second) // latest hour: least contended near real time
                .orElseThrow(() -> new AssertionError(
                        "no open window to work with in " + listed.asString()));
    }

    private static int remainingOf(Response listed, String windowId) {
        return listed.as(V2AvailabilityDto.class).windows().stream()
                .filter(window -> windowId.equals(window.windowId()))
                .findFirst()
                .orElseThrow(() -> new AssertionError(windowId + " missing from " + listed.asString()))
                .remaining();
    }

    private static void cancelV1(String reservationId) {
        Api.spec().delete("/v1/reservations/{id}", reservationId).then().statusCode(204);
    }
}
