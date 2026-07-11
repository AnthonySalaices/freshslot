package dev.freshslot.tests.dto.v2;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;
import java.util.Map;

/** The full capacity-snapshot document (PRD 15 R-15a / TECH-SPEC §2.9). */
@JsonIgnoreProperties(ignoreUnknown = true)
public record V2SnapshotDto(
        String snapshotId,
        String storeId,
        String date,
        Integer seq,
        String takenAt,
        String trigger,
        List<Window> windows,
        List<Pool> pools) {

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Window(
            String windowId,
            String serviceType,
            String startTime,
            String endTime,
            Integer capacity,
            Integer booked,
            Integer activeHolds,
            Integer remaining,
            String limitingFactor,
            Integer waitlistDepth) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Pool(
            String poolType,
            Integer size,
            Map<String, Integer> committedByHour,
            Map<String, Integer> availableByHour) {
    }

    /** The snapshot row for one window id, or an assertion error. */
    public Window window(String windowId) {
        return windows.stream()
                .filter(window -> windowId.equals(window.windowId()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no window " + windowId + " in snapshot " + snapshotId));
    }
}
