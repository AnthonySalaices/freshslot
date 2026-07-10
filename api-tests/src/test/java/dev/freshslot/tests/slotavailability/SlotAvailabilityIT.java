package dev.freshslot.tests.slotavailability;

import dev.freshslot.tests.dto.ErrorDto;
import dev.freshslot.tests.dto.SlotsResponseDto;
import dev.freshslot.tests.http.Api;
import io.restassured.response.Response;
import io.restassured.specification.RequestSpecification;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvFileSource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Executor for decision-tables/slot-availability.csv: GET /v1/slots filtering by
 * date validity, booking horizon, cutoff-aware same-day listing, blackouts,
 * ZIP-derived timezones (including the DST spring-forward and no-DST Phoenix),
 * and request validation.
 */
@Tag("regression")
class SlotAvailabilityIT {

    @ParameterizedTest(name = "[{0}] {1}")
    @CsvFileSource(resources = "/decision-tables/slot-availability.csv", numLinesToSkip = 1)
    void slotAvailability(
            // inputs
            String caseId,
            String description,
            String clockUtc,
            String date,
            String zip,
            String serviceType,
            // expected outcomes
            int expectedStatus,
            Boolean expectedBlackout,
            Integer expectedSlotCount,
            String expectedFirstStart,
            String expectedTimezone,
            String expectedErrorCode) {

        RequestSpecification request = Api.spec().header(Api.TEST_CLOCK_HEADER, clockUtc);
        if (date != null) {
            request.queryParam("date", date);
        }
        if (zip != null) {
            request.queryParam("zip", zip);
        }
        if (serviceType != null) {
            request.queryParam("serviceType", serviceType);
        }
        Response response = request.get("/v1/slots");

        assertThat(response.statusCode()).as("HTTP status").isEqualTo(expectedStatus);

        if (expectedErrorCode != null) {
            assertThat(response.as(ErrorDto.class).error().code()).isEqualTo(expectedErrorCode);
            return;
        }

        SlotsResponseDto body = response.as(SlotsResponseDto.class);
        if (expectedBlackout != null) {
            assertThat(body.blackout()).as("blackout flag").isEqualTo(expectedBlackout);
        }
        if (expectedTimezone != null) {
            assertThat(body.timezone()).isEqualTo(expectedTimezone);
        }
        if (expectedSlotCount != null) {
            assertThat(body.slots()).as("bookable slot count").hasSize(expectedSlotCount);
        }
        if (expectedFirstStart != null) {
            assertThat(body.slots()).isNotEmpty();
            assertThat(body.slots().getFirst().startTime())
                    .as("earliest bookable slot")
                    .isEqualTo(expectedFirstStart);
        }
    }
}
