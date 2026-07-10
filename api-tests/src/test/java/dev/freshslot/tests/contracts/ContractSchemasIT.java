package dev.freshslot.tests.contracts;

import dev.freshslot.tests.support.FreshSlotApi;
import dev.freshslot.tests.support.Ids;
import dev.freshslot.tests.support.SlotIds;
import dev.freshslot.tests.support.TestClocks;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import static io.restassured.module.jsv.JsonSchemaValidator.matchesJsonSchemaInClasspath;

/**
 * Raw-JSON schema assertions for the API's most critical responses. These
 * DELIBERATELY bypass the {@code dto} package: DTOs ignore unknown fields and
 * default missing ones, so a renamed, retyped, or dropped field sails straight
 * through every DTO-based test (contract-drift blindness). The schemas here pin
 * exact field names, types, and {@code additionalProperties: false}.
 *
 * <p>Proof: run this class with {@code -Denv=local-v2}. The v2 stub renames
 * {@code reserved} to {@code reservedCount} on the capacity endpoint —
 * {@link #capacityMatchesRawSchema()} goes red while the DTO-based capacity
 * tests stay green.
 */
@Tag("regression")
class ContractSchemasIT {

    @Test
    @DisplayName("GET /v1/slots matches its raw JSON schema exactly")
    void slotsResponseMatchesRawSchema() {
        FreshSlotApi.listSlots(TestClocks.BASE, TestClocks.NEAR_DATE, Ids.uniqueZip(), "DELIVERY")
                .then().statusCode(200)
                .body(matchesJsonSchemaInClasspath("schemas/slots-response.schema.json"));
    }

    @Test
    @DisplayName("Reservation resource matches its raw JSON schema exactly")
    void reservationMatchesRawSchema() {
        String slotId = SlotIds.slotId(TestClocks.NEAR_DATE, Ids.uniqueZip(), "PICKUP", 11);
        FreshSlotApi.reserve(TestClocks.BASE, slotId, Ids.uniqueCustomerId(), "PREMIUM")
                .then().statusCode(201)
                .body(matchesJsonSchemaInClasspath("schemas/reservation.schema.json"));
    }

    @Test
    @DisplayName("GET /v1/capacity/{slotId} matches its raw JSON schema exactly")
    void capacityMatchesRawSchema() {
        String slotId = SlotIds.slotId(TestClocks.NEAR_DATE, Ids.uniqueZip(), "DELIVERY", 12);
        FreshSlotApi.capacity(slotId)
                .then().statusCode(200)
                .body(matchesJsonSchemaInClasspath("schemas/capacity.schema.json"));
    }
}
