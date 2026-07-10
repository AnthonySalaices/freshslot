package dev.freshslot.tests.rescheduling;

import dev.freshslot.tests.dto.CapacityDto;
import dev.freshslot.tests.dto.ErrorDto;
import dev.freshslot.tests.dto.ReservationDto;
import dev.freshslot.tests.support.FreshSlotApi;
import dev.freshslot.tests.support.Ids;
import dev.freshslot.tests.support.SlotIds;
import dev.freshslot.tests.support.TestClocks;
import io.restassured.response.Response;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvFileSource;

import java.time.Instant;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Executor for decision-tables/reschedule-rules.csv. Every row first creates a
 * healthy reservation (10:00 DELIVERY, two days out, freshly generated ZIP), then
 * attempts the row's reschedule. The invariant under test on every failure row is
 * <b>reschedule-preserves-original-on-failure</b>: the reservation still points at
 * its original slot, stays CONFIRMED, and no capacity moved on either slot.
 */
@Tag("regression")
class RescheduleRulesIT {

    private static final int ORIGINAL_HOUR = 10;

    @ParameterizedTest(name = "[{0}] {1}")
    @CsvFileSource(resources = "/decision-tables/reschedule-rules.csv", numLinesToSkip = 1)
    void rescheduleRules(
            // inputs
            String caseId,
            String description,
            String tier,
            boolean fillTargetFirst,
            Instant rescheduleClockUtc,
            String targetDate,
            int targetHour,
            String targetServiceType,
            // expected outcomes
            int expectedStatus,
            String expectedErrorCode) {

        String zip = Ids.uniqueZip();
        String originalSlot = SlotIds.slotId(TestClocks.NEAR_DATE, zip, "DELIVERY", ORIGINAL_HOUR);
        String reservationId = FreshSlotApi.mustReserve(
                TestClocks.BASE, originalSlot, Ids.uniqueCustomerId(), tier);

        String targetSlot = switch (targetDate) {
            case "INVALID" -> "not-a-slot-id";
            case "SAME" -> originalSlot;
            default -> SlotIds.slotId(LocalDate.parse(targetDate), zip, targetServiceType, targetHour);
        };
        if (fillTargetFirst) {
            FreshSlotApi.mustReserve(TestClocks.BASE, targetSlot, Ids.uniqueCustomerId(), "STANDARD");
        }

        Response response = FreshSlotApi.reschedule(rescheduleClockUtc, reservationId, targetSlot);
        assertThat(response.statusCode()).as("HTTP status").isEqualTo(expectedStatus);

        if (expectedErrorCode == null) {
            ReservationDto moved = response.as(ReservationDto.class);
            assertThat(moved.status()).isEqualTo("CONFIRMED");
            assertThat(moved.slotId()).isEqualTo(targetSlot);
            if (!targetSlot.equals(originalSlot)) {
                assertThat(moved.rescheduledFrom()).isEqualTo(originalSlot);
                assertThat(reserved(originalSlot)).as("original slot fully released").isZero();
                assertThat(reserved(targetSlot)).as("target slot now holds the booking").isEqualTo(1);
            } else {
                assertThat(moved.rescheduledFrom()).as("no-op keeps history clean").isNull();
                assertThat(reserved(originalSlot)).isEqualTo(1);
            }
            return;
        }

        // Failure row: assert the error code AND the preserve-original invariant.
        assertThat(response.as(ErrorDto.class).error().code()).isEqualTo(expectedErrorCode);

        ReservationDto original = FreshSlotApi.getReservation(reservationId)
                .then().statusCode(200).extract().as(ReservationDto.class);
        assertThat(original.slotId()).as("original slot untouched").isEqualTo(originalSlot);
        assertThat(original.status()).isEqualTo("CONFIRMED");
        assertThat(original.rescheduledFrom()).isNull();
        assertThat(reserved(originalSlot)).as("original capacity still held").isEqualTo(1);

        // Where the target slot is a real, non-blackout slot, its capacity must be
        // exactly what setup created — the failed attempt must not have leaked into it.
        if ("SLOT_FULL".equals(expectedErrorCode) || "CUTOFF_PASSED".equals(expectedErrorCode)
                || "HORIZON_EXCEEDED".equals(expectedErrorCode)) {
            CapacityDto target = FreshSlotApi.capacity(targetSlot)
                    .then().statusCode(200).extract().as(CapacityDto.class);
            int expectedTargetReserved = fillTargetFirst ? 1 : 0;
            assertThat(target.capacity() - target.remaining())
                    .as("failed reschedule must not consume target capacity")
                    .isEqualTo(expectedTargetReserved);
        }
    }

    private int reserved(String slotId) {
        CapacityDto capacity = FreshSlotApi.capacity(slotId)
                .then().statusCode(200).extract().as(CapacityDto.class);
        return capacity.capacity() - capacity.remaining();
    }
}
