package dev.freshslot.tests.config;

import org.yaml.snakeyaml.Yaml;

import java.io.InputStream;
import java.util.Map;

/**
 * Loads the environment selected with {@code -Denv=<name>} from
 * {@code src/test/resources/env/<name>.yaml}. Defaults to {@code local-v1}.
 */
public final class EnvLoader {

    private static final TestEnv ENV = load(System.getProperty("env", "local-v1"));

    private EnvLoader() {
    }

    public static TestEnv env() {
        return ENV;
    }

    @SuppressWarnings("unchecked")
    static TestEnv load(String name) {
        String resource = "/env/" + name + ".yaml";
        try (InputStream in = EnvLoader.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException(
                        "Unknown environment '" + name + "': no such resource " + resource
                                + ". Available envs live in api-tests/src/test/resources/env/.");
            }
            Map<String, Object> yaml = new Yaml().load(in);
            Map<String, Object> timeouts = (Map<String, Object>) yaml.getOrDefault(
                    "timeouts", Map.of());
            Map<String, Object> credentials = (Map<String, Object>) yaml.getOrDefault(
                    "credentials", Map.of());
            String baseUrl = required(yaml, name, "baseUrl");
            return new TestEnv(
                    name,
                    baseUrl,
                    (String) yaml.get("parityBaseUrl"),
                    ((Number) timeouts.getOrDefault("connectMillis", 5000)).intValue(),
                    ((Number) timeouts.getOrDefault("readMillis", 10000)).intValue(),
                    (String) credentials.get("apiTokenEnvVar"));
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("Failed to load environment " + resource, e);
        }
    }

    private static String required(Map<String, Object> yaml, String env, String key) {
        Object value = yaml.get(key);
        if (!(value instanceof String s) || s.isBlank()) {
            throw new IllegalStateException("env/" + env + ".yaml is missing required key: " + key);
        }
        return s;
    }
}
