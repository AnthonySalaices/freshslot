package dev.freshslot.tests.dto.v2;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/** Fee block — string dollars with exactly two decimals (TECH-SPEC DR-12). */
@JsonIgnoreProperties(ignoreUnknown = true)
public record FeesDto(
        String baseFee,
        String surgeFee,
        String totalFee,
        String currency) {
}
