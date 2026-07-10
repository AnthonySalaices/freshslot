package dev.freshslot.tests.http;

import dev.freshslot.tests.config.EnvLoader;
import dev.freshslot.tests.config.TestEnv;
import io.restassured.RestAssured;
import io.restassured.builder.RequestSpecBuilder;
import io.restassured.config.HttpClientConfig;
import io.restassured.config.RestAssuredConfig;
import io.restassured.http.ContentType;
import io.restassured.specification.RequestSpecification;

import java.time.Instant;

import static io.restassured.RestAssured.given;

/**
 * REST Assured request specifications for the environment under test.
 *
 * <p>Timeouts are aggressive by design (5s connect / 10s read by default): a
 * deploy-gating suite must fail fast rather than hang a release pipeline.
 * There is deliberately NO retry here — the only retry in this repo is the
 * pre-suite {@link HealthCheck}. A flaky endpoint should fail the gate, not
 * be papered over.
 */
public final class Api {

    /** Header the stub honors to pin "now" for time-based rules (cutoff/horizon/blackout). */
    public static final String TEST_CLOCK_HEADER = "X-Test-Clock";

    private static final TestEnv ENV = EnvLoader.env();

    static {
        RestAssured.enableLoggingOfRequestAndResponseIfValidationFails();
    }

    private Api() {
    }

    public static TestEnv env() {
        return ENV;
    }

    /** Spec against the primary baseUrl of the selected env. */
    public static RequestSpecification spec() {
        return specFor(ENV.baseUrl());
    }

    /** Spec with the test clock pinned to a fixed instant (deterministic time rules). */
    public static RequestSpecification specAt(Instant clock) {
        return spec().header(TEST_CLOCK_HEADER, clock.toString());
    }

    /** Spec against an arbitrary base URL (used by parity mode and the health check). */
    public static RequestSpecification specFor(String baseUrl) {
        HealthCheck.ensureHealthy(baseUrl, ENV);
        return given().spec(baseSpec(baseUrl, ENV));
    }

    static RequestSpecification baseSpec(String baseUrl, TestEnv env) {
        RestAssuredConfig config = RestAssured.config().httpClient(HttpClientConfig.httpClientConfig()
                .setParam("http.connection.timeout", env.connectMillis())
                .setParam("http.socket.timeout", env.readMillis()));
        RequestSpecBuilder builder = new RequestSpecBuilder()
                .setBaseUri(baseUrl)
                .setConfig(config)
                .setContentType(ContentType.JSON)
                .setAccept(ContentType.JSON);
        String token = env.apiToken();
        if (token != null) {
            builder.addHeader("Authorization", "Bearer " + token);
        }
        return builder.build();
    }
}
