package dev.freshslot.tests.config;

/**
 * Immutable view of one environment definition from src/test/resources/env/&lt;name&gt;.yaml.
 *
 * <p>{@code apiTokenEnvVar} is the <em>name</em> of the environment variable that holds
 * the credential — the YAML never contains secrets and can be committed safely.
 */
public record TestEnv(
        String name,
        String baseUrl,
        String parityBaseUrl,
        int connectMillis,
        int readMillis,
        String apiTokenEnvVar) {

    /** Resolves the actual token at runtime, or null when the env var is unset (local stub). */
    public String apiToken() {
        if (apiTokenEnvVar == null || apiTokenEnvVar.isBlank()) {
            return null;
        }
        String token = System.getenv(apiTokenEnvVar);
        return token == null || token.isBlank() ? null : token;
    }
}
