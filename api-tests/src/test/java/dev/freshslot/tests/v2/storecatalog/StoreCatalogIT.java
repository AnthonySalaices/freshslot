package dev.freshslot.tests.v2.storecatalog;

import dev.freshslot.tests.dto.ErrorDto;
import dev.freshslot.tests.dto.v2.V2AvailabilityDto;
import dev.freshslot.tests.dto.v2.V2StoreDto;
import dev.freshslot.tests.support.FreshSlotApi;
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

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Executor for decision-tables/store-catalog.csv: PRD 6 store resolution
 * (zip+type → store, OUT_OF_AREA, SERVICE_NOT_OFFERED, STORE_NOT_FOUND), store
 * hours shaping the v2 window grid (Sunday starts, the 2026-12-24 reduced-hours
 * override, store-0850's 2026-09-07 closure vs the global blackout flags), and
 * the v1 firewall (every new type name plus the literal DRONE stays a 400 on v1,
 * AVAIL-009 generalized). Dynamic-date rows own a unique future date; fixed-date
 * rows are the seeded fixtures and stay read-only or expected rejections.
 */
@Tag("extended")
class StoreCatalogIT {

    @ParameterizedTest(name = "[{0}] {1}")
    @CsvFileSource(resources = "/decision-tables/store-catalog.csv", numLinesToSkip = 1)
    void storeCatalog(
            // inputs
            String caseId,
            String description,
            String operation,
            SeedStores store,
            String targetStoreId,
            String zip,
            String serviceType,
            String dateSpec,
            Integer clockDaysBefore,
            String clockLocalTime,
            String startHHmm,
            // expected outcomes
            int expectedStatus,
            String expectedErrorCode,
            String expectedStoreId,
            String expectedTimezone,
            Integer expectedWindowCount,
            String expectedFirstStart,
            String expectedLastStart,
            Boolean expectedBlackout,
            Boolean expectedStoreClosed) {

        // Cross-run guard: draw a day this long-lived app has never dented here.
        LocalDate date = store == null
                ? null
                : V2Isolation.virginDayDate(store, serviceType, dateSpec, V2Isolation.grid(8, 20));
        Instant clock = clockDaysBefore == null ? null
                : V2TestData.clockDaysBefore(date, clockDaysBefore, clockLocalTime, store.zone());

        Response response = switch (operation) {
            case "RESOLVE" -> FreshSlotV2Api.resolve(zip, serviceType);
            case "STORE_GET" -> FreshSlotV2Api.getStore(targetStoreId);
            case "LIST" -> FreshSlotV2Api.storeAvailability(clock, store.storeId(), date, serviceType);
            case "LIST_ZIP" -> FreshSlotV2Api.zipAvailability(clock, zip, date, serviceType);
            case "BOOK" -> FreshSlotV2Api.reserve(clock,
                    V2Bookings.body(store, date, serviceType, startHHmm, "STANDARD"));
            case "V1_SLOTS" -> FreshSlotApi.listSlots(clock, date, zip, serviceType);
            default -> throw new IllegalArgumentException("Unknown operation " + operation);
        };

        assertThat(response.statusCode()).as("HTTP status").isEqualTo(expectedStatus);
        if (expectedErrorCode != null) {
            assertThat(response.as(ErrorDto.class).error().code()).isEqualTo(expectedErrorCode);
            return;
        }

        switch (operation) {
            case "RESOLVE", "STORE_GET" -> {
                V2StoreDto body = response.as(V2StoreDto.class);
                if (expectedStoreId != null) {
                    assertThat(body.storeId()).isEqualTo(expectedStoreId);
                }
                if (expectedTimezone != null) {
                    assertThat(body.timezone()).isEqualTo(expectedTimezone);
                }
            }
            case "LIST", "LIST_ZIP" -> {
                V2AvailabilityDto body = response.as(V2AvailabilityDto.class);
                if (expectedStoreId != null) {
                    assertThat(body.storeId()).as("resolved store").isEqualTo(expectedStoreId);
                }
                if (expectedBlackout != null) {
                    assertThat(body.blackout()).as("blackout flag").isEqualTo(expectedBlackout);
                }
                if (expectedStoreClosed != null) {
                    assertThat(body.storeClosed()).as("storeClosed flag").isEqualTo(expectedStoreClosed);
                }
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
            }
            default -> {
                // BOOK success rows don't occur in this table; V1_SLOTS rows always expect 400.
            }
        }
    }
}
