package dev.freshslot.tests.http;

import dev.freshslot.tests.config.TestEnv;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Pre-suite health gate: before any test touches a base URL, wait (briefly) for
 * GET /health to answer 200. Retries with exponential backoff for up to ~20s.
 *
 * <p>This is THE ONLY RETRY IN THE REPOSITORY, and it is deliberate: waiting for
 * an environment to come up is legitimately eventually-consistent, but a business
 * request that fails once must fail the gate. Retrying functional calls converts
 * real defects into flakiness — the pattern forbids it.
 */
public final class HealthCheck {

    private static final int MAX_ATTEMPTS = 10;
    private static final long INITIAL_BACKOFF_MILLIS = 250;
    private static final long MAX_BACKOFF_MILLIS = 3_000;

    /** One verdict per base URL per JVM; concurrent first callers race harmlessly. */
    private static final Map<String, RuntimeException> VERDICTS = new ConcurrentHashMap<>();
    private static final RuntimeException HEALTHY = new RuntimeException("healthy");

    private HealthCheck() {
    }

    public static void ensureHealthy(String baseUrl, TestEnv env) {
        RuntimeException verdict = VERDICTS.computeIfAbsent(baseUrl, url -> probe(url, env));
        if (verdict != HEALTHY) {
            throw verdict;
        }
    }

    private static RuntimeException probe(String baseUrl, TestEnv env) {
        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(env.connectMillis()))
                .build();
        HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + "/health"))
                .timeout(Duration.ofMillis(env.readMillis()))
                .GET()
                .build();

        long backoff = INITIAL_BACKOFF_MILLIS;
        String lastFailure = "no attempt made";
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            try {
                HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
                if (response.statusCode() == 200) {
                    return HEALTHY;
                }
                lastFailure = "HTTP " + response.statusCode() + " from /health";
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return new IllegalStateException("Interrupted while waiting for " + baseUrl);
            } catch (Exception e) {
                lastFailure = e.toString();
            }
            if (attempt < MAX_ATTEMPTS) {
                try {
                    Thread.sleep(backoff);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return new IllegalStateException("Interrupted while waiting for " + baseUrl);
                }
                backoff = Math.min(backoff * 8 / 5, MAX_BACKOFF_MILLIS);
            }
        }
        return new IllegalStateException(
                "Environment '" + env.name() + "' is not healthy: " + baseUrl + "/health kept failing ("
                        + lastFailure + ") after " + MAX_ATTEMPTS + " attempts. "
                        + "Start the stubs first, e.g.: "
                        + "java -jar stub-server/target/stub-server.jar --port 8081 --version v1");
    }
}
