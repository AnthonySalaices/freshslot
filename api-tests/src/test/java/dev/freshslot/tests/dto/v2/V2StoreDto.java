package dev.freshslot.tests.dto.v2;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;
import java.util.Map;

@JsonIgnoreProperties(ignoreUnknown = true)
public record V2StoreDto(
        String storeId,
        String name,
        String zip,
        Double lat,
        Double lon,
        String timezone,
        List<String> capabilities,
        List<String> servedZips,
        Map<String, DayHours> hours) {

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record DayHours(String open, String close) {
    }
}
