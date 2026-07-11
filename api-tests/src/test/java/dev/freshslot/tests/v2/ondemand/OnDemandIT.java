package dev.freshslot.tests.v2.ondemand;

import dev.freshslot.tests.dto.ErrorDto;
import dev.freshslot.tests.dto.v2.V2AvailabilityDto;
import dev.freshslot.tests.dto.v2.V2ReservationDto;
import dev.freshslot.tests.support.FreshSlotV2Api;
import dev.freshslot.tests.support.SeedStores;
import dev.freshslot.tests.support.V2Bookings;
import dev.freshslot.tests.support.V2Isolation;
import dev.freshslot.tests.support.V2TestData;
import io.restassured.response.Response;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvFileSource;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Executor for decision-tables/on-demand.csv: PRD 10 rolling dispatch — the
 * even-hour 2-hour window grid (6 weekday / 4 Sunday), the today-only horizon
 * for both tiers, the order-until-end−30 inclusive cutoff (a window in progress
 * still sells), the exact integer surge thresholds driven by courier-pool
 * loading, fee freezing at booking, and per-type field hygiene.
 *
 * <p>Surge rows pre-load the courier pool with setup bookings on the row's OWN
 * unique date, so utilization arithmetic is exact under full parallelism. The
 * clock is always pinned on the target date itself (today-only type).
 */
@Tag("extended")
class OnDemandIT {

    private static final String TYPE = "ON_DEMAND";

    @ParameterizedTest(name = "[{0}] {1}")
    @CsvFileSource(resources = "/decision-tables/on-demand.csv", numLinesToSkip = 1)
    void onDemand(
            // inputs
            String caseId,
            String description,
            String operation,
            SeedStores store,
            String dateSpec,
            int clockDaysBefore,
            String clockLocalTime,
            String setupStarts,
            String startHHmm,
            String tier,
            String alienField,
            // expected outcomes
            int expectedStatus,
            String expectedErrorCode,
            Integer expectedWindowCount,
            String expectedFirstStart,
            String expectedLastStart,
            String expectedSurge,
            String expectedTotal) {

        // Cross-run guard: draw a day this long-lived app has never dented here.
        LocalDate date = V2Isolation.virginDayDate(
                store, TYPE, dateSpec, "0800", "1000", "1200", "1400", "1600", "1800");
        Instant clock = V2TestData.clockDaysBefore(date, clockDaysBefore, clockLocalTime, store.zone());

        if (setupStarts != null && !"FROZEN".equals(operation)) {
            bookAll(store, date, clock, setupStarts);
        }

        Response response;
        if ("LIST".equals(operation)) {
            response = FreshSlotV2Api.storeAvailability(clock, store.storeId(), date, TYPE);
        } else {
            Map<String, Object> body = V2Bookings.body(store, date, TYPE, startHHmm, tier);
            if ("payloadLbs".equals(alienField)) {
                body.put("payloadLbs", 1.00);
            } else if ("rxRef".equals(alienField)) {
                body.put("rxRef", "rx_alien");
            }
            response = FreshSlotV2Api.reserve(clock, body);
        }

        assertThat(response.statusCode()).as("HTTP status").isEqualTo(expectedStatus);
        if (expectedErrorCode != null) {
            assertThat(response.as(ErrorDto.class).error().code()).isEqualTo(expectedErrorCode);
            return;
        }

        if ("LIST".equals(operation)) {
            V2AvailabilityDto body = response.as(V2AvailabilityDto.class);
            if (expectedWindowCount != null) {
                assertThat(body.windows()).as("window count").hasSize(expectedWindowCount);
            }
            if (expectedFirstStart != null) {
                assertThat(body.windows().getFirst().startTime())
                        .as("first window start").isEqualTo(expectedFirstStart);
            }
            if (expectedLastStart != null) {
                assertThat(body.windows().getLast().startTime())
                        .as("last window start").isEqualTo(expectedLastStart);
            }
            return;
        }

        V2ReservationDto reservation = response.as(V2ReservationDto.class);
        assertThat(reservation.status()).isEqualTo("CONFIRMED");
        if (expectedSurge != null) {
            assertThat(reservation.fees().surgeFee()).as("surge at booking").isEqualTo(expectedSurge);
        }
        if (expectedTotal != null) {
            assertThat(reservation.fees().totalFee()).as("total at booking").isEqualTo(expectedTotal);
        }

        if ("FROZEN".equals(operation)) {
            // Later demand pushes the window's quote up — the reservation's fee must not move.
            bookAll(store, date, clock, setupStarts);
            V2ReservationDto reread = FreshSlotV2Api.getReservation(reservation.reservationId())
                    .then().statusCode(200).extract().as(V2ReservationDto.class);
            assertThat(reread.fees().totalFee())
                    .as("fee frozen at booking (AC-10.6)").isEqualTo(expectedTotal);
            assertThat(reread.fees().surgeFee()).isEqualTo(expectedSurge);
        }
    }

    private static void bookAll(SeedStores store, LocalDate date, Instant clock, String starts) {
        for (String start : starts.split(";")) {
            FreshSlotV2Api.mustReserve(clock, V2Bookings.body(store, date, TYPE, start, "STANDARD"));
        }
    }
}
