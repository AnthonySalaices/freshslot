package dev.freshslot.tests.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/** The API's uniform error envelope. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record ErrorDto(Body error) {

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Body(String code, String message) {
    }
}
