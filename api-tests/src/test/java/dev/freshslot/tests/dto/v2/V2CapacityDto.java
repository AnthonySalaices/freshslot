package dev.freshslot.tests.dto.v2;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

@JsonIgnoreProperties(ignoreUnknown = true)
public record V2CapacityDto(
        String windowId,
        String storeId,
        String date,
        String serviceType,
        Integer capacity,
        Integer booked,
        Integer activeHolds,
        Integer remaining,
        String limitingFactor,
        Integer waitlistDepth) {
}
