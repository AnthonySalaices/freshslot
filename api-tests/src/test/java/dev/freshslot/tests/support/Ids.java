package dev.freshslot.tests.support;

import java.security.SecureRandom;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Unique per-test identifiers. Slots are identified by (date, zip, serviceType, hour),
 * so a test that books a freshly generated ZIP owns every slot in it — tests can run
 * fully in parallel without colliding.
 *
 * <p>ZIPs come from a non-repeating sequence (random start, prime stride) rather than
 * pure randomness: the 10,000-value suffix space would give birthday collisions
 * surprisingly fast. Within one JVM the sequence cannot repeat until 10,000 draws;
 * across runs against the same long-lived stub instance the random start makes
 * overlap unlikely (restart the stub to reset state entirely).
 */
public final class Ids {

    private static final int SUFFIX_SPAN = 10_000;
    private static final int STRIDE = 7_919; // prime, coprime with 10^4 -> full-cycle sequence
    private static final AtomicInteger SEQ =
            new AtomicInteger(new SecureRandom().nextInt(SUFFIX_SPAN));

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
        int n = Math.floorMod(SEQ.getAndAdd(STRIDE), SUFFIX_SPAN);
        // Two-digit prefixes (Denver/Phoenix) leave room for only 3 suffix digits.
        int digits = 5 - region.prefix.length();
        return region.prefix + ("%0" + digits + "d").formatted(n % (int) Math.pow(10, digits));
    }

    public static String uniqueCustomerId() {
        return "cust-" + UUID.randomUUID();
    }
}
