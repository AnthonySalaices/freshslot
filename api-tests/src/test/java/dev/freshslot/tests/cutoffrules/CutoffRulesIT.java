package dev.freshslot.tests.cutoffrules;

import dev.freshslot.tests.dto.ErrorDto;
import dev.freshslot.tests.dto.ReservationDto;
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
 * Executor for decision-tables/cutoff-rules.csv: POST /v1/reservations against the
 * timezone-aware order cutoff (DELIVERY 2h, PICKUP 1h, boundary inclusive). Every
 * row books a freshly generated ZIP, so rows are independent and re-runnable.
 */
@Tag("regression")
class CutoffRulesIT {

    @ParameterizedTest(name = "[{0}] {1}")
    @CsvFileSource(resources = "/decision-tables/cutoff-rules.csv", numLinesToSkip = 1)
    void cutoffRules(
            // inputs
            String caseId,
            String description,
            Instant clockUtc,
            Ids.ZipRegion region,
            LocalDate slotDate,
            int slotHour,
            String serviceType,
            String tier,
            // expected outcomes
            int expectedStatus,
            String expectedErrorCode) {

        String zip = Ids.uniqueZip(region);
        String slotId = SlotIds.slotId(slotDate, zip, serviceType, slotHour);

        Response response = FreshSlotApi.reserve(clockUtc, slotId, Ids.uniqueCustomerId(), tier);

        assertThat(response.statusCode()).as("HTTP status").isEqualTo(expectedStatus);
        if (expectedErrorCode != null) {
            assertThat(response.as(ErrorDto.class).error().code()).isEqualTo(expectedErrorCode);
        } else {
            ReservationDto reservation = response.as(ReservationDto.class);
            assertThat(reservation.status()).isEqualTo("CONFIRMED");
            assertThat(reservation.slotId()).isEqualTo(slotId);
        }
    }
}
