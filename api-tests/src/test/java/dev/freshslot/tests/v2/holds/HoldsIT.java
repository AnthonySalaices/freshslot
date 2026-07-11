package dev.freshslot.tests.v2.holds;

import dev.freshslot.tests.dto.CapacityDto;
import dev.freshslot.tests.dto.ErrorDto;
import dev.freshslot.tests.dto.v2.V2CapacityDto;
import dev.freshslot.tests.dto.v2.V2HoldDto;
import dev.freshslot.tests.dto.v2.V2PoolsDto;
import dev.freshslot.tests.dto.v2.V2ReservationDto;
import dev.freshslot.tests.support.FreshSlotApi;
import dev.freshslot.tests.support.FreshSlotV2Api;
import dev.freshslot.tests.support.SeedStores;
import dev.freshslot.tests.support.SlotIds;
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
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Executor for decision-tables/holds.csv: PRD 12's cart holds — the exact 600 s
 * TTL with its inclusive confirm boundary, expiry releasing slot capacity and
 * pool unit-hours exactly once, holds as visible capacity (they dent
 * {@code remaining} like bookings and break out as {@code activeHolds}),
 * confirm-outlives-cutoff, the full R-7a chain on creation, idempotent deletes,
 * and the v1-pair hold that consumes the shared v1 slot ledger (R-7i).
 *
 * <p>TTL rows never sleep: each pins TWO clocks — the create clock and a read
 * clock at {@code create + readOffsetSeconds} — so expiry is walked, not waited
 * for (TECH-SPEC §7/§8).
 */
@Tag("extended")
class HoldsIT {

    private static final String UNKNOWN_HOLD = "hold-00000000-0000-0000-0000-000000000000";

