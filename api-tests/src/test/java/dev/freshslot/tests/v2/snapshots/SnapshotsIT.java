package dev.freshslot.tests.v2.snapshots;

import dev.freshslot.tests.dto.ErrorDto;
import dev.freshslot.tests.dto.v2.V2CapacityDto;
import dev.freshslot.tests.dto.v2.V2SnapshotDto;
import dev.freshslot.tests.dto.v2.V2SnapshotListDto;
import dev.freshslot.tests.support.FreshSlotV2Api;
import dev.freshslot.tests.support.SeedStores;
import dev.freshslot.tests.support.V2Bookings;
import dev.freshslot.tests.support.V2Isolation;
import dev.freshslot.tests.support.V2TestData;
import dev.freshslot.tests.support.WindowIds;
import io.restassured.response.Response;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvFileSource;

import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * PRD 15 — capacity snapshots. The decision table covers per-request document
 * behavior (shape, live-read accuracy, holds/queues visibility, RX privacy by
 * schema, immutability, no-cutoff-filtering, validation); the lifecycle tests
 * cover the counter machinery: the exactly-25 mutation threshold, manual
 * counter reset, reschedule counting once per affected (store, date), and
 * retention 20 with never-renumbered seqs.
 *
 * <p>Every scenario owns a unique (store, date): the mutation counter and seq
 * ledger are per (store, date), so unique dates make the arithmetic exact even
 * though the app under test is long-lived (dev traffic only ever touched other
 * dates).
 */
@Tag("extended")
class SnapshotsIT {

    private static final DateTimeFormatter BASIC = DateTimeFormatter.BASIC_ISO_DATE;

