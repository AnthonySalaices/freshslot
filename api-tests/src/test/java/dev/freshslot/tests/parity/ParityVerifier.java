package dev.freshslot.tests.parity;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.freshslot.tests.http.Api;
import io.restassured.response.Response;
import io.restassured.specification.RequestSpecification;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Parity mode: fire one identical request at two deployments (the env's
 * {@code baseUrl} and {@code parityBaseUrl}) and assert the responses are deeply
 * equivalent — status code and full JSON body — modulo a configurable ignore-list
 * of field names that are legitimately instance-specific (generated ids,
 * server-set timestamps).
 *
 * <p>This is the migration-verification tool of the pattern: point the two URLs
 * at old and new implementations (rewrite, replatform, dependency upgrade) and
 * every behavioral divergence surfaces as a readable field-level diff.
 */
public final class ParityVerifier {

    /** Fields whose values may legitimately differ between two deployments. */
    public static final Set<String> DEFAULT_IGNORED_FIELDS =
            Set.of("reservationId", "createdAt", "updatedAt");

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private ParityVerifier() {
    }

    public static void assertParity(Function<RequestSpecification, Response> request) {
        assertParity(request, DEFAULT_IGNORED_FIELDS);
    }

    public static void assertParity(
            Function<RequestSpecification, Response> request, Set<String> ignoredFields) {
        String primary = Api.env().baseUrl();
        String secondary = Api.env().parityBaseUrl();
        assertThat(secondary)
                .as("parity tests need 'parityBaseUrl' in the env yaml (see env/local-v1.yaml)")
                .isNotNull();

        Response primaryResponse = request.apply(Api.specFor(primary));
        Response secondaryResponse = request.apply(Api.specFor(secondary));

        assertThat(secondaryResponse.statusCode())
                .as("status parity (%s vs %s)", primary, secondary)
                .isEqualTo(primaryResponse.statusCode());

        JsonNode primaryJson = readJson(primaryResponse, primary);
        JsonNode secondaryJson = readJson(secondaryResponse, secondary);
        scrub(primaryJson, ignoredFields);
        scrub(secondaryJson, ignoredFields);

        List<String> diffs = new ArrayList<>();
        diff("$", primaryJson, secondaryJson, diffs);
        assertThat(diffs)
                .as("JSON parity between %s and %s (ignoring %s)", primary, secondary, ignoredFields)
                .isEmpty();
    }

    private static JsonNode readJson(Response response, String origin) {
        try {
            return MAPPER.readTree(response.asString());
        } catch (Exception e) {
            throw new AssertionError("Non-JSON response from " + origin + ": " + response.asString(), e);
        }
    }

    private static void scrub(JsonNode node, Set<String> ignoredFields) {
        if (node instanceof ObjectNode object) {
            object.remove(ignoredFields);
        }
        node.forEach(child -> scrub(child, ignoredFields));
    }

    private static void diff(String path, JsonNode a, JsonNode b, List<String> diffs) {
        if (a.isObject() && b.isObject()) {
            Set<String> names = new TreeSet<>();
            for (Iterator<String> it = a.fieldNames(); it.hasNext(); ) {
                names.add(it.next());
            }
            for (Iterator<String> it = b.fieldNames(); it.hasNext(); ) {
                names.add(it.next());
            }
            for (String name : names) {
                String childPath = path + "." + name;
                if (!a.has(name)) {
                    diffs.add(childPath + ": only present on parity deployment (value "
                            + b.get(name) + ")");
                } else if (!b.has(name)) {
                    diffs.add(childPath + ": only present on primary deployment (value "
                            + a.get(name) + ")");
                } else {
                    diff(childPath, a.get(name), b.get(name), diffs);
                }
            }
        } else if (a.isArray() && b.isArray()) {
            if (a.size() != b.size()) {
                diffs.add(path + ": array size " + a.size() + " vs " + b.size());
                return;
            }
            for (int i = 0; i < a.size(); i++) {
                diff(path + "[" + i + "]", a.get(i), b.get(i), diffs);
            }
        } else if (!a.equals(b)) {
            diffs.add(path + ": " + a + " vs " + b);
        }
    }
}
