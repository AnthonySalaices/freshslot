package dev.freshslot.tests.v2.waitlist;

import dev.freshslot.tests.dto.ErrorDto;
import dev.freshslot.tests.dto.v2.V2AvailabilityDto;
import dev.freshslot.tests.dto.v2.V2CapacityDto;
import dev.freshslot.tests.dto.v2.V2HoldDto;
import dev.freshslot.tests.dto.v2.V2ReservationDto;
import dev.freshslot.tests.dto.v2.V2WaitlistDto;
import dev.freshslot.tests.dto.v2.V2WindowDto;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Executor for decision-tables/waitlist.csv: PRD 13 — joins allowed only on a
 * FULL window before its cutoff, strict FIFO with renumbering, the depth-10 and
 * one-entry-per-customer limits, the 900 s promotion hold with its inclusive
 * confirm boundary and expiry cascade, entry expiry at the window cutoff, and
 * the core invariant that freed capacity NEVER returns to open sale while the
 * queue is non-empty. v1 types are excluded by design (R-13a).
 *
 * <p>RX rows fill their window with 2 bookings (P = 2 pharmacists bounds the
 * effective capacity). Cascade rows walk expiry with two pinned clocks — the
 * mutation clock and a read clock {@code readOffsetSeconds} later — no sleeps.
 */
@Tag("extended")
class WaitlistIT {