    @ParameterizedTest(name = "[{0}] {1}")
    @CsvFileSource(resources = "/decision-tables/snapshots.csv", numLinesToSkip = 1)
    void snapshots(
            // inputs
            String caseId,
            String description,
            String operation,
            SeedStores store,
            // expected outcomes
            int expectedStatus,
            String expectedErrorCode) {

        // Cross-run collision guard: seq arithmetic and exact counts need a date
        // with an empty snapshot ledger and an untouched RX 14:00 window.
        LocalDate date = V2Isolation.virginSnapshotDate(store);
        Instant clock = V2TestData.clockDaysBefore(date, 2, "09:00", store.zone());
        String storeId4 = store.storeId().substring("store-".length());

        Response response = switch (operation) {
            case "SHAPE" -> {
                Response created = FreshSlotV2Api.createSnapshot(clock, store.storeId(), date.toString());
                if (created.statusCode() == 201) {
                    V2SnapshotDto snapshot = created.as(V2SnapshotDto.class);
                    assertThat(snapshot.snapshotId())
                            .as("snap-<storeId4>-<yyyyMMdd>-<seq> (R-15a)")
                            .isEqualTo("snap-%s-%s-1".formatted(storeId4, BASIC.format(date)));
                    assertThat(snapshot.seq()).isEqualTo(1);
                    assertThat(snapshot.trigger()).isEqualTo("ON_DEMAND_REQUEST");
                    assertThat(Instant.parse(snapshot.takenAt()))
                            .as("takenAt is the request clock").isEqualTo(clock);
                    assertThat(snapshot.windows())
                            .extracting(V2SnapshotDto.Window::serviceType)
                            .as("every capability the store offers, incl. the v1 pair")
                            .contains("DELIVERY", "PICKUP", "DRONE_DELIVERY",
                                    "RX_DELIVERY", "ON_DEMAND", "AUTO_CARE");
                    assertThat(snapshot.pools())
                            .extracting(V2SnapshotDto.Pool::poolType)
                            .as("per pool incl. DRIVER (R-7b)")
                            .contains("DRONE", "PHARMACIST", "COURIER", "BAY", "DRIVER");
                    // v1-pair rows carry ledger semantics: limitingFactor CAPACITY|NONE, depth 0.
                    V2SnapshotDto.Window delivery = snapshot.windows().stream()
                            .filter(w -> "DELIVERY".equals(w.serviceType())).findFirst().orElseThrow();
                    assertThat(delivery.limitingFactor()).isIn("CAPACITY", "NONE");
                    assertThat(delivery.waitlistDepth()).isZero();
                }
                yield created;
            }

            case "ACCURACY" -> {
                // AC-15.1: one booking + one hold, then snapshot == live capacity read.
                String windowId = WindowIds.windowId(store, date, "RX_DELIVERY", "1400");
                FreshSlotV2Api.mustReserve(clock, V2Bookings.body(store, date, "RX_DELIVERY", "1400", "STANDARD"));
                FreshSlotV2Api.mustCreateHold(clock, V2Bookings.body(store, date, "RX_DELIVERY", "1400", "STANDARD"));
                V2CapacityDto live = FreshSlotV2Api.capacity(clock, windowId)
                        .then().statusCode(200).extract().as(V2CapacityDto.class);
                Response created = FreshSlotV2Api.createSnapshot(clock, store.storeId(), date.toString());
                V2SnapshotDto.Window row = created.as(V2SnapshotDto.class).window(windowId);
                assertThat(row.capacity()).isEqualTo(live.capacity());
                assertThat(row.booked()).as("booked incl. the unexpired hold (R-12d)").isEqualTo(live.booked());
                assertThat(row.activeHolds()).isEqualTo(live.activeHolds());
                assertThat(row.remaining()).isEqualTo(live.remaining());
                assertThat(row.limitingFactor()).isEqualTo(live.limitingFactor());
                yield created;
            }

            case "HOLDS_QUEUES" -> {
                // AC-15.7: a hold + a full window + two queued customers, all visible.
                String windowId = WindowIds.windowId(store, date, "RX_DELIVERY", "1400");
                FreshSlotV2Api.mustReserve(clock, V2Bookings.body(store, date, "RX_DELIVERY", "1400", "STANDARD"));
                FreshSlotV2Api.mustCreateHold(clock, V2Bookings.body(store, date, "RX_DELIVERY", "1400", "STANDARD"));
                FreshSlotV2Api.mustJoinWaitlist(clock, V2Bookings.body(store, date, "RX_DELIVERY", "1400", "STANDARD"));
                FreshSlotV2Api.mustJoinWaitlist(clock, V2Bookings.body(store, date, "RX_DELIVERY", "1400", "STANDARD"));
                Response created = FreshSlotV2Api.createSnapshot(clock, store.storeId(), date.toString());
                V2SnapshotDto.Window row = created.as(V2SnapshotDto.class).window(windowId);
                assertThat(row.booked()).as("booking + hold").isEqualTo(2);
                assertThat(row.activeHolds()).isEqualTo(1);
                assertThat(row.remaining()).isZero();
                assertThat(row.waitlistDepth()).as("queue depth (R-13g)").isEqualTo(2);
                yield created;
            }

            case "RX_PRIVACY" -> {
                // AC-15.8, programmatically: the known identifiers appear NOWHERE in
                // the document, and no id-bearing field name exists on any row.
                var body = V2Bookings.body(store, date, "RX_DELIVERY", "1400", "STANDARD");
                String customerId = (String) body.get("customerId");
                String rxRef = (String) body.get("rxRef");
                Response booked = FreshSlotV2Api.reserve(clock, body);
                assertThat(booked.statusCode()).isEqualTo(201);
                String reservationId = booked.jsonPath().getString("reservationId");
                Response created = FreshSlotV2Api.createSnapshot(clock, store.storeId(), date.toString());
                String document = created.asString();
                assertThat(document).doesNotContain(customerId);
                assertThat(document).doesNotContain(rxRef);
                assertThat(document).doesNotContain(reservationId);
                assertThat(document).doesNotContain("\"customerId\"");
                assertThat(document).doesNotContain("\"rxRef\"");
                assertThat(document).doesNotContain("\"reservationId\"");
                yield created;
            }

            case "UNKNOWN_SNAPSHOT" -> FreshSlotV2Api.getSnapshot(clock, store.storeId(),
                    "snap-%s-%s-999".formatted(storeId4, BASIC.format(date)));

            case "BAD_DATE" -> FreshSlotV2Api.createSnapshot(clock, store.storeId(), "2027-13-45");

            case "UNKNOWN_STORE" -> FreshSlotV2Api.createSnapshot(clock, "store-9999", date.toString());

            case "IMMUTABLE" -> {
                // AC-15.5: fetched before and after a later booking, byte-identical.
                FreshSlotV2Api.createSnapshot(clock, store.storeId(), date.toString())
                        .then().statusCode(201);
                String snapshotId = "snap-%s-%s-1".formatted(storeId4, BASIC.format(date));
                String before = FreshSlotV2Api.getSnapshot(clock, store.storeId(), snapshotId)
                        .then().statusCode(200).extract().asString();
                FreshSlotV2Api.mustReserve(clock, V2Bookings.body(store, date, "RX_DELIVERY", "1400", "STANDARD"));
                assertThat(FreshSlotV2Api.getSnapshot(clock, store.storeId(), snapshotId).asString())
                        .as("stored verbatim, served byte-identical (R-15e)").isEqualTo(before);
                Response second = FreshSlotV2Api.createSnapshot(clock, store.storeId(), date.toString());
                assertThat(second.as(V2SnapshotDto.class)
                        .window(WindowIds.windowId(store, date, "RX_DELIVERY", "1400")).booked())
                        .as("only NEW snapshots see the new state").isEqualTo(1);
                yield second;
            }

            case "PAST_CUTOFF" -> {
                // R-15a: snapshots record state, not sellability. Book pre-cutoff,
                // snapshot post-cutoff (RX cutoff for 14:00 is 10:00 same-day).
                FreshSlotV2Api.mustReserve(clock, V2Bookings.body(store, date, "RX_DELIVERY", "1400", "STANDARD"));
                Instant pastCutoff = V2TestData.clockAt(date, "11:00", store.zone());
                Response created = FreshSlotV2Api.createSnapshot(pastCutoff, store.storeId(), date.toString());
                V2SnapshotDto.Window row = created.as(V2SnapshotDto.class)
                        .window(WindowIds.windowId(store, date, "RX_DELIVERY", "1400"));
                assertThat(row.booked()).as("real counts, no cutoff filtering").isEqualTo(1);
                yield created;
            }

            case "LISTING" -> {
                FreshSlotV2Api.createSnapshot(clock, store.storeId(), date.toString()).then().statusCode(201);
                FreshSlotV2Api.createSnapshot(clock.plusSeconds(60), store.storeId(), date.toString())
                        .then().statusCode(201);
                Response listed = FreshSlotV2Api.listSnapshots(clock.plusSeconds(120), store.storeId(), date);
                List<V2SnapshotListDto.Entry> entries = listed.as(V2SnapshotListDto.class).snapshots();
                assertThat(entries).extracting(V2SnapshotListDto.Entry::seq)
                        .as("seq ascending (R-15c)").containsExactly(1, 2);
                assertThat(entries).allSatisfy(entry -> {
                    assertThat(entry.snapshotId()).endsWith("-" + entry.seq());
                    assertThat(entry.trigger()).isEqualTo("ON_DEMAND_REQUEST");
                });
                yield listed;
            }

            default -> throw new IllegalArgumentException("Unknown operation " + operation);
        };

        assertThat(response.statusCode()).as("HTTP status").isEqualTo(expectedStatus);
        if (expectedErrorCode != null) {
            assertThat(response.as(ErrorDto.class).error().code()).isEqualTo(expectedErrorCode);
        }
    }

