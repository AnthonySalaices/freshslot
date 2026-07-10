package dev.freshslot.tests.capacitymanagement;

import dev.freshslot.tests.dto.CapacityDto;
import dev.freshslot.tests.dto.ErrorDto;
import dev.freshslot.tests.dto.SlotsResponseDto;
import dev.freshslot.tests.support.FreshSlotApi;
import dev.freshslot.tests.support.Ids;
import dev.freshslot.tests.support.SlotIds;
import dev.freshslot.tests.support.TestClocks;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Capacity behaviors that span multiple calls and so don't fit a single
 * decision-table row: release on cancel, disappearance from availability,
 * and capacity lookups for slots that cannot exist.
 */
@Tag("regression")
class CapacityLifecycleIT {

    @Test
    @DisplayName("Cancelling a reservation releases its slot capacity")
    void cancelReleasesCapacity() {
        String zip = Ids.uniqueZip();
        String slotId = SlotIds.slotId(TestClocks.NEAR_DATE, zip, "PICKUP", 8); // flash slot, capacity 1

        String reservationId = FreshSlotApi.mustReserve(
                TestClocks.BASE, slotId, Ids.uniqueCustomerId(), "STANDARD");
        assertThat(remaining(slotId)).isZero();

        FreshSlotApi.cancel(reservationId).then().statusCode(204);
        assertThat(remaining(slotId)).isEqualTo(1);

        // Idempotent second cancel must NOT release capacity twice.
        FreshSlotApi.cancel(reservationId).then().statusCode(204);
        assertThat(remaining(slotId)).isEqualTo(1);
    }

    @Test
    @DisplayName("A full slot disappears from GET /v1/slots availability")
    void fullSlotVanishesFromAvailability() {
        String zip = Ids.uniqueZip();
        String slotId = SlotIds.slotId(TestClocks.NEAR_DATE, zip, "DELIVERY", 8); // flash slot
        FreshSlotApi.mustReserve(TestClocks.BASE, slotId, Ids.uniqueCustomerId(), "STANDARD");

        SlotsResponseDto slots = FreshSlotApi
                .listSlots(TestClocks.BASE, TestClocks.NEAR_DATE, zip, "DELIVERY")
                .then().statusCode(200).extract().as(SlotsResponseDto.class);

        assertThat(slots.slots())
                .as("the filled 08:00 flash slot must not be offered")
                .hasSize(12)
                .noneMatch(slot -> slot.slotId().equals(slotId));
    }

    @Test
    @DisplayName("Capacity lookup for a structurally invalid slot id is a clean 404")
    void capacityForInvalidSlotIdIs404() {
        ErrorDto error = FreshSlotApi.capacity("not-a-slot-id")
                .then().statusCode(404).extract().as(ErrorDto.class);
        assertThat(error.error().code()).isEqualTo("SLOT_NOT_FOUND");
    }

    private int remaining(String slotId) {
        return FreshSlotApi.capacity(slotId)
                .then().statusCode(200).extract().as(CapacityDto.class).remaining();
    }
}
