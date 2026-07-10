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
 * Executor for decision-tables/tier-horizon.csv: how far ahead each customer tier
 * may book (STANDARD 3 days, PREMIUM 7, inclusive), measured against "today" in
 * the slot's own timezone — the tz-edge rows catch UTC-naive implementations.
 *
 * <p>All rows book the 14:00 DELIVERY slot so the cutoff rule never interferes;
 * cutoff/horizon interplay is covered by decision-tables/cutoff-rules.csv.
 */
@Tag("regression")
class TierHorizonIT {

    private static final int NOON_ISH_HOUR = 14;

    @ParameterizedTest(name = "[{0}] {1}")
    @CsvFileSource(resources = "/decision-tables/tier-horizon.csv", numLinesToSkip = 1)
    void tierHorizon(
            // inputs
            String caseId,
            String description,
            Instant clockUtc,
            Ids.ZipRegion region,
            String tier,
            LocalDate slotDate,
            // expected outcomes
            int expectedStatus,
            String expectedErrorCode) {

        String zip = Ids.uniqueZip(region);
        String slotId = SlotIds.slotId(slotDate, zip, "DELIVERY", NOON_ISH_HOUR);

        Response response = FreshSlotApi.reserve(clockUtc, slotId, Ids.uniqueCustomerId(), tier);

        assertThat(response.statusCode()).as("HTTP status").isEqualTo(expectedStatus);
        if (expectedErrorCode != null) {
            assertThat(response.as(ErrorDto.class).error().code()).isEqualTo(expectedErrorCode);
        } else {
            assertThat(response.as(ReservationDto.class).customerTier()).isEqualTo(tier);
        }
    }
}
