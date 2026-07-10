package dev.freshslot.tests.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

@JsonIgnoreProperties(ignoreUnknown = true)
public record ReservationDto(
        String reservationId,
        String slotId,
        String customerId,
        String customerTier,
        String status,
        String rescheduledFrom,
        String createdAt,
        String updatedAt) {
}
