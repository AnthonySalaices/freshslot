package dev.freshslot.tests.cutoffrules;

import dev.freshslot.tests.dto.ErrorDto;
import dev.freshslot.tests.support.FreshSlotApi;
import dev.freshslot.tests.support.Ids;
import dev.freshslot.tests.support.SlotIds;
import dev.freshslot.tests.support.TestClocks;
import io.restassured.response.Response;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Tag;
import net.jqwik.api.constraints.IntRange;

import java.time.Instant;
import java.time.LocalTime;
import java.time.ZonedDateTime;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Property-based invariant: <b>the cutoff is always enforced, in every timezone</b>.
 * For any region, service type, and lead time, a booking succeeds if and only if
 * it is placed at or before (slot start − cutoff) <em>in the slot's local zone</em>.
 * The expected verdict is computed independently here, from the slot's own
 * timezone — any UTC-naive shortcut in the implementation shows up as a
 * counterexample in some region.
 */
@Tag("regression")
class CutoffInvariantIT {

    private static final int SLOT_HOUR = 12;

    @Property(tries = 25)
    void cutoffIsEnforcedInEveryTimezone(
            @ForAll Ids.ZipRegion region,
            @ForAll boolean delivery,
            @ForAll @IntRange(min = 0, max = 240) int minutesBeforeStart) {

        String serviceType = delivery ? "DELIVERY" : "PICKUP";
        int cutoffMinutes = delivery ? 120 : 60;
        String zip = Ids.uniqueZip(region);
        String slotId = SlotIds.slotId(TestClocks.NEAR_DATE, zip, serviceType, SLOT_HOUR);

        ZonedDateTime slotStart = ZonedDateTime.of(
                TestClocks.NEAR_DATE, LocalTime.of(SLOT_HOUR, 0), region.zone());
        Instant requestClock = slotStart.minusMinutes(minutesBeforeStart).toInstant();

        Response response = FreshSlotApi.reserve(
                requestClock, slotId, Ids.uniqueCustomerId(), "STANDARD");

        boolean shouldBeAccepted = minutesBeforeStart >= cutoffMinutes;
        if (shouldBeAccepted) {
            assertThat(response.statusCode())
                    .as("%s min lead in %s must be accepted (cutoff %s min)",
                            minutesBeforeStart, region, cutoffMinutes)
                    .isEqualTo(201);
        } else {
            assertThat(response.statusCode())
                    .as("%s min lead in %s must be rejected (cutoff %s min)",
                            minutesBeforeStart, region, cutoffMinutes)
                    .isEqualTo(422);
            assertThat(response.as(ErrorDto.class).error().code()).isEqualTo("CUTOFF_PASSED");
        }
    }
}
