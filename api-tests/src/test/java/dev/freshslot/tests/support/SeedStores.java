package dev.freshslot.tests.support;

import java.time.ZoneId;

/**
 * The six fixed seed stores (PRD 6 R-6f / SEED-DATA.md §2), with the derived
 * facts decision-table rows need: store timezone (every v2 time rule evaluates
 * in the STORE's zone, R-6g) and catalog coordinates (drone range measures from
 * the store's lat/lon, R-8c — an in-range default dropoff is the store itself,
 * 0.00 mi).
 */
public enum SeedStores {

    STORE_0101("store-0101", "10001", "America/New_York", 40.7506, -73.9972),
    STORE_0202("store-0202", "02108", "America/New_York", 42.3577, -71.0637),
    STORE_0460("store-0460", "60601", "America/Chicago", 41.8858, -87.6229),
    STORE_0785("store-0785", "75201", "America/Chicago", 32.7876, -96.7994),
    STORE_0850("store-0850", "85001", "America/Phoenix", 33.4484, -112.0740),
    STORE_0940("store-0940", "90036", "America/Los_Angeles", 34.0736, -118.3610);

    private final String storeId;
    private final String zip;
    private final String zoneId;
    private final double lat;
    private final double lon;

    SeedStores(String storeId, String zip, String zoneId, double lat, double lon) {
        this.storeId = storeId;
        this.zip = zip;
        this.zoneId = zoneId;
        this.lat = lat;
        this.lon = lon;
    }

    public String storeId() {
        return storeId;
    }

    public String zip() {
        return zip;
    }

    public ZoneId zone() {
        return ZoneId.of(zoneId);
    }

    public double lat() {
        return lat;
    }

    public double lon() {
        return lon;
    }
}
