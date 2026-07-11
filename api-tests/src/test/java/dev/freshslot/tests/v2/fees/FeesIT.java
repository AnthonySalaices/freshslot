package dev.freshslot.tests.v2.fees;

import dev.freshslot.tests.dto.ErrorDto;
import dev.freshslot.tests.dto.v2.FeesDto;
import dev.freshslot.tests.dto.v2.V2AvailabilityDto;
import dev.freshslot.tests.dto.v2.V2ReservationDto;
import dev.freshslot.tests.dto.v2.V2WindowDto;
import dev.freshslot.tests.support.FreshSlotApi;
import dev.freshslot.tests.support.FreshSlotV2Api;
import dev.freshslot.tests.support.SeedStores;
import dev.freshslot.tests.support.SlotIds;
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
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Executor for decision-tables/fees.csv: PRD 14 — the full R-14a schedule as
 * EXACT strings per type and tier (including DRONE PREMIUM's half-up $5.00 and
 * PICKUP's rendered $0.00 block), surge composing additively and never waived
 * for PREMIUM (R-14b with PRD 10's exact thresholds), menu-priced AUTO_CARE
 * with no tier benefit, tier validation, fees-never-shape-listings discipline
 * (AC-14.6), freeze-at-commitment on both the booking and the hold path,
 * re-quote on successful reschedule only (AC-14.5), and the v1 wire contract
 * staying fee-free forever (AC-14.7).
 */
@Tag("extended")
class FeesIT {

    @ParameterizedTest(name = "[{0}] {1}")
    @CsvFileSource(resources = "/decision-tables/fees.csv", numLinesToSkip = 1)
    void fees(
            // inputs
            String caseId,
            String description,
            String operation,
            SeedStores store,
            String serviceType,
            String serviceCode,
            String tier,
            String setupStarts,
            String startHHmm,
            int clockDaysBefore,
            String clockLocalTime,
            // expected outcomes
            int expectedStatus,
            String expectedErrorCode,
            String expectedBase,
            String expectedSurge,
            String expectedTotal) {

        // Cross-run collision guard: surge arithmetic and freeze read-backs assume
        // U starts at 0 on every window the row touches (target + setup starts).
        LocalDate date = V2Isolation.virginWindowDate(store, serviceType, rowStarts(operation, startHHmm, setupStarts));
        Instant clock = V2TestData.clockDaysBefore(date, clockDaysBefore, clockLocalTime, store.zone());
        String startTime = startHHmm.substring(0, 2) + ":" + startHHmm.substring(2);

        Response response = switch (operation) {
            case "QUOTE" -> {
                book(clock, store, date, serviceType, setupStarts);
                Response listed = FreshSlotV2Api.storeAvailabilityTiered(
                        clock, store.storeId(), date, serviceType, tier, serviceCode);
                if (listed.statusCode() == 200) {
                    assertFees(windowAt(listed, startTime).fees(),
                            expectedBase, expectedSurge, expectedTotal, "availability quote (R-14c)");
                }
                yield listed;
            }

            case "BOOK" -> {
                Response booked = FreshSlotV2Api.reserve(clock,
                        V2Bookings.body(store, date, serviceType, startHHmm, tier, serviceCode));
                if (booked.statusCode() == 201) {
                    assertFees(booked.as(V2ReservationDto.class).fees(),
                            expectedBase, expectedSurge, expectedTotal, "frozen at booking (R-14d)");
                }
                yield booked;
            }

            case "TIER_SHAPE" -> {
                // AC-14.6: tier may only change the fees block, never the offer.
                V2AvailabilityDto standard = FreshSlotV2Api.storeAvailabilityTiered(
                                clock, store.storeId(), date, serviceType, "STANDARD", null)
                        .then().statusCode(200).extract().as(V2AvailabilityDto.class);
                Response premiumResponse = FreshSlotV2Api.storeAvailabilityTiered(
                        clock, store.storeId(), date, serviceType, "PREMIUM", null);
                V2AvailabilityDto premium = premiumResponse.as(V2AvailabilityDto.class);
                assertThat(premium.windows().stream().map(V2WindowDto::windowId).toList())
                        .as("identical windows for both tiers")
                        .isEqualTo(standard.windows().stream().map(V2WindowDto::windowId).toList());
                assertFees(windowOf(standard, startTime).fees(), "2.99", "0.00", "2.99", "STANDARD block");
                assertFees(windowOf(premium, startTime).fees(), "0.00", "0.00", "0.00", "PREMIUM block");
                yield premiumResponse;
            }

            case "FREEZE_BOOKING" -> {
                // AC-14.3/AC-10.6: book at surge $0.00, then load the courier pool.
                Response booked = FreshSlotV2Api.reserve(clock,
                        V2Bookings.body(store, date, serviceType, startHHmm, tier));
                assertThat(booked.statusCode()).isEqualTo(201);
                V2ReservationDto reservation = booked.as(V2ReservationDto.class);
                assertFees(reservation.fees(), expectedBase, expectedSurge, expectedTotal, "at booking");
                book(clock, store, date, serviceType, setupStarts); // U 1 -> 4: tier-1 surge now
                V2ReservationDto reread = FreshSlotV2Api.getReservation(reservation.reservationId())
                        .then().statusCode(200).extract().as(V2ReservationDto.class);
                assertFees(reread.fees(), expectedBase, expectedSurge, expectedTotal,
                        "frozen block unchanged after surge moved");
                Response fresh = FreshSlotV2Api.storeAvailabilityTiered(
                        clock, store.storeId(), date, serviceType, tier, null);
                assertThat(windowAt(fresh, startTime).fees().surgeFee())
                        .as("the fresh quote shows the NEW surge next to the old frozen fee")
                        .isEqualTo("2.00");
                yield booked;
            }

            case "FREEZE_HOLD" -> {
                // AC-14.4: hold at surge $0.00, window reaches tier 1, confirm - still $0.00.
                String holdId = FreshSlotV2Api.mustCreateHold(clock,
                        V2Bookings.body(store, date, serviceType, startHHmm, tier));
                book(clock, store, date, serviceType, setupStarts);
                Response confirmed = FreshSlotV2Api.confirmHold(clock.plusSeconds(300), holdId);
                if (confirmed.statusCode() == 201) {
                    assertFees(confirmed.as(V2ReservationDto.class).fees(),
                            expectedBase, expectedSurge, expectedTotal, "hold-frozen fee survives confirm");
                }
                yield confirmed;
            }

            case "REQUOTE_SUCCESS" -> {
                String reservationId = FreshSlotV2Api.mustReserve(clock,
                        V2Bookings.body(store, date, serviceType, startHHmm, tier));
                book(clock, store, date, serviceType, setupStarts); // target window at tier 1
                String target = WindowIds.windowId(store, date, serviceType, "1400");
                Response moved = FreshSlotV2Api.reschedule(clock, reservationId, target);
                if (moved.statusCode() == 200) {
                    assertFees(moved.as(V2ReservationDto.class).fees(),
                            expectedBase, expectedSurge, expectedTotal,
                            "successful move replaces the frozen block (R-14d)");
                }
                yield moved;
            }

            case "REQUOTE_FAILURE" -> {
                String reservationId = FreshSlotV2Api.mustReserve(clock,
                        V2Bookings.body(store, date, serviceType, startHHmm, tier));
                String crossType = WindowIds.windowId(store, date, "RX_DELIVERY", "1400");
                Response failed = FreshSlotV2Api.reschedule(clock, reservationId, crossType);
                V2ReservationDto preserved = FreshSlotV2Api.getReservation(reservationId)
                        .then().statusCode(200).extract().as(V2ReservationDto.class);
                assertThat(preserved.status()).isEqualTo("CONFIRMED");
                assertFees(preserved.fees(), expectedBase, expectedSurge, expectedTotal,
                        "failed move preserves the original block (R-4b/R-14d)");
                yield failed;
            }

            case "V1_CLEAN" -> {
                // AC-14.7: the pinned v1 schemas admit no fee fields, ever.
                Response slots = FreshSlotApi.listSlots(clock, date, store.zip(), serviceType);
                assertThat(slots.asString()).as("v1 availability carries no fees").doesNotContain("\"fees\"");
                String slotId = SlotIds.slotId(date, store.zip(), serviceType, 14);
                assertThat(FreshSlotApi.capacity(slotId).asString())
                        .as("v1 capacity carries no fees").doesNotContain("\"fees\"");
                String reservationId = FreshSlotApi.mustReserve(
                        clock, slotId, dev.freshslot.tests.support.Ids.uniqueCustomerId(), "STANDARD");
                assertThat(FreshSlotApi.getReservation(reservationId).asString())
                        .as("v1 reservations carry no fees").doesNotContain("\"fees\"");
                yield slots;
            }

            default -> throw new IllegalArgumentException("Unknown operation " + operation);
        };

        assertThat(response.statusCode()).as("HTTP status").isEqualTo(expectedStatus);
        if (expectedErrorCode != null) {
            assertThat(response.as(ErrorDto.class).error().code()).isEqualTo(expectedErrorCode);
        }
    }

    // ---- helpers ----

    /** Every window start whose pool/ledger state the row's numbers depend on. */
    private static String[] rowStarts(String operation, String startHHmm, String setupStarts) {
        java.util.LinkedHashSet<String> starts = new java.util.LinkedHashSet<>();
        starts.add(startHHmm);
        if (setupStarts != null) {
            starts.addAll(List.of(setupStarts.split(";")));
        }
        if ("REQUOTE_SUCCESS".equals(operation)) {
            starts.add("1400");
        }
        return starts.toArray(String[]::new);
    }

    private static void book(
            Instant clock, SeedStores store, LocalDate date, String serviceType, String starts) {
        if (starts != null) {
            for (String start : starts.split(";")) {
                FreshSlotV2Api.mustReserve(clock,
                        V2Bookings.body(store, date, serviceType, start, "STANDARD"));
            }
        }
    }

    private static V2WindowDto windowAt(Response listed, String startTime) {
        return windowOf(listed.as(V2AvailabilityDto.class), startTime);
    }

    private static V2WindowDto windowOf(V2AvailabilityDto availability, String startTime) {
        List<V2WindowDto> matches = availability.windows().stream()
                .filter(window -> startTime.equals(window.startTime()))
                .toList();
        assertThat(matches).as("window starting %s is listed", startTime).hasSize(1);
        return matches.getFirst();
    }

    /** R-14e: fee fields are informational — but EXACT. Strings, not numbers. */
    private static void assertFees(
            FeesDto fees, String base, String surge, String total, String where) {
        assertThat(fees).as("%s: fees block present", where).isNotNull();
        assertThat(fees.baseFee()).as("%s: baseFee", where).isEqualTo(base);
        assertThat(fees.surgeFee()).as("%s: surgeFee", where).isEqualTo(surge);
        assertThat(fees.totalFee()).as("%s: totalFee", where).isEqualTo(total);
        assertThat(fees.currency()).as("%s: currency", where).isEqualTo("USD");
    }
}
