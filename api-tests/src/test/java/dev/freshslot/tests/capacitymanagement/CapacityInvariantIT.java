package dev.freshslot.tests.capacitymanagement;

import dev.freshslot.tests.dto.CapacityDto;
import dev.freshslot.tests.support.FreshSlotApi;
import dev.freshslot.tests.support.Ids;
import dev.freshslot.tests.support.SlotIds;
import dev.freshslot.tests.support.TestClocks;
import io.restassured.response.Response;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Tag;
import net.jqwik.api.constraints.IntRange;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Property-based invariant: <b>capacity is never exceeded</b>. Whatever mix of
 * booking pressure a slot receives, accepted bookings never pass the advertised
 * capacity, the arithmetic of the capacity endpoint stays consistent, and every
 * rejection is a clean SLOT_FULL — never a 5xx or a silent overbook.
 */
@Tag("regression")
class CapacityInvariantIT {

    @Property(tries = 20)
    void capacityIsNeverExceeded(
            @ForAll @IntRange(min = 1, max = 6) int attempts,
            @ForAll boolean flashSlot,
            @ForAll boolean delivery) {

        int hour = flashSlot ? 8 : 12;
        String serviceType = delivery ? "DELIVERY" : "PICKUP";
        String slotId = SlotIds.slotId(TestClocks.NEAR_DATE, Ids.uniqueZip(), serviceType, hour);

        int accepted = 0;
        for (int i = 0; i < attempts; i++) {
            Response response = FreshSlotApi.reserve(
                    TestClocks.BASE, slotId, Ids.uniqueCustomerId(), "STANDARD");
            assertThat(response.statusCode()).isIn(201, 409);
            if (response.statusCode() == 201) {
                accepted++;
            }
        }

        CapacityDto capacity = FreshSlotApi.capacity(slotId)
                .then().statusCode(200).extract().as(CapacityDto.class);

        assertThat(accepted)
                .as("accepted bookings must never exceed capacity")
                .isLessThanOrEqualTo(capacity.capacity());
        assertThat(accepted)
                .as("bookings below capacity must all be accepted")
                .isEqualTo(Math.min(attempts, capacity.capacity()));
        assertThat(capacity.remaining())
                .as("remaining must be capacity minus accepted, never negative")
                .isEqualTo(capacity.capacity() - accepted)
                .isGreaterThanOrEqualTo(0);
    }
}