    @ParameterizedTest(name = "[{0}] {1}")
    @CsvFileSource(resources = "/decision-tables/holds.csv", numLinesToSkip = 1)
    void holds(
            // inputs
            String caseId,
            String description,
            String operation,
            SeedStores store,
            String serviceType,
            String dateSpec,
            String startHHmm,
            String setupStarts,
            int createDaysBefore,
            String createLocalTime,
            Integer readOffsetSeconds,
            // expected outcomes
            int expectedStatus,
            String expectedErrorCode) {

        // Untouched-date rows verify their window is virgin on the long-lived app
        // (cross-run collision guard); fixture-date rows are rejections and share.
        LocalDate date = dateSpec == null || dateSpec.isBlank()
                ? V2Isolation.virginWindowDate(store, serviceType, startHHmm)
                : V2TestData.dateFor(dateSpec);
        Instant createClock =
                V2TestData.clockDaysBefore(date, createDaysBefore, createLocalTime, store.zone());
        Instant readClock = readOffsetSeconds == null
                ? createClock
                : createClock.plusSeconds(readOffsetSeconds);
        String windowId = WindowIds.windowId(store, date, serviceType, startHHmm);

        if (setupStarts != null) {
            for (String start : setupStarts.split(";")) {
                FreshSlotV2Api.mustReserve(createClock,
                        V2Bookings.body(store, date, serviceType, start, "STANDARD"));
            }
        }

        Response response = switch (operation) {
            case "CREATE" -> {
                Response created = FreshSlotV2Api.createHold(createClock, holdBody(store, date, serviceType, startHHmm));
                if (created.statusCode() == 201) {
                    V2HoldDto hold = created.as(V2HoldDto.class);
                    assertThat(hold.holdId()).as("hold id shape").matches("hold-[0-9a-f-]{36}");
                    assertThat(hold.kind()).as("cart hold kind").isEqualTo("CART");
                    assertThat(hold.status()).isEqualTo("ACTIVE");
                    assertThat(hold.windowId()).isEqualTo(windowId);
                    assertThat(Instant.parse(hold.expiresAt()))
                            .as("expiresAt = createdAt + 600 s on the request clock (R-12a)")
                            .isEqualTo(createClock.plusSeconds(600));
                    assertThat(hold.fees()).as("fee frozen at hold creation (R-14d)").isNotNull();
                    assertThat(hold.fees().currency()).isEqualTo("USD");
                    // R-12d: the unexpired hold is visible capacity everywhere.
                    V2CapacityDto capacity = capacityAt(createClock, windowId);
                    assertThat(capacity.booked()).as("hold counts within booked").isEqualTo(1);
                    assertThat(capacity.activeHolds()).as("broken out as activeHolds").isEqualTo(1);
                    assertThat(capacity.remaining()).as("hold dents remaining").isEqualTo(1);
                }
                yield created;
            }

            case "CONFIRM_AT" -> {
                String holdId = mustHold(createClock, store, date, serviceType, startHHmm);
                Response confirmed = FreshSlotV2Api.confirmHold(readClock, holdId);
                if (confirmed.statusCode() == 201) {
                    V2ReservationDto reservation = confirmed.as(V2ReservationDto.class);
                    assertThat(reservation.status()).isEqualTo("CONFIRMED");
                    assertThat(reservation.holdId()).as("provenance (§2.7)").isEqualTo(holdId);
                    assertThat(reservation.windowId()).isEqualTo(windowId);
                    // Capacity transferred hold -> reservation with no further decrement (AC-12.2).
                    V2CapacityDto capacity = capacityAt(readClock, windowId);
                    assertThat(capacity.booked()).as("no double-count on confirm").isEqualTo(1);
                    assertThat(capacity.activeHolds()).isZero();
                } else {
                    assertReleasedExactlyOnce(readClock, store, date, windowId, startHHmm, 2);
                }
                yield confirmed;
            }

            case "GET_AT" -> {
                String holdId = mustHold(createClock, store, date, serviceType, startHHmm);
                Response read = FreshSlotV2Api.getHold(readClock, holdId);
                assertThat(read.as(V2HoldDto.class).status())
                        .as("status computed against the request clock (§2.7)").isEqualTo("EXPIRED");
                assertReleasedExactlyOnce(readClock, store, date, windowId, startHHmm, 2);
                yield read;
            }

            case "FULL_RACE" -> {
                // AC-12.2: booking + hold reach the drone window's C = 2; the competing
                // booking for the last unit gets the ordinary capacity 409.
                FreshSlotV2Api.mustReserve(createClock,
                        V2Bookings.body(store, date, serviceType, startHHmm, "STANDARD"));
                mustHold(createClock, store, date, serviceType, startHHmm);
                assertThat(capacityAt(createClock, windowId).remaining())
                        .as("hold + booking exhaust the window").isZero();
                yield FreshSlotV2Api.reserve(createClock,
                        V2Bookings.body(store, date, serviceType, startHHmm, "STANDARD"));
            }

            case "DOUBLE_DELETE" -> {
                String holdId = mustHold(createClock, store, date, serviceType, startHHmm);
                FreshSlotV2Api.deleteHold(createClock, holdId).then().statusCode(204);
                assertReleasedExactlyOnce(createClock, store, date, windowId, startHHmm, 2);
                Response repeat = FreshSlotV2Api.deleteHold(createClock, holdId);
                assertReleasedExactlyOnce(createClock, store, date, windowId, startHHmm, 2);
                yield repeat;
            }

            case "DELETE_AT" -> {
                // R-12c: DELETE is valid on EXPIRED holds alike, releasing exactly once.
                String holdId = mustHold(createClock, store, date, serviceType, startHHmm);
                Response deleted = FreshSlotV2Api.deleteHold(readClock, holdId);
                assertReleasedExactlyOnce(readClock, store, date, windowId, startHHmm, 2);
                yield deleted;
            }

            case "CONFIRM_DELETED" -> {
                String holdId = mustHold(createClock, store, date, serviceType, startHHmm);
                FreshSlotV2Api.deleteHold(createClock, holdId).then().statusCode(204);
                yield FreshSlotV2Api.confirmHold(createClock, holdId);
            }

            case "CONFIRM_TWICE" -> {
                String holdId = mustHold(createClock, store, date, serviceType, startHHmm);
                FreshSlotV2Api.confirmHold(createClock, holdId).then().statusCode(201);
                yield FreshSlotV2Api.confirmHold(createClock, holdId);
            }

            case "CONFIRM_UNKNOWN" -> FreshSlotV2Api.confirmHold(createClock, UNKNOWN_HOLD);
            case "DELETE_UNKNOWN" -> FreshSlotV2Api.deleteHold(createClock, UNKNOWN_HOLD);
            case "GET_UNKNOWN" -> FreshSlotV2Api.getHold(createClock, UNKNOWN_HOLD);

            case "OUTLIVES_CUTOFF" -> {
                // AC-12.4: created 09:27, drone cutoff for a 10:00 start is 09:30 —
                // confirm at 09:35 succeeds while a fresh booking is CUTOFF_PASSED.
                String holdId = mustHold(createClock, store, date, serviceType, startHHmm);
                Response fresh = FreshSlotV2Api.reserve(readClock,
                        V2Bookings.body(store, date, serviceType, startHHmm, "STANDARD"));
                assertThat(fresh.statusCode()).as("fresh booking past cutoff").isEqualTo(422);
                assertThat(fresh.as(ErrorDto.class).error().code()).isEqualTo("CUTOFF_PASSED");
                yield FreshSlotV2Api.confirmHold(readClock, holdId);
            }

            case "V1_PAIR" -> {
                // R-12a/R-7i: a DELIVERY hold consumes the same v1 slot ledger, additively.
                String slotId = SlotIds.slotId(date, store.zip(), serviceType, 14);
                int before = v1Remaining(slotId);
                String holdId = mustHold(createClock, store, date, serviceType, startHHmm);
                assertThat(v1Remaining(slotId)).as("v1 ledger dented by the v2 hold").isEqualTo(before - 1);
                V2CapacityDto held = capacityAt(createClock, windowId);
                assertThat(held.activeHolds()).isEqualTo(1);
                Response confirmed = FreshSlotV2Api.confirmHold(createClock, holdId);
                assertThat(v1Remaining(slotId)).as("confirm never double-counts").isEqualTo(before - 1);
                yield confirmed;
            }

            case "POOL_RELEASE" -> {
                // R-12c on pool unit-hours: 10-12 window commits COURIER hours 10, 11 + return 12.
                String holdId = mustHold(createClock, store, date, serviceType, startHHmm);
                assertCourierHours(createClock, store, date, 1);
                Response read = FreshSlotV2Api.getHold(readClock, holdId);
                assertThat(read.as(V2HoldDto.class).status()).isEqualTo("EXPIRED");
                assertCourierHours(readClock, store, date, 0);
                V2CapacityDto after = capacityAt(readClock, windowId);
                assertThat(after.booked()).isZero();
                assertThat(after.remaining()).isEqualTo(4);
                // Exactly once: nothing moves on a re-read.
                assertCourierHours(readClock, store, date, 0);
                yield read;
            }

            default -> throw new IllegalArgumentException("Unknown operation " + operation);
        };

        assertThat(response.statusCode()).as("HTTP status").isEqualTo(expectedStatus);
        if (expectedErrorCode != null) {
            assertThat(response.as(ErrorDto.class).error().code()).isEqualTo(expectedErrorCode);
        }
    }

