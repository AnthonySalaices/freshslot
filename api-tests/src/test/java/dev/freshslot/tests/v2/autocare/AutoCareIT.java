package dev.freshslot.tests.v2.autocare;

import dev.freshslot.tests.dto.ErrorDto;
import dev.freshslot.tests.dto.v2.V2AvailabilityDto;
import dev.freshslot.tests.dto.v2.V2CapacityDto;
import dev.freshslot.tests.dto.v2.V2ReservationDto;
import dev.freshslot.tests.support.FreshSlotV2Api;
import dev.freshslot.tests.support.SeedStores;
import dev.freshslot.tests.support.V2Bookings;
import dev.freshslot.tests.support.V2Isolation;
import dev.freshslot.tests.support.V2TestData;
import dev.freshslot.tests.support.WindowIds;
import io.restassured.response.Response;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvFileSource;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Executor for decision-tables/auto-care.csv: PRD 11 multi-hour appointments —
 * menu validation, span existence on the grid (FULL_DETAIL's last conceivable
 * start is 17:00) vs store-hours containment (Sunday 16:00 books, 17:00 is
 * STORE_CLOSED), all-or-nothing bay consumption across covered hours, the
 * exactly-once release on cancel, the type lock and part-locked-target
 * reschedules (originals preserved), the 1-hour inclusive cutoff, and both
 * availability shapes (filtered start-hours vs the per-hour bay view, which
 * carries no fees per TECH-SPEC DR-4).
 */
@Tag("extended")
class AutoCareIT {

    private static final String TYPE = "AUTO_CARE";

    @ParameterizedTest(name = "[{0}] {1}")
    @CsvFileSource(resources = "/decision-tables/auto-care.csv", numLinesToSkip = 1)
    void autoCare(
            // inputs
            String caseId,
            String description,
            String operation,
            SeedStores store,
            String dateSpec,
            String serviceCode,
            String setupSpec,
            String startHHmm,
            int clockDaysBefore,
            String clockLocalTime,
            String rescheduleTarget,
            String alienField,
            // expected outcomes
            int expectedStatus,
            String expectedErrorCode,
            String expectedEndTime,
            Integer expectedWindowCount,
            String expectedFirstStart,
            String expectedLastStart) {

        // Cross-run guard: draw a day this long-lived app has never dented here.
        LocalDate date = V2Isolation.virginDayDate(store, TYPE, dateSpec, V2Isolation.grid(8, 19));
        Instant clock = V2TestData.clockDaysBefore(date, clockDaysBefore, clockLocalTime, store.zone());

        if (setupSpec != null) {
            for (String setup : setupSpec.split(";")) {
                String[] codeAndStart = setup.split("@");
                FreshSlotV2Api.mustReserve(clock,
                        V2Bookings.body(store, date, TYPE, codeAndStart[1], "STANDARD", codeAndStart[0]));
            }
        }

        Response response = switch (operation) {
            case "BOOK" -> {
                Map<String, Object> body =
                        V2Bookings.body(store, date, TYPE, startHHmm, "STANDARD", serviceCode);
                if (serviceCode == null) {
                    body.remove("serviceCode");
                }
                if ("rxRef".equals(alienField)) {
                    body.put("rxRef", "rx_alien");
                }
                yield FreshSlotV2Api.reserve(clock, body);
            }

            case "LIST" -> FreshSlotV2Api.storeAvailability(
                    clock, null, store.storeId(), date, TYPE, serviceCode);

            case "CANCEL_RELEASE" -> {
                String reservationId = FreshSlotV2Api.mustReserve(clock,
                        V2Bookings.body(store, date, TYPE, startHHmm, "STANDARD", serviceCode));
                FreshSlotV2Api.cancel(reservationId).then().statusCode(204);
                assertCoveredHoursFree(clock, store, date, startHHmm, 3);
                // The repeat cancel is an idempotent no-op and frees nothing further.
                Response repeat = FreshSlotV2Api.cancel(reservationId);
                assertCoveredHoursFree(clock, store, date, startHHmm, 3);
                yield repeat;
            }

            case "RESCHEDULE_CROSS" -> {
                String reservationId = FreshSlotV2Api.mustReserve(clock,
                        V2Bookings.body(store, date, TYPE, startHHmm, "STANDARD", serviceCode));
                String target = WindowIds.windowId(store, date, "RX_DELIVERY", rescheduleTarget);
                yield FreshSlotV2Api.reschedule(clock, reservationId, target);
            }

            case "RESCHEDULE_LOCKED" -> {
                String reservationId = FreshSlotV2Api.mustReserve(clock,
                        V2Bookings.body(store, date, TYPE, startHHmm, "STANDARD", serviceCode));
                String target = WindowIds.windowId(store, date, TYPE, rescheduleTarget);
                Response moved = FreshSlotV2Api.reschedule(clock, reservationId, target);
                // Preserve-on-failure (AC-11.8): the original holds BOTH its hours.
                V2ReservationDto original = FreshSlotV2Api.getReservation(reservationId)
                        .then().statusCode(200).extract().as(V2ReservationDto.class);
                assertThat(original.status()).as("original after failed move").isEqualTo("CONFIRMED");
                assertThat(original.windowId()).endsWith("-" + startHHmm);
                assertThat(bookedAt(clock, store, date, startHHmm))
                        .as("first covered hour still committed").isEqualTo(1);
                assertThat(bookedAt(clock, store, date, "1100"))
                        .as("second covered hour still committed").isEqualTo(1);
                yield moved;
            }

            default -> throw new IllegalArgumentException("Unknown operation " + operation);
        };

        assertThat(response.statusCode()).as("HTTP status").isEqualTo(expectedStatus);
        if (expectedErrorCode != null) {
            assertThat(response.as(ErrorDto.class).error().code()).isEqualTo(expectedErrorCode);
            return;
        }

        if ("LIST".equals(operation)) {
            V2AvailabilityDto body = response.as(V2AvailabilityDto.class);
            assertThat(body.windows()).as("window count").hasSize(expectedWindowCount);
            assertThat(body.windows().getFirst().startTime()).isEqualTo(expectedFirstStart);
            assertThat(body.windows().getLast().startTime()).isEqualTo(expectedLastStart);
            if (serviceCode == null) {
                // DR-4: the unfiltered per-hour capacity view is not a priceable offer.
                assertThat(body.windows().getFirst().fees()).as("fees on the bay view").isNull();
            }
            return;
        }

        if ("BOOK".equals(operation) && expectedEndTime != null) {
            V2ReservationDto reservation = response.as(V2ReservationDto.class);
            assertThat(reservation.status()).isEqualTo("CONFIRMED");
            assertThat(reservation.endTime())
                    .as("end = start + menu duration").isEqualTo(expectedEndTime);
        }
    }

    /** Asserts hour-by-hour that a span starting at {@code startHHmm} holds no bays. */
    private static void assertCoveredHoursFree(
            Instant clock, SeedStores store, LocalDate date, String startHHmm, int hours) {
        int startHour = Integer.parseInt(startHHmm.substring(0, 2));
        for (int h = startHour; h < startHour + hours; h++) {
            assertThat(bookedAt(clock, store, date, "%02d00".formatted(h)))
                    .as("bays committed in hour %02d after release", h).isZero();
        }
    }

    private static int bookedAt(Instant clock, SeedStores store, LocalDate date, String startHHmm) {
        return FreshSlotV2Api.capacity(clock, WindowIds.windowId(store, date, TYPE, startHHmm))
                .then().statusCode(200).extract().as(V2CapacityDto.class).booked();
    }
}
