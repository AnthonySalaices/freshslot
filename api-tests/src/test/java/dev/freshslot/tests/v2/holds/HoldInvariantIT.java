package dev.freshslot.tests.v2.holds;

import dev.freshslot.tests.dto.v2.V2CapacityDto;
import dev.freshslot.tests.support.FreshSlotV2Api;
import dev.freshslot.tests.support.SeedStores;
import dev.freshslot.tests.support.V2Bookings;
import dev.freshslot.tests.support.V2Isolation;
import io.restassured.response.Response;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Tag;
import net.jqwik.api.constraints.IntRange;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Property-based invariant for PRD 12: across any random mix of hold creates,
 * confirms, deletes and expiries on one window, <b>booked (reservations +
 * unexpired holds) never exceeds the effective capacity</b>, every loser gets a
 * clean 409, and walking the clock past every TTL releases the unconfirmed
 * remainder <b>exactly once</b> — a re-read moves nothing.
 *
 * <p>The window is RX 14:00 (effective capacity 2 = min(C 3, P 2)); expiry is
 * walked with a second pinned clock 601 s out, never slept.
 */
@Tag("extended")
class HoldInvariantIT {

    @Property(tries = 15)
    void bookedPlusActiveHoldsNeverExceedCapacityAndExpiryReleasesExactlyOnce(
            @ForAll @IntRange(min = 0, max = 4) int holdAttempts,
            @ForAll @IntRange(min = 0, max = 3) int bookAttempts,
            @ForAll @IntRange(min = 0, max = 2) int confirms,
            @ForAll @IntRange(min = 0, max = 2) int deletes) {

        SeedStores store = SeedStores.STORE_0850;
        String serviceType = "RX_DELIVERY";
        LocalDate date = V2Isolation.virginWindowDate(store, serviceType, "1400");
        Instant clock = V2Bookings.defaultClock(store, date, serviceType);
        String windowId = dev.freshslot.tests.support.WindowIds.windowId(store, date, serviceType, "1400");
        int capacity = 2;

        // Phase 1 - interleaved random pressure: hold, book, hold, book, ...
        List<String> holds = new ArrayList<>();
        int booked = 0;
        int holdsTried = 0;
        int booksTried = 0;
        for (int i = 0; i < holdAttempts + bookAttempts; i++) {
            boolean tryHold = holdsTried < holdAttempts
                    && (booksTried >= bookAttempts || i % 2 == 0);
            Response response = tryHold
                    ? FreshSlotV2Api.createHold(clock, V2Bookings.body(store, date, serviceType, "1400", "STANDARD"))
                    : FreshSlotV2Api.reserve(clock, V2Bookings.body(store, date, serviceType, "1400", "STANDARD"));
            assertThat(response.statusCode()).as("accept or clean 409, never anything else").isIn(201, 409);
            if (tryHold) {
                holdsTried++;
                if (response.statusCode() == 201) {
                    holds.add(response.jsonPath().getString("holdId"));
                }
            } else {
                booksTried++;
                if (response.statusCode() == 201) {
                    booked++;
                }
            }
        }

        V2CapacityDto underPressure = capacity(clock, windowId);
        assertThat(underPressure.booked())
                .as("reservations + unexpired holds never exceed the effective capacity (R-12d)")
                .isEqualTo(booked + holds.size())
                .isLessThanOrEqualTo(capacity);
        assertThat(underPressure.activeHolds()).isEqualTo(holds.size());

        // Phase 2 - resolve a random prefix of the holds: confirm some, delete some.
        int confirmed = 0;
        int deleted = 0;
        for (String holdId : List.copyOf(holds)) {
            if (confirmed < confirms) {
                FreshSlotV2Api.confirmHold(clock, holdId).then().statusCode(201);
                confirmed++;
            } else if (deleted < deletes) {
                FreshSlotV2Api.deleteHold(clock, holdId).then().statusCode(204);
                deleted++;
            }
        }
        int settled = booked + confirmed; // deletes released theirs; the rest will expire

        // Phase 3 - walk past every TTL: the unconfirmed remainder expires exactly once.
        Instant afterExpiry = clock.plusSeconds(601);
        for (int read = 0; read < 2; read++) {
            V2CapacityDto expired = capacity(afterExpiry, windowId);
            assertThat(expired.booked())
                    .as("read %d at TTL+1s: only reservations remain (R-12c)", read)
                    .isEqualTo(settled);
            assertThat(expired.activeHolds()).as("read %d: no live holds", read).isZero();
            assertThat(expired.remaining())
                    .as("read %d: expiry released the rest exactly once", read)
                    .isEqualTo(capacity - settled);
        }
    }

    private static V2CapacityDto capacity(Instant clock, String windowId) {
        return FreshSlotV2Api.capacity(clock, windowId)
                .then().statusCode(200).extract().as(V2CapacityDto.class);
    }
}
