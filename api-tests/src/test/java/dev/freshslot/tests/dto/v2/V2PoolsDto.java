package dev.freshslot.tests.dto.v2;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;
import java.util.Map;

@JsonIgnoreProperties(ignoreUnknown = true)
public record V2PoolsDto(
        String storeId,
        String date,
        List<Pool> pools) {

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Pool(
            String poolType,
            Integer size,
            Integer committed,
            Map<String, Integer> committedByHour,
            Map<String, Integer> availableByHour) {

        /** The pool a /pools response reports for {@code poolType}, or an assertion error. */
        public static Pool named(List<Pool> pools, String poolType) {
            return pools.stream()
                    .filter(pool -> poolType.equals(pool.poolType()))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("no pool of type " + poolType + " in " + pools));
        }
    }
}
