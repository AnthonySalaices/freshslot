package dev.freshslot.tests.support;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;

/**
 * Builds the v2 window ids: {@code w2-<storeId4>-<yyyyMMdd>-<TYPE>-<HHmm>}
 * (PRD 6 R-6h). Like v1 slot ids, window identity is part of the public
 * contract — black-box tests construct ids directly rather than scraping
 * listings.
 */
public final class WindowIds {

    private static final DateTimeFormatter BASIC_DATE = DateTimeFormatter.BASIC_ISO_DATE;

    private WindowIds() {
    }

    public static String windowId(SeedStores store, LocalDate date, String serviceType, String startHHmm) {
        String storeId4 = store.storeId().substring("store-".length());
        return "w2-%s-%s-%s-%s".formatted(storeId4, BASIC_DATE.format(date), serviceType, startHHmm);
    }
}
