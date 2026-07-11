package dev.freshslot.tests.v2.idempotency;

import dev.freshslot.tests.dto.ErrorDto;
import dev.freshslot.tests.dto.v2.V2CapacityDto;
import dev.freshslot.tests.support.FreshSlotV2Api;
import dev.freshslot.tests.support.SeedStores;
import dev.freshslot.tests.support.V2Bookings;
import dev.freshslot.tests.support.V2Isolation;
import dev.freshslot.tests.support.WindowIds;
import io.restassured.response.Response;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvFileSource;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Executor for decision-tables/idempotency.csv: PRD 12 R-12e — the
 * {@code [A-Za-z0-9_-]{1,64}} key format, (route, key) scope, first-outcome
 * verbatim replay with zero new side effects (asserted byte-for-byte on the
 * response body and once-only on capacity), IDEMPOTENCY_CONFLICT on a
 * different body, stored-4xx-wins replay after the world changes, and the
 * 86,400 s retention boundary — walked with two pinned clocks, never slept.
 */
@Tag("extended")
class IdempotencyIT {

    @ParameterizedTest(name = "[{0}] {1}")
    @CsvFileSource(resources = "/decision-tables/idempotency.csv", numLinesToSkip = 1)
    void idempotency(
            // inputs
            String caseId,
            String description,
            String operation,
            SeedStores store,
            String serviceType,
            String startHHmm,
            String keySpec,
            Integer replayOffsetSeconds,
            // expected outcomes
            int expectedStatus,
            String expectedErrorCode) {

        // Cross-run collision guard: exact once-only capacity asserts need a
        // verifiably untouched window (ROUTE_SCOPE touches 15:00 as well).
        LocalDate date = "ROUTE_SCOPE".equals(operation)
                ? V2Isolation.virginWindowDate(store, serviceType, startHHmm, "1500")
                : V2Isolation.virginWindowDate(store, serviceType, startHHmm);
        Instant clock = V2Bookings.defaultClock(store, date, serviceType);
        Instant replayClock = replayOffsetSeconds == null
                ? clock
                : clock.plusSeconds(replayOffsetSeconds);
        String key = keyFor(keySpec);
        String windowId = WindowIds.windowId(store, date, serviceType, startHHmm);
        Map<String, Object> body = V2Bookings.body(store, date, serviceType, startHHmm, "STANDARD");

        Response response = switch (operation) {
            case "RESERVE_REPLAY" -> {
                Response first = FreshSlotV2Api.reserveKeyed(clock, key, body);
                assertThat(first.statusCode()).as("first keyed booking").isEqualTo(201);
                Response replay = FreshSlotV2Api.reserveKeyed(replayClock, key, body);
                assertThat(replay.asString())
                        .as("verbatim replay: same body, same generated ids (AC-12.6)")
                        .isEqualTo(first.asString());
                assertThat(bookedAt(clock, windowId)).as("capacity consumed once").isEqualTo(1);
                yield replay;
            }

            case "RESERVE_CONFLICT" -> {
                FreshSlotV2Api.reserveKeyed(clock, key, body).then().statusCode(201);
                Map<String, Object> different =
                        V2Bookings.body(store, date, serviceType, startHHmm, "STANDARD");
                Response conflict = FreshSlotV2Api.reserveKeyed(clock, key, different);
                assertThat(bookedAt(clock, windowId))
                        .as("conflict has zero side effects (AC-12.7)").isEqualTo(1);
                yield conflict;
            }

            case "MALFORMED" -> {
                Response rejected = FreshSlotV2Api.reserveKeyed(clock, key, body);
                assertThat(bookedAt(clock, windowId)).as("nothing booked").isZero();
                yield rejected;
            }

            case "STORED_4XX" -> {
                // Fill the drone window (C = 2), store a keyed SLOT_FULL, free a unit,
                // and prove the stored rejection outlives the freed capacity (AC-12.8).
                String setup1 = FreshSlotV2Api.mustReserve(clock,
                        V2Bookings.body(store, date, serviceType, startHHmm, "STANDARD"));
                FreshSlotV2Api.mustReserve(clock,
                        V2Bookings.body(store, date, serviceType, startHHmm, "STANDARD"));
                Response stored = FreshSlotV2Api.reserveKeyed(clock, key, body);
                assertThat(stored.statusCode()).isEqualTo(409);
                assertThat(stored.as(ErrorDto.class).error().code()).isEqualTo("SLOT_FULL");
                FreshSlotV2Api.cancel(setup1).then().statusCode(204);
                Response replay = FreshSlotV2Api.reserveKeyed(clock, key, body);
                assertThat(replay.asString())
                        .as("stored outcome wins after the window frees").isEqualTo(stored.asString());
                Response freshKey = FreshSlotV2Api.reserveKeyed(clock, keyFor("UNIQUE"), body);
                assertThat(freshKey.statusCode()).as("a fresh key retries for real").isEqualTo(201);
                yield replay;
            }

            case "HOLD_REPLAY" -> {
                Response first = FreshSlotV2Api.createHoldKeyed(clock, key, body);
                assertThat(first.statusCode()).as("first keyed hold").isEqualTo(201);
                Response replay = FreshSlotV2Api.createHoldKeyed(clock, key, body);
                assertThat(replay.asString()).as("same holdId, verbatim").isEqualTo(first.asString());
                V2CapacityDto capacity = capacityAt(clock, windowId);
                assertThat(capacity.booked()).as("one hold, one unit").isEqualTo(1);
                assertThat(capacity.activeHolds()).isEqualTo(1);
                yield replay;
            }

            case "CONFIRM_REPLAY" -> {
                String holdId = FreshSlotV2Api.mustCreateHold(clock, body);
                Response first = FreshSlotV2Api.confirmHoldKeyed(clock, key, holdId);
                assertThat(first.statusCode()).as("keyed confirm").isEqualTo(201);
                Response replay = FreshSlotV2Api.confirmHoldKeyed(clock, key, holdId);
                assertThat(replay.asString())
                        .as("replayed confirm returns the same reservation (AC-12.9)")
                        .isEqualTo(first.asString());
                V2CapacityDto capacity = capacityAt(clock, windowId);
                assertThat(capacity.booked()).as("no double transfer").isEqualTo(1);
                assertThat(capacity.activeHolds()).isZero();
                yield replay;
            }

            case "ROUTE_SCOPE" -> {
                // Same key string, two routes: unrelated entries (PRD 12 edge case).
                Response hold = FreshSlotV2Api.createHoldKeyed(clock, key, body);
                assertThat(hold.statusCode()).isEqualTo(201);
                Map<String, Object> otherWindow =
                        V2Bookings.body(store, date, serviceType, "1500", "STANDARD");
                Response booking = FreshSlotV2Api.reserveKeyed(clock, key, otherWindow);
                assertThat(booking.jsonPath().getString("reservationId"))
                        .as("the reservation route executed for real").startsWith("res2-");
                yield booking;
            }

            case "RETENTION_LAPSED" -> {
                Response first = FreshSlotV2Api.reserveKeyed(clock, key, body);
                assertThat(first.statusCode()).isEqualTo(201);
                Response reExecuted = FreshSlotV2Api.reserveKeyed(replayClock, key, body);
                assertThat(reExecuted.jsonPath().getString("reservationId"))
                        .as("after 86,400 s the key is forgotten - a NEW reservation is made")
                        .isNotEqualTo(first.jsonPath().getString("reservationId"));
                assertThat(bookedAt(replayClock, windowId))
                        .as("both executions consumed capacity").isEqualTo(2);
                yield reExecuted;
            }

            default -> throw new IllegalArgumentException("Unknown operation " + operation);
        };

        assertThat(response.statusCode()).as("HTTP status").isEqualTo(expectedStatus);
        if (expectedErrorCode != null) {
            assertThat(response.as(ErrorDto.class).error().code()).isEqualTo(expectedErrorCode);
        }
    }

    private static String keyFor(String keySpec) {
        return switch (keySpec) {
            case "UNIQUE" -> "k-" + UUID.randomUUID();
            // Boundary keys must still be unique: idempotency records outlive the
            // run (86,400 s retention), so a constant key would replay a PREVIOUS
            // run's outcome. The full legal alphabet, padded to exactly 64.
            case "LEN_64" -> ("Az09_-" + UUID.randomUUID() + UUID.randomUUID())
                    .replace("-", "_").substring(0, 64);
            case "LEN_65" -> "k".repeat(65);
            default -> keySpec; // literal malformed keys straight from the table
        };
    }

    private static V2CapacityDto capacityAt(Instant clock, String windowId) {
        return FreshSlotV2Api.capacity(clock, windowId)
                .then().statusCode(200).extract().as(V2CapacityDto.class);
    }

    private static int bookedAt(Instant clock, String windowId) {
        return capacityAt(clock, windowId).booked();
    }
}
