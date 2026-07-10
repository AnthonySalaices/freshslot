package dev.freshslot.tests.support;

import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Unique per-test identifiers. Slots are identified by (date, zip, serviceType, hour),
 * so a test that books a freshly generated ZIP owns every slot in it — tests can run
 * fully in parallel and be re-run against a long-lived environment without colliding.
 */
public final class Ids {

    private Ids() {
    }

    /** Timezone regions the API derives from ZIP prefixes (see docs/business-rules.md). */
    public enum ZipRegion {
        NEW_YORK("1"),
        CHICAGO("6"),
        DENVER("80"),
        PHOENIX("85"),      // no DST — the classic timezone edge
        LOS_ANGELES("9");

        final String prefix;

        ZipRegion(String prefix) {
            this.prefix = prefix;
        }
    }

    /** A random 5-digit ZIP in the Chicago region (the suite's default). */
    public static String uniqueZip() {
        return uniqueZip(ZipRegion.CHICAGO);
    }

    public static String uniqueZip(ZipRegion region) {
        StringBuilder zip = new StringBuilder(region.prefix);
        while (zip.length() < 5) {
            zip.append(ThreadLocalRandom.current().nextInt(10));
        }
        return zip.toString();
    }

    public static String uniqueCustomerId() {
        return "cust-" + UUID.randomUUID();
    }
}