    @ParameterizedTest(name = "[{0}] {1}")
    @CsvFileSource(resources = "/decision-tables/waitlist.csv", numLinesToSkip = 1)
    void waitlist(
            // inputs
            String caseId,
            String description,
            String operation,
            SeedStores store,
            String serviceType,
            String serviceCode,
            String startHHmm,
            int clockDaysBefore,
            String clockLocalTime,
            Integer readOffsetSeconds,
            // expected outcomes
            int expectedStatus,
            String expectedErrorCode) {

        // Cross-run collision guard: FIFO positions and remaining-stays-0 asserts
        // need verifiably untouched windows (MULTI_HOUR spans hours 10 and 11).
        LocalDate date = "MULTI_HOUR".equals(operation)
                ? V2Isolation.virginWindowDate(store, serviceType, "1000", "1100")
                : V2Isolation.virginWindowDate(store, serviceType, startHHmm);
        Instant clock = V2TestData.clockDaysBefore(date, clockDaysBefore, clockLocalTime, store.zone());
        String windowId = WindowIds.windowId(store, date, serviceType, startHHmm);

        Response response = switch (operation) {
            case "JOIN_OPEN" -> FreshSlotV2Api.joinWaitlist(clock, joinBody(store, date, serviceType, startHHmm));

            case "JOIN" -> {
                fillRxWindow(clock, store, date, startHHmm);
                Response joined = FreshSlotV2Api.joinWaitlist(clock, joinBody(store, date, serviceType, startHHmm));
                if (joined.statusCode() == 201) {
                    V2WaitlistDto entry = joined.as(V2WaitlistDto.class);
                    assertThat(entry.waitlistId()).as("entry id shape").matches("wl-[0-9a-f-]{36}");
                    assertThat(entry.status()).isEqualTo("ACTIVE");
                    assertThat(entry.position()).as("1-based FIFO position").isEqualTo(1);
                    assertThat(entry.windowId()).isEqualTo(windowId);
                }
                yield joined;
            }

            case "JOIN_DUP" -> {
                fillRxWindow(clock, store, date, startHHmm);
                Map<String, Object> body = joinBody(store, date, serviceType, startHHmm);
                FreshSlotV2Api.mustJoinWaitlist(clock, body);
                yield FreshSlotV2Api.joinWaitlist(clock, body); // same customerId, same window
            }

            case "PROMOTE_HEAD" -> {
                // AC-13.2: three joiners, one cancellation - the head gets the hold,
                // the others renumber, and nothing is publicly bookable meanwhile.
                List<String> bookings = fillRxWindow(clock, store, date, startHHmm);
                String first = join(clock, store, date, serviceType, startHHmm);
                String second = join(clock, store, date, serviceType, startHHmm);
                String third = join(clock, store, date, serviceType, startHHmm);
                assertThat(entry(clock, second).position()).isEqualTo(2);
                assertThat(entry(clock, third).position()).isEqualTo(3);

                FreshSlotV2Api.cancelAt(clock, bookings.getFirst()).then().statusCode(204);

                V2WaitlistDto head = entry(clock, first);
                assertThat(head.status()).as("head is promoted").isEqualTo("PROMOTED");
                assertThat(head.holdId()).as("promotion hold issued").isNotNull();
                assertThat(head.position()).as("position absent once not ACTIVE").isNull();
                V2HoldDto hold = FreshSlotV2Api.getHold(clock, head.holdId())
                        .then().statusCode(200).extract().as(V2HoldDto.class);
                assertThat(hold.kind()).isEqualTo("PROMOTION");
                assertThat(Instant.parse(hold.expiresAt()))
                        .as("900 s promotion TTL (R-13c)").isEqualTo(clock.plusSeconds(900));
                assertThat(entry(clock, second).position()).as("renumbered").isEqualTo(1);
                assertThat(entry(clock, third).position()).isEqualTo(2);
                assertRemainingZero(clock, store, date, windowId);

                // The promotion converts through the ordinary confirm (AC-13.4).
                Response confirmed = FreshSlotV2Api.confirmHold(clock, head.holdId());
                assertThat(confirmed.as(V2ReservationDto.class).holdId()).isEqualTo(head.holdId());
                yield confirmed;
            }

            case "DEPTH" -> {
                fillRxWindow(clock, store, date, startHHmm);
                for (int i = 0; i < 10; i++) {
                    join(clock, store, date, serviceType, startHHmm);
                }
                yield FreshSlotV2Api.joinWaitlist(clock, joinBody(store, date, serviceType, startHHmm));
            }

            case "V1_JOIN" -> FreshSlotV2Api.joinWaitlist(clock, joinBody(store, date, serviceType, startHHmm));

            case "PROMOTE_CONFIRM_AT" -> {
                List<String> bookings = fillRxWindow(clock, store, date, startHHmm);
                String entryId = join(clock, store, date, serviceType, startHHmm);
                FreshSlotV2Api.cancelAt(clock, bookings.getFirst()).then().statusCode(204);
                String holdId = entry(clock, entryId).holdId();
                Instant confirmClock = clock.plusSeconds(readOffsetSeconds);
                Response confirmed = FreshSlotV2Api.confirmHold(confirmClock, holdId);
                if (confirmed.statusCode() == 201) {
                    V2ReservationDto reservation = confirmed.as(V2ReservationDto.class);
                    assertThat(reservation.holdId()).as("linkage via the hold").isEqualTo(holdId);
                    assertThat(reservation.fees().totalFee())
                            .as("fee frozen at promotion-hold creation (R-13f)").isEqualTo("2.99");
                }
                yield confirmed;
            }

            case "CASCADE" -> {
                List<String> bookings = fillRxWindow(clock, store, date, startHHmm);
                String first = join(clock, store, date, serviceType, startHHmm);
                String second = join(clock, store, date, serviceType, startHHmm);
                FreshSlotV2Api.cancelAt(clock, bookings.getFirst()).then().statusCode(204);
                Instant readClock = clock.plusSeconds(readOffsetSeconds); // 901 s: head's hold expired

                Response headAfter = FreshSlotV2Api.getWaitlistEntry(readClock, first);
                assertThat(headAfter.as(V2WaitlistDto.class).status())
                        .as("unclaimed promotion expires the entry").isEqualTo("EXPIRED");
                V2WaitlistDto next = entry(readClock, second);
                assertThat(next.status()).as("unit cascades to the next entry").isEqualTo("PROMOTED");
                V2HoldDto fresh = FreshSlotV2Api.getHold(readClock, next.holdId())
                        .then().statusCode(200).extract().as(V2HoldDto.class);
                assertThat(fresh.status()).isEqualTo("ACTIVE");
                assertThat(Instant.parse(fresh.expiresAt()))
                        .as("a FRESH 900 s hold from the observation instant (AC-13.3)")
                        .isEqualTo(readClock.plusSeconds(900));
                assertRemainingZero(readClock, store, date, windowId);
                yield headAfter;
            }

            case "UNCLAIMED" -> {
                List<String> bookings = fillRxWindow(clock, store, date, startHHmm);
                String only = join(clock, store, date, serviceType, startHHmm);
                FreshSlotV2Api.cancelAt(clock, bookings.getFirst()).then().statusCode(204);
                assertRemainingZero(clock, store, date, windowId);
                Instant readClock = clock.plusSeconds(readOffsetSeconds);
                Response read = FreshSlotV2Api.getWaitlistEntry(readClock, only);
                assertThat(read.as(V2WaitlistDto.class).status()).isEqualTo("EXPIRED");
                // Queue empty: only now does capacity return to open sale (R-13c).
                assertThat(capacity(readClock, windowId).remaining()).isEqualTo(1);
                assertThat(listedStarts(readClock, store, date))
                        .as("the window lists publicly again").contains(startHHmm.substring(0, 2) + ":00");
                yield read;
            }

            case "CUTOFF_JOIN" -> {
                // RX cutoff for a 14:00 start is 10:00; R-13b joins must be strictly before it.
                fillRxWindow(V2TestData.clockDaysBefore(date, 1, "09:00", store.zone()), store, date, startHHmm);
                yield FreshSlotV2Api.joinWaitlist(clock, joinBody(store, date, serviceType, startHHmm));
            }

            case "CUTOFF_EXPIRES" -> {
                List<String> bookings = fillRxWindow(clock, store, date, startHHmm);
                String entryId = join(clock, store, date, serviceType, startHHmm);
                Instant pastCutoff = V2TestData.clockAt(date, "10:01", store.zone());
                Response read = FreshSlotV2Api.getWaitlistEntry(pastCutoff, entryId);
                assertThat(read.as(V2WaitlistDto.class).status())
                        .as("ACTIVE entries expire at the window cutoff (R-13d)").isEqualTo("EXPIRED");
                FreshSlotV2Api.cancelAt(clock, bookings.getFirst()).then().statusCode(204);
                V2WaitlistDto after = entry(pastCutoff, entryId);
                assertThat(after.status()).as("a post-cutoff cancellation promotes no one").isEqualTo("EXPIRED");
                assertThat(after.holdId()).isNull();
                assertThat(capacity(pastCutoff, windowId).remaining())
                        .as("freed unit goes nowhere but the ledger").isEqualTo(1);
                yield read;
            }

            case "LEAVE" -> {
                List<String> bookings = fillRxWindow(clock, store, date, startHHmm);
                String first = join(clock, store, date, serviceType, startHHmm);
                String second = join(clock, store, date, serviceType, startHHmm);
                FreshSlotV2Api.leaveWaitlist(clock, first).then().statusCode(204);
                assertThat(entry(clock, second).position()).as("queue compacts (R-13e)").isEqualTo(1);
                FreshSlotV2Api.cancelAt(clock, bookings.getFirst()).then().statusCode(204);
                assertThat(entry(clock, first).status())
                        .as("a departed head never receives a promotion").isEqualTo("CANCELLED");
                assertThat(entry(clock, second).status()).isEqualTo("PROMOTED");
                yield FreshSlotV2Api.leaveWaitlist(clock, first); // repeat delete: idempotent
            }

            case "GET_UNKNOWN" -> FreshSlotV2Api.getWaitlistEntry(
                    clock, "wl-00000000-0000-0000-0000-000000000000");

            case "MULTI_HOUR" -> {
                // AC-13.8: BRAKE_SERVICE needs hours 10 AND 11. Load both to BAY P = 3
                // so one cancellation frees only half the span.
                FreshSlotV2Api.mustReserve(clock, V2Bookings.body(store, date, serviceType, "1000", "STANDARD", "BRAKE_SERVICE"));
                FreshSlotV2Api.mustReserve(clock, V2Bookings.body(store, date, serviceType, "1000", "STANDARD", "BRAKE_SERVICE"));
                String oil10 = FreshSlotV2Api.mustReserve(clock, V2Bookings.body(store, date, serviceType, "1000", "STANDARD", "OIL_CHANGE"));
                String oil11 = FreshSlotV2Api.mustReserve(clock, V2Bookings.body(store, date, serviceType, "1100", "STANDARD", "OIL_CHANGE"));

                Map<String, Object> body = V2Bookings.body(store, date, serviceType, startHHmm, "STANDARD", serviceCode);
                String entryId = FreshSlotV2Api.mustJoinWaitlist(clock, body);

                FreshSlotV2Api.cancelAt(clock, oil10).then().statusCode(204);
                assertThat(entry(clock, entryId).status())
                        .as("freeing one of two needed hours promotes nobody").isEqualTo("ACTIVE");
                assertThat(capacity(clock, WindowIds.windowId(store, date, serviceType, "1000")).remaining())
                        .as("the freed hour stays open per hour (R-13c)").isEqualTo(1);

                FreshSlotV2Api.cancelAt(clock, oil11).then().statusCode(204);
                Response promoted = FreshSlotV2Api.getWaitlistEntry(clock, entryId);
                assertThat(promoted.as(V2WaitlistDto.class).status())
                        .as("freeing the second hour fires the promotion").isEqualTo("PROMOTED");
                // Both hours committed atomically to the promotion hold.
                assertThat(capacity(clock, WindowIds.windowId(store, date, serviceType, "1000")).remaining()).isZero();
                assertThat(capacity(clock, WindowIds.windowId(store, date, serviceType, "1100")).remaining()).isZero();
                yield promoted;
            }

            default -> throw new IllegalArgumentException("Unknown operation " + operation);
        };

        assertThat(response.statusCode()).as("HTTP status").isEqualTo(expectedStatus);
        if (expectedErrorCode != null) {
            assertThat(response.as(ErrorDto.class).error().code()).isEqualTo(expectedErrorCode);
        }
    }