    // ---- lifecycle: the mutation counter and retention machinery ----

    /**
     * AC-15.2: with a reset (virgin) counter, 24 counted mutations produce no
     * snapshot; the 25th produces exactly one, trigger MUTATION_THRESHOLD.
     * Booking/cancel pairs on one RX window are 2 counted mutations each.
     */
    @Test
    void thresholdFiresAtExactlyTwentyFiveMutations() {
        SeedStores store = SeedStores.STORE_0460;
        LocalDate date = V2Isolation.virginSnapshotDate(store);
        Instant clock = V2TestData.clockDaysBefore(date, 2, "09:00", store.zone());

        // The (store, date) counter itself is not readable; a manual snapshot
        // pins it to a known 0 (AC-15.3) before the exact count begins.
        FreshSlotV2Api.createSnapshot(clock, store.storeId(), date.toString()).then().statusCode(201);

        mutate(clock, store, date, 24);
        assertThat(autoSnapshots(clock, store, date))
                .as("the 24th mutation produces no snapshot").isEmpty();

        mutate(clock, store, date, 1);
        List<V2SnapshotListDto.Entry> fired = autoSnapshots(clock, store, date);
        assertThat(fired).as("the 25th produces exactly one").hasSize(1);
        assertThat(fired.getFirst().trigger()).isEqualTo("MUTATION_THRESHOLD");

        // The counter reset: 24 further mutations stay quiet (25 more are needed).
        mutate(clock, store, date, 24);
        assertThat(autoSnapshots(clock, store, date)).hasSize(1);
    }

    /**
     * AC-15.3: an on-demand snapshot at counter 24 resets it — the next
     * mutation is 1 of 25, not 25 of 25.
     */
    @Test
    void manualSnapshotResetsTheMutationCounter() {
        SeedStores store = SeedStores.STORE_0101;
        LocalDate date = V2Isolation.virginSnapshotDate(store);
        Instant clock = V2TestData.clockDaysBefore(date, 2, "09:00", store.zone());

        FreshSlotV2Api.createSnapshot(clock, store.storeId(), date.toString())
                .then().statusCode(201); // pin the counter to 0 first
        mutate(clock, store, date, 24);
        FreshSlotV2Api.createSnapshot(clock, store.storeId(), date.toString()).then().statusCode(201);

        mutate(clock, store, date, 24);
        assertThat(autoSnapshots(clock, store, date))
                .as("mutations 1..24 after the manual reset fire nothing").isEmpty();
        mutate(clock, store, date, 1);
        assertThat(autoSnapshots(clock, store, date))
                .as("mutation 25 after the reset fires").hasSize(1);
    }

