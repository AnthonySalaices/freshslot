package dev.freshslot.tests.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

@JsonIgnoreProperties(ignoreUnknown = true)
public record CapacityDto(
        String slotId,
        Integer capacity,
        Integer reserved,
        Integer remaining) {
}
