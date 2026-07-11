package dev.freshslot.tests.dto.v2;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

@JsonIgnoreProperties(ignoreUnknown = true)
public record V2ReservationDto(
        String reservationId,
        String windowId,
        String storeId,
        String date,
        String serviceType,
        String startTime,
        String endTime,
        String timezone,
        String customerId,
        String customerTier,
        String status,
        String rescheduledFrom,
        String holdId,
        Double payloadLbs,
        Double dropoffLat,
        Double dropoffLon,
        String rxRef,
        Boolean controlled,
        Boolean idVerificationRequired,
        Boolean signatureRequired,
        String serviceCode,
        FeesDto fees,
        String createdAt,
        String updatedAt) {
}
