package dev.freshslot.tests.slotavailability;

import dev.freshslot.tests.dto.ErrorDto;
import dev.freshslot.tests.dto.SlotsResponseDto;
import dev.freshslot.tests.support.FreshSlotApi;
import dev.freshslot.tests.support.Ids;
import dev.freshslot.tests.support.SlotIds;
import io.restassured.response.Response;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvFileSource;

import java.time.Instant;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Executor for decision-tables/blackout-dates.csv: holiday blackout dates across
 * all three read/write surfaces — slot listing, reservation, capacity lookup.
 * The {@code action} column selects which endpoint the row exercises.
 */
@Tag("regression")
class BlackoutDatesIT {

    private static final int MIDDAY_HOUR = 10;

    @ParameterizedTest(name = "[{0}] {1}")
    @CsvFileSource(resources = "/decision-tables/blackout-dates.csv", numLinesToSkip = 1)
    void blackoutDates(
            // inputs
            String caseId,
            String description,
            String action,
            Instant clockUtc,
            LocalDate date,
            String serviceType,
            String tier,
            // expected outcomes
            int expectedStatus,
            String expectedErrorCode,
            Boolean expectedBlackout,
            Integer expectedSlotCount) {

        String zip = Ids.uniqueZip();
        Response response = switch (action) {
            case "SLOTS" -> FreshSlotApi.listSlots(clockUtc, date, zip, serviceType);
            case "RESERVE" -> FreshSlotApi.reserve(clockUtc,
                    SlotIds.slotId(date, zip, serviceType, MIDDAY_HOUR),
                    Ids.uniqueCustomerId(), tier);
            case "CAPACITY" -> FreshSlotApi.capacity(
                    SlotIds.slotId(date, zip, serviceType, MIDDAY_HOUR));
            default -> throw new IllegalArgumentException("Unknown action in CSV: " + action);
        };

        assertThat(response.statusCode()).as("HTTP status").isEqualTo(expectedStatus);
        if (expectedErrorCode != null) {
            assertThat(response.as(ErrorDto.class).error().code()).isEqualTo(expectedErrorCode);
            return;
        }
        SlotsResponseDto body = response.as(SlotsResponseDto.class);
        assertThat(body.blackout()).as("blackout flag").isEqualTo(expectedBlackout);
        assertThat(body.slots()).as("offered slots").hasSize(expectedSlotCount);
    }
}
