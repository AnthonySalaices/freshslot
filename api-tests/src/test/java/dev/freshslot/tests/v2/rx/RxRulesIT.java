package dev.freshslot.tests.v2.rx;

import dev.freshslot.tests.dto.ErrorDto;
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

import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Executor for decision-tables/rx-rules.csv: PRD 9 prescription compliance —
 * the verification flags (signatureRequired is server-set true and cannot be
 * disabled; idVerificationRequired defaults true), rxRef shape validation, the
 * pharmacist pool, the controlled-substance trio (min(tier, 2)-day horizon for
 * both tiers, one active order per customer across all stores with cancel
 * freeing it, no reschedule ever), and the 4-hour inclusive cutoff (pinned at
 * no-DST Phoenix).
 */
@Tag("extended")
class RxRulesIT {

    private static final String TYPE = "RX_DELIVERY";

    @ParameterizedTest(name = "[{0}] {1}")
    @CsvFileSource(resources = "/decision-tables/rx-rules.csv", numLinesToSkip = 1)
    void rxRules(
            // inputs
            String caseId,
            String description,
            String operation,
            SeedStores store,
            SeedStores storeB,
            String tier,
            Boolean controlled,
            Boolean idVerificationRequired,
            Boolean signatureRequired,
            String rxRefSpec,
            int clockDaysBefore,
            String clockLocalTime,
            String startHHmm,
            // expected outcomes
            int expectedStatus,
            String expectedErrorCode,
            Boolean expectedIdVerification) {

        // Cross-run guard: draw a day this long-lived app has never dented here.
        LocalDate date = V2Isolation.virginDayDate(store, TYPE, "", "1400", "1500");
        Instant clock = V2TestData.clockDaysBefore(date, clockDaysBefore, clockLocalTime, store.zone());
        String customerId = Ids.uniqueCustomerId();

        Response response = switch (operation) {
            case "BOOK" -> FreshSlotV2Api.reserve(clock, rxBody(
                    store, date, startHHmm, customerId, tier, controlled,
                    idVerificationRequired, signatureRequired, rxRefSpec));

            case "POOL_THIRD" -> {
                // Two pharmacists on shift: the window physically holds two orders.
                FreshSlotV2Api.mustReserve(clock, rxBody(store, date, startHHmm,
                        Ids.uniqueCustomerId(), tier, null, null, null, "VALID"));
                FreshSlotV2Api.mustReserve(clock, rxBody(store, date, startHHmm,
                        Ids.uniqueCustomerId(), tier, null, null, null, "VALID"));
                yield FreshSlotV2Api.reserve(clock, rxBody(store, date, startHHmm,
                        customerId, tier, null, null, null, "VALID"));
            }

            case "SECOND" -> {
                // Same customer, a second order at a DIFFERENT store on its own date.
                FreshSlotV2Api.mustReserve(clock, rxBody(store, date, startHHmm,
                        customerId, tier, controlled, null, null, "VALID"));
                LocalDate dateB = V2Isolation.virginWindowDate(storeB, TYPE, startHHmm);
                Instant clockB = V2TestData.clockDaysBefore(
                        dateB, clockDaysBefore, clockLocalTime, storeB.zone());
                yield FreshSlotV2Api.reserve(clockB, rxBody(storeB, dateB, startHHmm,
                        customerId, tier, controlled, null, null, "VALID"));
            }

            case "CANCEL_FREES" -> {
                String first = FreshSlotV2Api.mustReserve(clock, rxBody(store, date, startHHmm,
                        customerId, tier, controlled, null, null, "VALID"));
                LocalDate dateB = V2Isolation.virginWindowDate(storeB, TYPE, startHHmm);
                Instant clockB = V2TestData.clockDaysBefore(
                        dateB, clockDaysBefore, clockLocalTime, storeB.zone());
                Map<String, Object> second = rxBody(storeB, dateB, startHHmm,
                        customerId, tier, controlled, null, null, "VALID");
                assertThat(FreshSlotV2Api.reserve(clockB, second).statusCode())
                        .as("second controlled order while the first is active").isEqualTo(409);
                FreshSlotV2Api.cancel(first).then().statusCode(204);
                yield FreshSlotV2Api.reserve(clockB, second);
            }

            case "RESCHEDULE" -> {
                Response booked = FreshSlotV2Api.reserve(clock, rxBody(store, date, startHHmm,
                        customerId, tier, controlled, null, null, "VALID"));
                assertThat(booked.statusCode()).as("setup booking").isEqualTo(201);
                String reservationId = booked.jsonPath().getString("reservationId");
                String originalWindow = booked.jsonPath().getString("windowId");
                String target = WindowIds.windowId(store, date, TYPE, "1500");
                Response moved = FreshSlotV2Api.reschedule(clock, reservationId, target);
                if (moved.statusCode() != 200) {
                    // Preserve-on-failure (R-4b): the original must be untouched.
                    V2ReservationDto original = FreshSlotV2Api.getReservation(reservationId)
                            .then().statusCode(200).extract().as(V2ReservationDto.class);
                    assertThat(original.status()).as("original after failed move").isEqualTo("CONFIRMED");
                    assertThat(original.windowId()).isEqualTo(originalWindow);
                }
                yield moved;
            }

            default -> throw new IllegalArgumentException("Unknown operation " + operation);
        };

        assertThat(response.statusCode()).as("HTTP status").isEqualTo(expectedStatus);
        if (expectedErrorCode != null) {
            assertThat(response.as(ErrorDto.class).error().code()).isEqualTo(expectedErrorCode);
            return;
        }

        V2ReservationDto reservation = response.as(V2ReservationDto.class);
        assertThat(reservation.status()).isEqualTo("CONFIRMED");
        assertThat(reservation.signatureRequired())
                .as("signatureRequired is server-set true on every RX reservation").isTrue();
        if (expectedIdVerification != null) {
            assertThat(reservation.idVerificationRequired())
                    .as("idVerificationRequired echo").isEqualTo(expectedIdVerification);
        }
        if ("RESCHEDULE".equals(operation)) {
            assertThat(reservation.windowId()).as("moved window").endsWith("-1500");
            assertThat(reservation.rescheduledFrom()).as("rescheduledFrom").endsWith("-1400");
        }
    }

    private static Map<String, Object> rxBody(
            SeedStores store, LocalDate date, String startHHmm, String customerId, String tier,
            Boolean controlled, Boolean idVerificationRequired, Boolean signatureRequired,
            String rxRefSpec) {
        String windowId = WindowIds.windowId(store, date, TYPE, startHHmm);
        Map<String, Object> body = FreshSlotV2Api.reservationBody(windowId, customerId, tier);
        switch (rxRefSpec) {
            case "VALID" -> body.put("rxRef", V2TestData.uniqueRxRef());
            case "TOO_LONG" -> body.put("rxRef", "x".repeat(33));
            case "MISSING" -> {
                // rxRef deliberately absent (AC-9.8).
            }
            default -> throw new IllegalArgumentException("Unknown rxRefSpec " + rxRefSpec);
        }
        if (controlled != null) {
            body.put("controlled", controlled);
        }
        if (idVerificationRequired != null) {
            body.put("idVerificationRequired", idVerificationRequired);
        }
        if (signatureRequired != null) {
            body.put("signatureRequired", signatureRequired);
        }
        return body;
    }
}
