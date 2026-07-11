package dev.freshslot.tests.v2.pools;

import dev.freshslot.tests.dto.ErrorDto;
import dev.freshslot.tests.dto.v2.V2CapacityDto;
import dev.freshslot.tests.dto.v2.V2PoolsDto;
import dev.freshslot.tests.support.FreshSlotV2Api;
import dev.freshslot.tests.support.SeedStores;
import dev.freshslot.tests.support.V2Bookings;
import dev.freshslot.tests.support.V2Isolation;
import dev.freshslot.tests.support.V2TestData;
import dev.freshslot.tests.support.WindowIds;
import io.restassured.response.Response;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvFileSource;

import java.time.Instant;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Executor for decision-tables/pool-capacity.csv: PRD 7's two-truths capacity —
 * {@code remaining = max(0, min(C − booked, P − U))} with per-type turnaround
 * commitments (drone recharge hour, courier return hour), the POOL_EXHAUSTED vs
 * SLOT_FULL distinction and {@code limitingFactor}, AUTO_CARE's C = P (SLOT_FULL
 * unreachable), grid clipping at 20:00, and exactly-once release on cancel.
 *
 * <p>Each row owns a unique future Mon–Sat date, so its (store, date, type)
 * windows and pool hours are untouched by any other row.
 */
@Tag("extended")
class PoolCapacityIT {

    @ParameterizedTest(name = "[{0}] {1}")
    @CsvFileSource(resources = "/decision-tables/pool-capacity.csv", numLinesToSkip = 1)
    void poolCapacity(
            // inputs
            String caseId,
            String description,
            SeedStores store,
            String serviceType,
            String serviceCode,
            String setupStarts,
            String attemptStart,
            Boolean cancelAttempt,
            // expected outcomes
            Integer expectedAttemptStatus,
            String expectedAttemptError,
            String capacityStart,
            Integer expectedCapacity,
            Integer expectedBooked,
            Integer expectedRemaining,
            String expectedLimitingFactor,
            String expectedPoolHours) {

        // Cross-run guard: draw a day this long-lived app has never dented here.
        LocalDate date = V2Isolation.virginDayDate(store, serviceType, "", V2Isolation.grid(8, 19));
        Instant clock = V2Bookings.defaultClock(store, date, serviceType);

        if (setupStarts != null) {
            for (String start : setupStarts.split(";")) {
                FreshSlotV2Api.mustReserve(clock,
                        V2Bookings.body(store, date, serviceType, start, "STANDARD", serviceCode));
            }
        }

        if (attemptStart != null) {
            Response attempt = FreshSlotV2Api.reserve(clock,
                    V2Bookings.body(store, date, serviceType, attemptStart, "STANDARD", serviceCode));
            assertThat(attempt.statusCode()).as("attempt status").isEqualTo(expectedAttemptStatus);
            if (expectedAttemptError != null) {
                assertThat(attempt.as(ErrorDto.class).error().code()).isEqualTo(expectedAttemptError);
            } else if (Boolean.TRUE.equals(cancelAttempt)) {
                String reservationId = attempt.jsonPath().getString("reservationId");
                FreshSlotV2Api.cancel(reservationId).then().statusCode(204);
            }
        }

        if (capacityStart != null) {
            String windowId = WindowIds.windowId(store, date, serviceType, capacityStart);
            V2CapacityDto capacity = FreshSlotV2Api.capacity(clock, windowId)
                    .then().statusCode(200).extract().as(V2CapacityDto.class);
            if (expectedCapacity != null) {
                assertThat(capacity.capacity()).as("effective capacity").isEqualTo(expectedCapacity);
            }
            if (expectedBooked != null) {
                assertThat(capacity.booked()).as("booked").isEqualTo(expectedBooked);
            }
            if (expectedRemaining != null) {
                assertThat(capacity.remaining()).as("remaining").isEqualTo(expectedRemaining);
            }
            if (expectedLimitingFactor != null) {
                assertThat(capacity.limitingFactor()).as("limitingFactor").isEqualTo(expectedLimitingFactor);
            }
        }

        if (expectedPoolHours != null) {
            // Format: POOLTYPE:HH=N;HH=N;HH=absent — committedByHour read-back per R-7j.
            String[] typeAndHours = expectedPoolHours.split(":", 2);
            V2PoolsDto pools = FreshSlotV2Api.pools(clock, store.storeId(), date)
                    .then().statusCode(200).extract().as(V2PoolsDto.class);
            V2PoolsDto.Pool pool = V2PoolsDto.Pool.named(pools.pools(), typeAndHours[0]);
            for (String assertion : typeAndHours[1].split(";")) {
                String[] hourAndValue = assertion.split("=");
                if ("absent".equals(hourAndValue[1])) {
                    assertThat(pool.committedByHour())
                            .as("hour %s must be off the pool-hour domain", hourAndValue[0])
                            .doesNotContainKey(hourAndValue[0]);
                } else {
                    assertThat(pool.committedByHour())
                            .as("committed units in hour %s", hourAndValue[0])
                            .containsEntry(hourAndValue[0], Integer.valueOf(hourAndValue[1]));
                }
            }
        }
    }
}
