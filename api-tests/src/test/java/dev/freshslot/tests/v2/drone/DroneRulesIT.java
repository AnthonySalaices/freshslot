package dev.freshslot.tests.v2.drone;

import dev.freshslot.tests.dto.ErrorDto;
import dev.freshslot.tests.dto.v2.V2AvailabilityDto;
import dev.freshslot.tests.dto.v2.V2ReservationDto;
import dev.freshslot.tests.support.FreshSlotV2Api;
import dev.freshslot.tests.support.Ids;
import dev.freshslot.tests.support.SeedStores;
import dev.freshslot.tests.support.V2Isolation;
import dev.freshslot.tests.support.V2TestData;
import dev.freshslot.tests.support.WindowIds;
import io.restassured.response.Response;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvFileSource;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Executor for decision-tables/drone-rules.csv: PRD 8's physics and regulation
 * gates — the 5.00-lb inclusive payload boundary, the contractual HALF_UP range
 * rounding (SEED-DATA §6's verified boundary trio on store-0202's meridian), the
 * fixed monthly twilight envelope vs the 19:00 FAA curfew, the per-request
 * injectable weather source (grounding set, today-only, unknown-value 400), and
 * the 30-minute inclusive cutoff.
 *
 * <p>Rows pin the sky with X-Test-Weather exactly as they pin time with
 * X-Test-Clock; twilight rows draw their unique date inside the named month.
 */
@Tag("extended")
class DroneRulesIT {

    @ParameterizedTest(name = "[{0}] {1}")
    @CsvFileSource(resources = "/decision-tables/drone-rules.csv", numLinesToSkip = 1)
    void droneRules(
            // inputs
            String caseId,
            String description,
            String operation,
            SeedStores store,
            String dateSpec,
            String startHHmm,
            String payloadLbs,
            Double dropoffLat,
            Double dropoffLon,
            String weather,
            int clockDaysBefore,
            String clockLocalTime,
            // expected outcomes
            int expectedStatus,
            String expectedErrorCode,
            Integer expectedWindowCount,
            String expectedFirstStart,
            String expectedLastStart,
            Boolean expectedGrounded,
            String expectedWeather) {

        // Cross-run guard: draw a day this long-lived app has never dented here.
        LocalDate date = V2Isolation.virginDayDate(store, "DRONE_DELIVERY", dateSpec, V2Isolation.grid(8, 18));
        Instant clock = V2TestData.clockDaysBefore(date, clockDaysBefore, clockLocalTime, store.zone());

        Response response;
        if ("LIST".equals(operation)) {
            response = FreshSlotV2Api.storeAvailability(
                    clock, weather, store.storeId(), date, "DRONE_DELIVERY", null);
        } else {
            String windowId = WindowIds.windowId(store, date, "DRONE_DELIVERY", startHHmm);
            Map<String, Object> body =
                    FreshSlotV2Api.reservationBody(windowId, Ids.uniqueCustomerId(), "STANDARD");
            if (payloadLbs != null) {
                body.put("payloadLbs", new BigDecimal(payloadLbs)); // exact decimals on the wire
            }
            body.put("dropoffLat", dropoffLat);
            body.put("dropoffLon", dropoffLon);
            response = FreshSlotV2Api.reserve(clock, weather, body);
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
            if (expectedGrounded != null) {
                assertThat(body.grounded()).as("grounded flag").isEqualTo(expectedGrounded);
            }
            if (expectedWeather != null) {
                assertThat(body.weather()).as("effective condition").isEqualTo(expectedWeather);
            }
        } else {
            V2ReservationDto reservation = response.as(V2ReservationDto.class);
            assertThat(reservation.status()).isEqualTo("CONFIRMED");
            assertThat(reservation.serviceType()).isEqualTo("DRONE_DELIVERY");
        }
    }
}
