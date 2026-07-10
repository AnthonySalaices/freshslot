package dev.freshslot.tests.rescheduling;

import dev.freshslot.tests.dto.CapacityDto;
import dev.freshslot.tests.dto.ReservationDto;
import dev.freshslot.tests.support.FreshSlotApi;
import dev.freshslot.tests.support.Ids;
import dev.freshslot.tests.support.SlotIds;
import dev.freshslot.tests.support.TestClocks;
import io.restassured.response.Response;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Tag;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Property-based invariant: <b>a reschedule never orphans the original
 * reservation</b>. Whatever way the target slot is invalid — full, past cutoff,
 * blacked out, beyond horizon, or plain garbage — the attempt must fail cleanly
 * with a 4xx, and afterwards the reservation must still exist, still be
 * CONFIRMED on its original slot, and still hold exactly its original capacity.
 * There is no input under which a customer loses their slot by trying to move it.
 */
@Tag("regression")
class RescheduleInvariantIT {

    enum FailureMode {
        TARGET_FULL,
        TARGET_PAST_CUTOFF,
        TARGET_BLACKOUT,
        TARGET_BEYOND_HORIZON,
        TARGET_MALFORMED
    }

    @Property(tries = 20)
    void failedRescheduleNeverOrphansTheOriginal(
            @ForAll FailureMode mode,
            @ForAll boolean delivery) {

        String zip = Ids.uniqueZip();
        String serviceType = delivery ? "DELIVERY" : "PICKUP";
        String originalSlot = SlotIds.slotId(TestClocks.NEAR_DATE, zip, serviceType, 10);
        String reservationId = FreshSlotApi.mustReserve(
                TestClocks.BASE, originalSlot, Ids.uniqueCustomerId(), "STANDARD");

        String targetSlot = switch (mode) {
            case TARGET_FULL -> {
                String flash = SlotIds.slotId(TestClocks.NEAR_DATE, zip, serviceType, 8);
                FreshSlotApi.mustReserve(TestClocks.BASE, flash, Ids.uniqueCustomerId(), "STANDARD");
                yield flash;
            }
            case TARGET_PAST_CUTOFF ->
                    // 09:00 slot "today": at BASE (09:00 Chicago) its cutoff has passed.
                    SlotIds.slotId(TestClocks.BASE_DATE_CHICAGO, zip, serviceType, 9);
            case TARGET_BLACKOUT ->
                    SlotIds.slotId(TestClocks.BLACKOUT_DATE, zip, serviceType, 12);
            case TARGET_BEYOND_HORIZON ->
                    // 5 days out: outside STANDARD's 3-day horizon.
                    SlotIds.slotId(LocalDate.of(2026, 3, 7), zip, serviceType, 12);
            case TARGET_MALFORMED -> "slot-9999-99-99-XXXXX-TELEPORT-99";
        };

        Response response = FreshSlotApi.reschedule(TestClocks.BASE, reservationId, targetSlot);
        assertThat(response.statusCode())
                .as("failure mode %s must reject cleanly", mode)
                .isIn(404, 409, 422);

        ReservationDto original = FreshSlotApi.getReservation(reservationId)
                .then().statusCode(200).extract().as(ReservationDto.class);
        assertThat(original.status()).as("reservation must survive (%s)", mode).isEqualTo("CONFIRMED");
        assertThat(original.slotId()).as("reservation must keep its slot (%s)", mode).isEqualTo(originalSlot);
        assertThat(original.rescheduledFrom()).isNull();

        CapacityDto capacity = FreshSlotApi.capacity(originalSlot)
                .then().statusCode(200).extract().as(CapacityDto.class);
        assertThat(capacity.capacity() - capacity.remaining())
                .as("original slot must still hold the booking (%s)", mode)
                .isEqualTo(1);
    }
}