    /**
     * AC-15.6: a v2 reschedule across two dates increments BOTH dates'
     * counters by exactly 1 — proven by parking both at 24 and watching each
     * cross its threshold on the single move.
     */
    @Test
    void rescheduleCountsOnceOnEachAffectedDate() {
        SeedStores store = SeedStores.STORE_0850;
        LocalDate source = V2Isolation.virginSnapshotDate(store);
        LocalDate target = V2Isolation.virginSnapshotDate(store);
        Instant clock = V2TestData.clockDaysBefore(source, 2, "09:00", store.zone());

        // Pin both counters to a known 0 before the exact counting begins.
        FreshSlotV2Api.createSnapshot(clock, store.storeId(), source.toString()).then().statusCode(201);
        FreshSlotV2Api.createSnapshot(clock, store.storeId(), target.toString()).then().statusCode(201);

        // Source: the reservation itself (1) + 23 more = counter 24.
        String reservationId = FreshSlotV2Api.mustReserve(clock,
                V2Bookings.body(store, source, "RX_DELIVERY", "1400", "STANDARD"));
        mutate(clock, store, source, 23);
        // Target: 24 counted mutations. Its own clock keeps horizon rules happy.
        Instant targetClock = V2TestData.clockDaysBefore(target, 2, "09:00", store.zone());
        mutate(targetClock, store, target, 24);
        assertThat(autoSnapshots(clock, store, source)).isEmpty();
        assertThat(autoSnapshots(targetClock, store, target)).isEmpty();

        // One move: source may not be past its horizon at the target's clock; the
        // target clock governs both windows' rules (2 days before target at 09:00).
        FreshSlotV2Api.reschedule(targetClock, reservationId,
                        WindowIds.windowId(store, target, "RX_DELIVERY", "1400"))
                .then().statusCode(200);

        assertThat(autoSnapshots(targetClock, store, source))
                .as("source date crossed 25 on the move").hasSize(1);
        assertThat(autoSnapshots(targetClock, store, target))
                .as("target date crossed 25 on the same move").hasSize(1);
    }

    /**
     * AC-15.4: retention keeps the newest 20 and eviction never renumbers —
     * after 21 snapshots the survivors are seqs 2–21 and seq 1 is a 404.
     */
    @Test
    void retentionKeepsNewestTwentyAndNeverRenumbers() {
        SeedStores store = SeedStores.STORE_0940;
        LocalDate date = V2Isolation.virginSnapshotDate(store);
        Instant clock = V2TestData.clockDaysBefore(date, 2, "09:00", store.zone());

        for (int i = 1; i <= 21; i++) {
            FreshSlotV2Api.createSnapshot(clock.plusSeconds(i), store.storeId(), date.toString())
                    .then().statusCode(201);
        }
        List<V2SnapshotListDto.Entry> survivors =
                FreshSlotV2Api.listSnapshots(clock.plusSeconds(60), store.storeId(), date)
                        .then().statusCode(200).extract().as(V2SnapshotListDto.class).snapshots();
        assertThat(survivors).hasSize(20);
        assertThat(survivors.getFirst().seq()).as("oldest evicted, seq kept").isEqualTo(2);
        assertThat(survivors.getLast().seq()).isEqualTo(21);

        String evictedId = "snap-%s-%s-1".formatted(
                store.storeId().substring("store-".length()), BASIC.format(date));
        Response evicted = FreshSlotV2Api.getSnapshot(clock.plusSeconds(61), store.storeId(), evictedId);
        assertThat(evicted.statusCode()).isEqualTo(404);
        assertThat(evicted.as(ErrorDto.class).error().code()).isEqualTo("SNAPSHOT_NOT_FOUND");
    }

    // ---- helpers ----

    /**
     * Applies exactly {@code count} counted mutations to (store, date): v2 RX
     * booking/cancel pairs on the 14:00 window (create then cancel, so capacity
     * never saturates), with a final unpaired create when count is odd.
     */
    private static void mutate(Instant clock, SeedStores store, LocalDate date, int count) {
        for (int done = 0; done < count; ) {
            String reservationId = FreshSlotV2Api.mustReserve(clock,
                    V2Bookings.body(store, date, "RX_DELIVERY", "1400", "STANDARD"));
            done++;
            if (done < count) {
                FreshSlotV2Api.cancelAt(clock, reservationId).then().statusCode(204);
                done++;
            }
        }
    }

    private static List<V2SnapshotListDto.Entry> autoSnapshots(
            Instant clock, SeedStores store, LocalDate date) {
        return FreshSlotV2Api.listSnapshots(clock, store.storeId(), date)
                .then().statusCode(200).extract().as(V2SnapshotListDto.class).snapshots()
                .stream().filter(entry -> "MUTATION_THRESHOLD".equals(entry.trigger())).toList();
    }
}
