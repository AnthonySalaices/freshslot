package dev.freshslot.tests.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

@JsonIgnoreProperties(ignoreUnknown = true)
public record SlotDto(
        String slotId,
        String date,
        String startTime,
        String endTime,
        String timezone,
        String zip,
        String serviceType,
        Integer capacity,
        Integer remaining,
        String cutoffAt) {
}
