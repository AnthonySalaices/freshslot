package dev.freshslot.tests.v2.picktime;

import dev.freshslot.tests.dto.ErrorDto;
import dev.freshslot.tests.dto.v2.V2AvailabilityDto;
import dev.freshslot.tests.dto.v2.V2ReservationDto;
import dev.freshslot.tests.dto.v2.V2WindowDto;
import dev.freshslot.tests.support.FreshSlotV2Api;
import dev.freshslot.tests.support.SeedStores;
import dev.freshslot.tests.support.V2Bookings;
import dev.freshslot.tests.support.V2Isolation;
import dev.freshslot.tests.support.V2TestData;
import dev.freshslot.tests.support.WindowIds;
import io.restassured.response.Response;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvFileSource;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Executor for decision-tables/pick-time.csv: PRD 17's pick-time deadlines on
 * ON_DEMAND — the personal dispatch deadline {@code end − max(30, itemCount)}
 * minutes, inclusive (R-17b), the 90-item basket ceiling with its new 422
 * {@code ORDER_TOO_LARGE} at the envelope stage and cutoff-first precedence
 * (R-17c), the default-1 / floor-30 reduction to PRD 10's end − 30, itemCount
 * validation and alien-field hygiene (R-17a), the echo on booking views, and
 * basket-agnostic listings (R-17e).
 *
 * <p>Every clock is store-local wall time on the row's own unique date, so the
 * boundary arithmetic (19:15 books a 45-item basket, 19:16 does not) is walked
 * exactly, never slept for. The lifecycle tests below pin the interactions the
 * table cannot: a hold outliving its personal deadline (R-17d/AC-17.7), the
 * stored basket travelling through reschedule (R-17f/AC-17.8), and the
 * non-integer itemCount shapes a CSV cell cannot carry cleanly (R-17a/AC-17.5).
 */
@Tag("extended")
class PickTimeIT {

    private static final String TYPE = "ON_DEMAND";

    @ParameterizedTest(name = "[{0}] {1}")
    @CsvFileSource(resources = "/decision-tables/pick-time.csv", numLinesToSkip = 1)
    void pickTime(
            // inputs
            String caseId,
            String description,
            String operation,
            SeedStores store,
            String serviceType,
            String dateSpec,
            int clockDaysBefore,
            String clockLocalTime,
            String startHHmm,
            Integer itemCount,
            // expected outcomes
            int expectedStatus,
            String expectedErrorCode,
            Integer expectedItemCount,
            String expectedCutoffLocal) {

        // Cross-run guard: a unique date whose target window this long-lived
        // app has never dented (fixture-free table - every row draws fresh).
        LocalDate date = V2Isolation.virginDayDate(store, serviceType, dateSpec, startHHmm);
        Instant clock = V2TestData.clockDaysBefore(date, clockDaysBefore, clockLocalTime, store.zone());

        Response response;
        if ("LIST".equals(operation)) {
            // R-17e: a large basket booked into the window (at 06:00, well before
            // its personal deadline) must not move any availability field.
            Map<String, Object> setup = V2Bookings.body(store, date, serviceType, startHHmm, "STANDARD");
            setup.put("itemCount", itemCount);
            FreshSlotV2Api.mustReserve(V2TestData.clockAt(date, "06:00", store.zone()), setup);
            response = FreshSlotV2Api.storeAvailability(clock, store.storeId(), date, serviceType);
        } else {
            Map<String, Object> body = V2Bookings.body(store, date, serviceType, startHHmm, "STANDARD");
            if (itemCount != null) {
                body.put("itemCount", itemCount);
            }
            response = FreshSlotV2Api.reserve(clock, body);
        }

        assertThat(response.statusCode()).as("HTTP status").isEqualTo(expectedStatus);
        if (expectedErrorCode != null) {
            assertThat(response.as(ErrorDto.class).error().code()).isEqualTo(expectedErrorCode);
            return;
        }

        if ("LIST".equals(operation)) {
            V2AvailabilityDto listing = response.as(V2AvailabilityDto.class);
            assertThat(listing.windows()).as("only the last window survives 18:45").hasSize(1);
            V2WindowDto window = listing.windows().getFirst();
            assertThat(window.startTime()).isEqualTo("18:00");
            assertThat(window.cutoffAt())
                    .as("quoted cutoffAt stays the end - 30 default (R-17e)")
                    .isEqualTo(ZonedDateTime.of(date, LocalTime.parse(expectedCutoffLocal), store.zone())
                            .toOffsetDateTime().toString());
            assertThat(window.remaining()).as("the large basket dents capacity like any booking").isEqualTo(3);
            assertThat(response.asString())
                    .as("no availability field varies with itemCount (AC-17.6)")
                    .doesNotContain("\"itemCount\"");
            return;
        }

        V2ReservationDto reservation = response.as(V2ReservationDto.class);
        assertThat(reservation.status()).isEqualTo("CONFIRMED");
        if (expectedItemCount != null) {
            assertThat(response.jsonPath().getInt("itemCount"))
                    .as("itemCount echoed on the booking response (R-17a)").isEqualTo(expectedItemCount);
            assertThat(FreshSlotV2Api.getReservation(reservation.reservationId())
                    .then().statusCode(200).extract().jsonPath().getInt("itemCount"))
                    .as("itemCount echoed on the reservation view (R-17a)").isEqualTo(expectedItemCount);
        }
    }

