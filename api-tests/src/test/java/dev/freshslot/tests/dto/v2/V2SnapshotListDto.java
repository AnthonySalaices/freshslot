package dev.freshslot.tests.dto.v2;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;

/** Snapshot listing (TECH-SPEC §2.9): surviving snapshots only, seq ascending. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record V2SnapshotListDto(
        String storeId,
        String date,
        List<Entry> snapshots) {

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Entry(
            String snapshotId,
            Integer seq,
            String takenAt,
            String trigger) {
    }
}
