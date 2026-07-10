package dev.freshslot.tests.capacitymanagement;

import dev.freshslot.tests.dto.CapacityDto;
import dev.freshslot.tests.dto.ErrorDto;
import dev.freshslot.tests.support.FreshSlotApi;
import dev.freshslot.tests.support.Ids;
import dev.freshslot.tests.support.SlotIds;
import dev.freshslot.tests.support.TestClocks;
import io.restassured.response.Response;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvFileSource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Executor for decision-tables/capacity-limits.csv: per-slot capacity enforcement.
 * Each row books a freshly generated ZIP, so it owns its slot outright and can
 * assert exact reserved/remaining numbers via GET /v1/capacity/{slotId}.
 */
@Tag("regression")
class CapacityLimitsIT {

    @ParameterizedTest(name = "[{0}] {1}")
    @CsvFileSource(resources = "/decision-tables/capacity-limits.csv", numLinesToSkip = 1)
    void capacityLimits(
            // inputs
            String caseId,
            String description,
            int slotHour,
            int bookCount,
            // expected outcomes
            int expectedCapacity,
            int expectedSuccesses,
            int expectedFinalRemaining,
            int expectedLastStatus) {

        String zip = Ids.uniqueZip();
        String slotId = SlotIds.slotId(TestClocks.NEAR_DATE, zip, "DELIVERY", slotHour);

        int successes = 0;
        int lastStatus = -1;
        for (int i = 0; i < bookCount; i++) {
            Response response = FreshSlotApi.reserve(
                    TestClocks.BASE, slotId, Ids.uniqueCustomerId(), "STANDARD");
            lastStatus = response.statusCode();
            assertThat(lastStatus)
                    .as("every booking attempt must be accepted or a clean SLOT_FULL")
                    .isIn(201, 409);
            if (lastStatus == 201) {
                successes++;
            } else {
                assertThat(response.as(ErrorDto.class).error().code()).isEqualTo("SLOT_FULL");
            }
        }

        assertThat(lastStatus).as("status of the final attempt").isEqualTo(expectedLastStatus);
        assertThat(successes).as("accepted bookings").isEqualTo(expectedSuccesses);

        CapacityDto capacity = FreshSlotApi.capacity(slotId)
                .then().statusCode(200).extract().as(CapacityDto.class);
        assertThat(capacity.capacity()).isEqualTo(expectedCapacity);
        assertThat(capacity.remaining()).isEqualTo(expectedFinalRemaining);
    }
}
