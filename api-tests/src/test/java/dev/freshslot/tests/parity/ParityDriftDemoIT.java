package dev.freshslot.tests.parity;

import dev.freshslot.tests.support.Ids;
import dev.freshslot.tests.support.SlotIds;
import dev.freshslot.tests.support.TestClocks;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * <b>THE DELIBERATELY FAILING DEMO.</b>
 *
 * <p>The v2 stub ships one intentional contract drift: GET /v1/capacity/{slotId}
 * renames {@code reserved} to {@code reservedCount}. This test compares that
 * endpoint across v1 and v2, so with the stubs in their default configuration
 * it MUST go red — that redness is the feature being demonstrated:
 *
 * <pre>
 *   $.reserved:      only present on primary deployment (value 0)
 *   $.reservedCount: only present on parity deployment (value 0)
 * </pre>
 *
 * <p>Run it on purpose with
 * {@code mvn -pl api-tests verify -Dgroups=drift-demo -DexcludedGroups=none}
 * (CI runs exactly that and asserts the failure). To see it pass instead, start
 * the second stub without the drift: {@code --version v2 --drift off}.
 *
 * <p>It never contaminates a green run: the pom excludes the "drift-demo" tag by
 * default, so plain {@code mvn verify} and every tier selection stay green.
 */
@Tag("parity")
@Tag("drift-demo")
class ParityDriftDemoIT {

    @Test
    @DisplayName("DEMO (fails by design against default stubs): capacity endpoint parity catches the v2 field rename")
    void capacityEndpointParityCatchesDrift() {
        String slotId = SlotIds.slotId(TestClocks.NEAR_DATE, Ids.uniqueZip(), "DELIVERY", 12);
        ParityVerifier.assertParity(spec -> spec.get("/v1/capacity/{slotId}", slotId));
    }
}