    private static Map<String, Object> holdBody(
            SeedStores store, LocalDate date, String serviceType, String startHHmm) {
        return V2Bookings.body(store, date, serviceType, startHHmm, "STANDARD");
    }

    private static String mustHold(
            Instant clock, SeedStores store, LocalDate date, String serviceType, String startHHmm) {
        return FreshSlotV2Api.mustCreateHold(clock, holdBody(store, date, serviceType, startHHmm));
    }

    private static V2CapacityDto capacityAt(Instant clock, String windowId) {
        return FreshSlotV2Api.capacity(clock, windowId)
                .then().statusCode(200).extract().as(V2CapacityDto.class);
    }

    /**
     * R-12c's bar: at any instant past the release, reads show the hold never
     * was — and a second look confirms nothing was freed twice.
     */
    private static void assertReleasedExactlyOnce(
            Instant clock, SeedStores store, LocalDate date, String windowId, String startHHmm, int fullRemaining) {
        for (int read = 0; read < 2; read++) {
            V2CapacityDto capacity = capacityAt(clock, windowId);
            assertThat(capacity.booked()).as("booked after release (read %d)", read).isZero();
            assertThat(capacity.activeHolds()).isZero();
            assertThat(capacity.remaining()).isEqualTo(fullRemaining);
        }
        String hour = startHHmm.substring(0, 2);
        V2PoolsDto pools = FreshSlotV2Api.pools(clock, store.storeId(), date)
                .then().statusCode(200).extract().as(V2PoolsDto.class);
        for (V2PoolsDto.Pool pool : pools.pools()) {
            assertThat(pool.committedByHour().getOrDefault(hour, 0))
                    .as("pool %s hour %s after release", pool.poolType(), hour).isZero();
        }
    }

    private static void assertCourierHours(Instant clock, SeedStores store, LocalDate date, int expected) {
        V2PoolsDto pools = FreshSlotV2Api.pools(clock, store.storeId(), date)
                .then().statusCode(200).extract().as(V2PoolsDto.class);
        V2PoolsDto.Pool courier = V2PoolsDto.Pool.named(pools.pools(), "COURIER");
        for (String hour : new String[] {"10", "11", "12"}) {
            assertThat(courier.committedByHour().get(hour))
                    .as("COURIER hour %s", hour).isEqualTo(expected);
        }
    }

    private static int v1Remaining(String slotId) {
        return FreshSlotApi.capacity(slotId)
                .then().statusCode(200).extract().as(CapacityDto.class).remaining();
    }
}
