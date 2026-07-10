package dev.freshslot.tests.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;

@JsonIgnoreProperties(ignoreUnknown = true)
public record SlotsResponseDto(
        String date,
        String zip,
        String serviceType,
        String timezone,
        Boolean blackout,
        List<SlotDto> slots) {
}
