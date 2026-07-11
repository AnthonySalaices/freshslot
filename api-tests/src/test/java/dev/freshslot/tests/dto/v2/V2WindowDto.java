package dev.freshslot.tests.dto.v2;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

@JsonIgnoreProperties(ignoreUnknown = true)
public record V2WindowDto(
        String windowId,
        String date,
        String startTime,
        String endTime,
        String serviceType,
        Integer capacity,
        Integer remaining,
        String limitingFactor,
        String cutoffAt,
        String serviceCode,
        FeesDto fees) {
}