    /**
     * AC-17.7: itemCount is validated at hold CREATE and frozen there (R-17d) —
     * a 60-item hold taken at exactly its personal deadline (19:00, inclusive)
     * confirms minutes later under R-12b's no-re-gating, while a fresh 60-item
     * booking at the confirm instant is already CUTOFF_PASSED.
     */
    @Test
    void holdOutlivesThePersonalDeadline() {
        SeedStores store = SeedStores.STORE_0785;
        LocalDate date = V2Isolation.virginWindowDate(store, TYPE, "1800");
        Instant deadline = V2TestData.clockAt(date, "19:00", store.zone()); // end - 60, inclusive
        Instant later = deadline.plusSeconds(240);                          // 19:04, within the 600 s TTL

        Map<String, Object> body = V2Bookings.body(store, date, TYPE, "1800", "STANDARD");
        body.put("itemCount", 60);
        Response created = FreshSlotV2Api.createHold(deadline, body);
        assertThat(created.statusCode()).as("hold AT the personal deadline (inclusive, R-17b)").isEqualTo(201);
        assertThat(created.jsonPath().getInt("itemCount")).as("itemCount echoed on the hold view").isEqualTo(60);
        String holdId = created.jsonPath().getString("holdId");

        Map<String, Object> fresh = V2Bookings.body(store, date, TYPE, "1800", "STANDARD");
        fresh.put("itemCount", 60);
        Response rejected = FreshSlotV2Api.reserve(later, fresh);
        assertThat(rejected.statusCode()).as("fresh 60-item booking past its deadline").isEqualTo(422);
        assertThat(rejected.as(ErrorDto.class).error().code()).isEqualTo("CUTOFF_PASSED");

        Response confirmed = FreshSlotV2Api.confirmHold(later, holdId);
        assertThat(confirmed.statusCode()).as("the hold is the promise (R-12b/R-17d)").isEqualTo(201);
        assertThat(confirmed.as(V2ReservationDto.class).status()).isEqualTo("CONFIRMED");
        assertThat(confirmed.jsonPath().getInt("itemCount"))
                .as("the frozen basket rides onto the reservation").isEqualTo(60);
    }

    /**
     * AC-17.8: the stored itemCount travels with the reservation (R-17f) — a
     * 45-item move onto 18:00–20:00 succeeds at 17:20 (≤ 19:15) with the basket
     * intact, and the same move attempted at 19:16 fails CUTOFF_PASSED with the
     * original reservation and its frozen fee preserved (R-4b).
     */
    @Test
    void rescheduleCarriesTheBasket() {
        SeedStores store = SeedStores.STORE_0940;
        LocalDate date = V2Isolation.virginWindowDate(store, TYPE, "1200", "1400", "1800");
        Instant morning = V2TestData.clockAt(date, "06:00", store.zone());
        String target = WindowIds.windowId(store, date, TYPE, "1800");

        // 45 items fit the target at 17:20: its personal deadline is 19:15.
        Map<String, Object> bodyA = V2Bookings.body(store, date, TYPE, "1400", "STANDARD");
        bodyA.put("itemCount", 45);
        String movable = FreshSlotV2Api.mustReserve(morning, bodyA);
        Response moved = FreshSlotV2Api.reschedule(
                V2TestData.clockAt(date, "17:20", store.zone()), movable, target);
        assertThat(moved.statusCode()).as("45 items still fit the 18-20 window at 17:20").isEqualTo(200);
        assertThat(moved.as(V2ReservationDto.class).windowId()).isEqualTo(target);
        assertThat(moved.jsonPath().getInt("itemCount"))
                .as("itemCount travels with the move (R-17f)").isEqualTo(45);

        // At 19:16 the same basket is past the target's personal deadline.
        Map<String, Object> bodyB = V2Bookings.body(store, date, TYPE, "1200", "STANDARD");
        bodyB.put("itemCount", 45);
        Response booked = FreshSlotV2Api.reserve(morning, bodyB);
        assertThat(booked.statusCode()).isEqualTo(201);
        V2ReservationDto original = booked.as(V2ReservationDto.class);
        Response failed = FreshSlotV2Api.reschedule(
                V2TestData.clockAt(date, "19:16", store.zone()), original.reservationId(), target);
        assertThat(failed.statusCode()).as("stored basket re-validated on the target (R-17f)").isEqualTo(422);
        assertThat(failed.as(ErrorDto.class).error().code()).isEqualTo("CUTOFF_PASSED");

        Response preserved = FreshSlotV2Api.getReservation(original.reservationId());
        assertThat(preserved.statusCode()).isEqualTo(200);
        V2ReservationDto reread = preserved.as(V2ReservationDto.class);
        assertThat(reread.status()).as("failed move preserves the original (R-4b)").isEqualTo("CONFIRMED");
        assertThat(reread.windowId()).isEqualTo(original.windowId());
        assertThat(reread.fees().totalFee()).as("frozen fee untouched (R-10g)").isEqualTo(original.fees().totalFee());
        assertThat(preserved.jsonPath().getInt("itemCount")).as("basket intact after the failed move").isEqualTo(45);
    }

    /**
     * AC-17.5's non-integer shapes — a fractional and a string itemCount — are
     * malformed at the R-7a validation stage. These two JSON types cannot ride
     * a CSV integer cell cleanly, so they are pinned here instead.
     */
    @Test
    void fractionalAndStringItemCountsAreRejected() {
        SeedStores store = SeedStores.STORE_0101;
        LocalDate date = V2TestData.uniqueDate();
        Instant clock = V2TestData.clockAt(date, "06:00", store.zone());

        for (Object malformed : new Object[] {2.5, "12"}) {
            Map<String, Object> body = V2Bookings.body(store, date, TYPE, "1800", "STANDARD");
            body.put("itemCount", malformed);
            Response response = FreshSlotV2Api.reserve(clock, body);
            assertThat(response.statusCode())
                    .as("itemCount %s is malformed (R-17a)", malformed).isEqualTo(400);
            assertThat(response.as(ErrorDto.class).error().code()).isEqualTo("VALIDATION_ERROR");
        }
    }
}
