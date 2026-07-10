package dev.freshslot.tests.parity;

import dev.freshslot.tests.http.Api;
import dev.freshslot.tests.support.Ids;
import dev.freshslot.tests.support.SlotIds;
import dev.freshslot.tests.support.TestClocks;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.Map;

/**
 * Green parity checks: v1 and v2 must answer identically on every surface that
 * did NOT deliberately drift. Each test uses a freshly generated ZIP so both
 * deployments are in a virgin state for the slots being compared, and pins the
 * clock so time-based rules evaluate identically on both sides.
 */
@Tag("parity")
class ParityIT {

    @Test
    @DisplayName("Slot availability is identical across deployments")
    void slotAvailabilityParity() {
        String zip = Ids.uniqueZip();
        ParityVerifier.assertParity(spec -> spec
                .header(Api.TEST_CLOCK_HEADER, TestClocks.BASE.toString())
                .queryParam("date", TestClocks.NEAR_DATE.toString())
                .queryParam("zip", zip)
                .queryParam("serviceType", "DELIVERY")
                .get("/v1/slots"));
    }

    @Test
    @DisplayName("Reservation creation is identical across deployments (modulo generated fields)")
    void reservationCreationParity() {
        String slotId = SlotIds.slotId(TestClocks.NEAR_DATE, Ids.uniqueZip(), "PICKUP", 13);
        Map<String, String> body = Map.of(
                "slotId", slotId,
                "customerId", Ids.uniqueCustomerId(),
                "customerTier", "PREMIUM");
        ParityVerifier.assertParity(spec -> spec
                .header(Api.TEST_CLOCK_HEADER, TestClocks.BASE.toString())
                .body(body)
                .post("/v1/reservations"));
    }

    @Test
    @DisplayName("Business-rule rejections are identical across deployments")
    void ruleRejectionParity() {
        // Cutoff already passed at BASE for a 09:00 same-day delivery slot.
        String slotId = SlotIds.slotId(TestClocks.BASE_DATE_CHICAGO, Ids.uniqueZip(), "DELIVERY", 9);
        Map<String, String> body = Map.of(
                "slotId", slotId,
                "customerId", Ids.uniqueCustomerId(),
                "customerTier", "STANDARD");
        ParityVerifier.assertParity(spec -> spec
                .header(Api.TEST_CLOCK_HEADER, TestClocks.BASE.toString())
                .body(body)
                .post("/v1/reservations"));
    }

    @Test
    @DisplayName("Validation errors are identical across deployments")
    void validationErrorParity() {
        ParityVerifier.assertParity(spec -> spec
                .header(Api.TEST_CLOCK_HEADER, TestClocks.BASE.toString())
                .queryParam("date", TestClocks.NEAR_DATE.toString())
                .queryParam("zip", "not-a-zip")
                .queryParam("serviceType", "DELIVERY")
                .get("/v1/slots"));
    }

    @Test
    @DisplayName("Unknown-resource errors are identical across deployments")
    void notFoundParity() {
        ParityVerifier.assertParity(spec -> spec.get("/v1/reservations/{id}", "res-missing"));
    }
}