    // ---- helpers ----

    private static Map<String, Object> joinBody(
            SeedStores store, LocalDate date, String serviceType, String startHHmm) {
        return V2Bookings.body(store, date, serviceType, startHHmm, "STANDARD");
    }

    /** Fills an RX window to remaining 0 (PHARMACIST P = 2 bounds it). */
    private static List<String> fillRxWindow(
            Instant clock, SeedStores store, LocalDate date, String startHHmm) {
        List<String> reservationIds = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            reservationIds.add(FreshSlotV2Api.mustReserve(clock,
                    V2Bookings.body(store, date, "RX_DELIVERY", startHHmm, "STANDARD")));
        }
        return reservationIds;
    }

    private static String join(
            Instant clock, SeedStores store, LocalDate date, String serviceType, String startHHmm) {
        return FreshSlotV2Api.mustJoinWaitlist(clock, joinBody(store, date, serviceType, startHHmm));
    }

    private static V2WaitlistDto entry(Instant clock, String waitlistId) {
        return FreshSlotV2Api.getWaitlistEntry(clock, waitlistId)
                .then().statusCode(200).extract().as(V2WaitlistDto.class);
    }

    private static V2CapacityDto capacity(Instant clock, String windowId) {
        return FreshSlotV2Api.capacity(clock, windowId)
                .then().statusCode(200).extract().as(V2CapacityDto.class);
    }

    /** R-13c's heart: to everyone else the freed unit simply does not exist. */
    private static void assertRemainingZero(
            Instant clock, SeedStores store, LocalDate date, String windowId) {
        assertThat(capacity(clock, windowId).remaining())
                .as("remaining stays 0 while the queue holds the unit").isZero();
        assertThat(listedStarts(clock, store, date))
                .as("a full waitlisted window stays omitted from listings (R-13g)")
                .doesNotContain(windowId.substring(windowId.length() - 4, windowId.length() - 2) + ":00");
    }

    private static List<String> listedStarts(Instant clock, SeedStores store, LocalDate date) {
        return FreshSlotV2Api.storeAvailability(clock, store.storeId(), date, "RX_DELIVERY")
                .then().statusCode(200).extract().as(V2AvailabilityDto.class)
                .windows().stream().map(V2WindowDto::startTime).toList();
    }
}
