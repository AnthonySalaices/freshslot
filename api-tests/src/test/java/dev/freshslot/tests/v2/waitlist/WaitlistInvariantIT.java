package dev.freshslot.tests.v2.waitlist;

import dev.freshslot.tests.dto.v2.V2CapacityDto;
import dev.freshslot.tests.dto.v2.V2WaitlistDto;
import dev.freshslot.tests.support.FreshSlotV2Api;
import dev.freshslot.tests.support.SeedStores;
import dev.freshslot.tests.support.V2Bookings;
import dev.freshslot.tests.support.V2Isolation;
import dev.freshslot.tests.support.WindowIds;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Tag;
import net.jqwik.api.constraints.IntRange;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Property-based invariant for PRD 13's core promise: under any random
 * fill/join/cancel mix, <b>freed capacity never reaches the open market while
 * the queue is non-empty</b> — each freed unit lands on the FIFO head as a
 * promotion hold, `remaining` reads 0 to everyone else, positions renumber in
 * strict join order, and only a drained queue lets `remaining` rise (R-13c).
 */
@Tag("extended")
class WaitlistInvariantIT {

    @Property(tries = 15)
    void freedCapacityNeverReachesOpenSaleWhileTheQueueIsNonEmpty(
            @ForAll @IntRange(min = 1, max = 5) int joiners,
            @ForAll @IntRange(min = 1, max = 2) int cancels) {

        SeedStores store = SeedStores.STORE_0101;
        String serviceType = "RX_DELIVERY";
        LocalDate date = V2Isolation.virginWindowDate(store, serviceType, "1400");
        Instant clock = V2Bookings.defaultClock(store, date, serviceType);
        String windowId = WindowIds.windowId(store, date, serviceType, "1400");

        // Fill the window (effective capacity 2 = min(C 3, P 2)).
        List<String> bookings = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            bookings.add(FreshSlotV2Api.mustReserve(clock,
                    V2Bookings.body(store, date, serviceType, "1400", "STANDARD")));
        }

        List<String> queue = new ArrayList<>();
        for (int i = 0; i < joiners; i++) {
            queue.add(FreshSlotV2Api.mustJoinWaitlist(clock,
                    V2Bookings.body(store, date, serviceType, "1400", "STANDARD")));
        }

        for (int cancelled = 1; cancelled <= cancels; cancelled++) {
            FreshSlotV2Api.cancelAt(clock, bookings.get(cancelled - 1)).then().statusCode(204);
            int promoted = Math.min(cancelled, joiners);
            int stillQueued = joiners - promoted;

            V2CapacityDto capacity = FreshSlotV2Api.capacity(clock, windowId)
                    .then().statusCode(200).extract().as(V2CapacityDto.class);
            int expectedRemaining = stillQueued > 0 || cancelled <= joiners
                    ? 0                     // every freed unit is committed to the queue
                    : cancelled - joiners;  // the queue drained; the surplus goes public
            assertThat(capacity.remaining())
                    .as("after cancel %d (%d promoted, %d queued): open-market remaining",
                            cancelled, promoted, stillQueued)
                    .isEqualTo(expectedRemaining);

            // FIFO discipline: the first `promoted` entries hold the units, in join
            // order; the survivors renumber 1..n in join order, no reordering ever.
            for (int i = 0; i < queue.size(); i++) {
                V2WaitlistDto entry = FreshSlotV2Api.getWaitlistEntry(clock, queue.get(i))
                        .then().statusCode(200).extract().as(V2WaitlistDto.class);
                if (i < promoted) {
                    assertThat(entry.status()).as("joiner %d after %d cancels", i + 1, cancelled)
                            .isEqualTo("PROMOTED");
                    assertThat(entry.holdId()).isNotNull();
                } else {
                    assertThat(entry.status()).isEqualTo("ACTIVE");
                    assertThat(entry.position())
                            .as("joiner %d keeps strict FIFO position", i + 1)
                            .isEqualTo(i - promoted + 1);
                }
            }
        }
    }
}
