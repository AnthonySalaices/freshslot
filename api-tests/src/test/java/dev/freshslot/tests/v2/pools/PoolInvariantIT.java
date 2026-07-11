package dev.freshslot.tests.v2.pools;

import dev.freshslot.tests.dto.v2.V2PoolsDto;
import dev.freshslot.tests.support.FreshSlotV2Api;
import dev.freshslot.tests.support.SeedStores;
import dev.freshslot.tests.support.V2Bookings;
import dev.freshslot.tests.support.V2TestData;
import io.restassured.response.Response;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Tag;
import net.jqwik.api.constraints.IntRange;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Property-based invariant for PRD 7: <b>pool commitment is never exceeded and
 * releases restore exactly</b>. Whatever mix of turnaround-coupled bookings a
 * drone or courier pool receives, no hour's {@code committedByHour} passes the
 * pool size, {@code availableByHour} stays its exact complement (R-7j), every
 * loser gets a clean 409 — and cancelling everything returns every hour to
 * zero, with repeat cancels freeing nothing further (AC-7.5/AC-7.10).
 *
 * <p>Each try owns a verifiably untouched (store, date), drawn against the
 * long-lived app, so the arithmetic is exact under the suite's parallelism.
 */
@Tag("extended")
class PoolInvariantIT {

    @Property(tries = 15)
    void poolCommitmentNeverExceedsSizeAndReleasesRestoreExactly(
            @ForAll @IntRange(min = 1, max = 7) int attempts,
            @ForAll boolean drone) {

        SeedStores store = drone ? SeedStores.STORE_0202 : SeedStores.STORE_0785;
        String serviceType = drone ? "DRONE_DELIVERY" : "ON_DEMAND";
        String poolType = drone ? "DRONE" : "COURIER";
        int poolSize = drone ? 3 : 6;
        String[] starts = drone
                ? new String[] {"1000", "1100", "1400"}
                : new String[] {"0800", "1000", "1200"};

        LocalDate date = virginPoolDate(store, serviceType, poolType);
        Instant clock = V2Bookings.defaultClock(store, date, serviceType);

        List<String> accepted = new ArrayList<>();
        for (int i = 0; i < attempts; i++) {
            Response response = FreshSlotV2Api.reserve(clock,
                    V2Bookings.body(store, date, serviceType, starts[i % starts.length], "STANDARD"));
            assertThat(response.statusCode())
                    .as("every attempt either books or gets a clean 409").isIn(201, 409);
            if (response.statusCode() == 201) {
                accepted.add(response.jsonPath().getString("reservationId"));
            }
        }

        V2PoolsDto.Pool loaded = pool(clock, store, date, poolType);
        for (Map.Entry<String, Integer> hour : loaded.committedByHour().entrySet()) {
            assertThat(hour.getValue())
                    .as("hour %s: committed never exceeds the pool size", hour.getKey())
                    .isBetween(0, poolSize);
            assertThat(loaded.availableByHour().get(hour.getKey()))
                    .as("hour %s: available is the exact complement (R-7j)", hour.getKey())
                    .isEqualTo(poolSize - hour.getValue());
        }

        for (String reservationId : accepted) {
            FreshSlotV2Api.cancelAt(clock, reservationId).then().statusCode(204);
        }
        assertAllHoursZero(clock, store, date, poolType);

        if (!accepted.isEmpty()) {
            // Repeat cancel: an idempotent no-op that frees nothing further.
            FreshSlotV2Api.cancelAt(clock, accepted.getFirst()).then().statusCode(204);
            assertAllHoursZero(clock, store, date, poolType);
        }
    }

    // ---- helpers ----

    /** A unique date whose target pool has NO commitments in any hour. */
    private static LocalDate virginPoolDate(SeedStores store, String serviceType, String poolType) {
        for (int attempt = 0; attempt < 25; attempt++) {
            LocalDate date = V2TestData.uniqueDate();
            Instant clock = V2Bookings.defaultClock(store, date, serviceType);
            V2PoolsDto.Pool candidate = pool(clock, store, date, poolType);
            if (candidate.committedByHour().values().stream().allMatch(committed -> committed == 0)) {
                return date;
            }
        }
        throw new AssertionError("no virgin pool date for " + store + "/" + poolType);
    }

    private static V2PoolsDto.Pool pool(
            Instant clock, SeedStores store, LocalDate date, String poolType) {
        V2PoolsDto pools = FreshSlotV2Api.pools(clock, store.storeId(), date)
                .then().statusCode(200).extract().as(V2PoolsDto.class);
        return V2PoolsDto.Pool.named(pools.pools(), poolType);
    }

    private static void assertAllHoursZero(
            Instant clock, SeedStores store, LocalDate date, String poolType) {
        assertThat(pool(clock, store, date, poolType).committedByHour().values())
                .as("release restores every committed unit-hour exactly (AC-7.5)")
                .allMatch(committed -> committed == 0);
    }
}
