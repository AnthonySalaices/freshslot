package dev.freshslot.tests.dto.v2;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;

@JsonIgnoreProperties(ignoreUnknown = true)
public record V2AvailabilityDto(
        String storeId,
        String date,
        String serviceType,
        String tier,
        String timezone,
        Boolean blackout,
        Boolean storeClosed,
        String weather,
        Boolean grounded,
        List<V2WindowDto> windows) {
}
