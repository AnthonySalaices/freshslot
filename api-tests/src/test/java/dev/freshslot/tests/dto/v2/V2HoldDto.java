package dev.freshslot.tests.dto.v2;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/** Hold view (TECH-SPEC §2.7): kind CART | PROMOTION, TTL as an expiresAt instant. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record V2HoldDto(
        String holdId,
        String kind,
        String windowId,
        String storeId,
        String date,
        String serviceType,
        String status,
        String customerId,
        String customerTier,
        FeesDto fees,
        String createdAt,
        String expiresAt,
        String reservationId) {
}
