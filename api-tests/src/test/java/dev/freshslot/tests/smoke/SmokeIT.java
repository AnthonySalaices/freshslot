package dev.freshslot.tests.smoke;

import dev.freshslot.tests.dto.ReservationDto;
import dev.freshslot.tests.dto.SlotsResponseDto;
import dev.freshslot.tests.support.FreshSlotApi;
import dev.freshslot.tests.support.Ids;
import dev.freshslot.tests.support.SlotIds;
import dev.freshslot.tests.support.TestClocks;
import io.restassured.response.Response;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Deploy-gate smoke tier: is the deployment fundamentally alive and able to
 * complete one full customer journey? Fast by design — run this first, on
 * every deploy, before the wider regression tier.
 */
@Tag("smoke")
@Tag("regression")
class SmokeIT {

    @Test
    @DisplayName("A full day of bookable slots is offered for a near-term date")
    void slotsAreOffered() {
        String zip = Ids.uniqueZip();

        SlotsResponseDto slots = FreshSlotApi
                .listSlots(TestClocks.BASE, TestClocks.NEAR_DATE, zip, "DELIVERY")
                .then().statusCode(200).extract().as(SlotsResponseDto.class);

        assertThat(slots.blackout()).isFalse();
        assertThat(slots.timezone()).isEqualTo("America/Chicago");
        assertThat(slots.slots())
                .as("hourly slots 08:00-20:00 on an untouched future date")
                .hasSize(13)
                .allSatisfy(slot -> {
                    assertThat(slot.remaining()).isPositive();
                    assertThat(slot.zip()).isEqualTo(zip);
                    assertThat(slot.serviceType()).isEqualTo("DELIVERY");
                });
    }

    @Test
    @DisplayName("Reserve -> read -> reschedule -> cancel completes as one journey")
    void fullReservationLifecycle() {
        String zip = Ids.uniqueZip();
        String customerId = Ids.uniqueCustomerId();
        String slotId = SlotIds.slotId(TestClocks.NEAR_DATE, zip, "DELIVERY", 10);
        String newSlotId = SlotIds.slotId(TestClocks.NEAR_DATE, zip, "PICKUP", 14);

        // Reserve
        ReservationDto created = FreshSlotApi
                .reserve(TestClocks.BASE, slotId, customerId, "STANDARD")
                .then().statusCode(201).extract().as(ReservationDto.class);
        assertThat(created.status()).isEqualTo("CONFIRMED");
        assertThat(created.slotId()).isEqualTo(slotId);
        assertThat(created.reservationId()).isNotBlank();

        // Read it back
        ReservationDto fetched = FreshSlotApi
                .getReservation(created.reservationId())
                .then().statusCode(200).extract().as(ReservationDto.class);
        assertThat(fetched).isEqualTo(created);

        // Reschedule
        ReservationDto moved = FreshSlotApi
                .reschedule(TestClocks.BASE, created.reservationId(), newSlotId)
                .then().statusCode(200).extract().as(ReservationDto.class);
        assertThat(moved.slotId()).isEqualTo(newSlotId);
        assertThat(moved.rescheduledFrom()).isEqualTo(slotId);
        assertThat(moved.status()).isEqualTo("CONFIRMED");

        // Cancel
        Response cancelled = FreshSlotApi.cancel(created.reservationId());
        assertThat(cancelled.statusCode()).isEqualTo(204);
        assertThat(FreshSlotApi.getReservation(created.reservationId())
                .then().statusCode(200).extract().as(ReservationDto.class).status())
                .isEqualTo("CANCELLED");
    }
}
