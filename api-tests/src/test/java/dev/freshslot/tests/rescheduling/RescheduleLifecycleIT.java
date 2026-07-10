package dev.freshslot.tests.rescheduling;

import dev.freshslot.tests.dto.ErrorDto;
import dev.freshslot.tests.dto.ReservationDto;
import dev.freshslot.tests.support.FreshSlotApi;
import dev.freshslot.tests.support.Ids;
import dev.freshslot.tests.support.SlotIds;
import dev.freshslot.tests.support.TestClocks;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Reschedule behaviors that need reservation state history rather than a single
 * decision-table row: cancelled and unknown reservations, and repeated moves.
 */
@Tag("regression")
class RescheduleLifecycleIT {

    @Test
    @DisplayName("A cancelled reservation cannot be rescheduled")
    void cancelledReservationCannotBeRescheduled() {
        String zip = Ids.uniqueZip();
        String slotId = SlotIds.slotId(TestClocks.NEAR_DATE, zip, "DELIVERY", 10);
        String reservationId = FreshSlotApi.mustReserve(
                TestClocks.BASE, slotId, Ids.uniqueCustomerId(), "STANDARD");
        FreshSlotApi.cancel(reservationId).then().statusCode(204);

        ErrorDto error = FreshSlotApi
                .reschedule(TestClocks.BASE, reservationId,
                        SlotIds.slotId(TestClocks.NEAR_DATE, zip, "DELIVERY", 11))
                .then().statusCode(409).extract().as(ErrorDto.class);

        assertThat(error.error().code()).isEqualTo("RESERVATION_CANCELLED");
    }

    @Test
    @DisplayName("Rescheduling an unknown reservation is a clean 404")
    void unknownReservationIs404() {
        ErrorDto error = FreshSlotApi
                .reschedule(TestClocks.BASE, "res-does-not-exist",
                        SlotIds.slotId(TestClocks.NEAR_DATE, Ids.uniqueZip(), "DELIVERY", 10))
                .then().statusCode(404).extract().as(ErrorDto.class);

        assertThat(error.error().code()).isEqualTo("RESERVATION_NOT_FOUND");
    }

    @Test
    @DisplayName("Repeated reschedules chain: rescheduledFrom always names the previous slot")
    void repeatedReschedulesChainHistory() {
        String zip = Ids.uniqueZip();
        String first = SlotIds.slotId(TestClocks.NEAR_DATE, zip, "DELIVERY", 10);
        String second = SlotIds.slotId(TestClocks.NEAR_DATE, zip, "DELIVERY", 12);
        String third = SlotIds.slotId(TestClocks.NEAR_DATE, zip, "PICKUP", 15);
        String reservationId = FreshSlotApi.mustReserve(
                TestClocks.BASE, first, Ids.uniqueCustomerId(), "STANDARD");

        FreshSlotApi.reschedule(TestClocks.BASE, reservationId, second).then().statusCode(200);
        ReservationDto after = FreshSlotApi.reschedule(TestClocks.BASE, reservationId, third)
                .then().statusCode(200).extract().as(ReservationDto.class);

        assertThat(after.slotId()).isEqualTo(third);
        assertThat(after.rescheduledFrom()).isEqualTo(second);
    }
}
