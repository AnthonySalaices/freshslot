package dev.freshslot.stub;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.javalin.Javalin;
import io.javalin.http.Context;
import io.javalin.json.JavalinJackson;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * FreshSlot stub server.
 *
 * <pre>
 *   java -jar stub-server.jar [--port 8081] [--version v1|v2] [--drift auto|on|off]
 * </pre>
 *
 * Env-var equivalents: FRESHSLOT_PORT, FRESHSLOT_VERSION, FRESHSLOT_DRIFT.
 *
 * <p><b>Drift</b>: with drift active (default for v2), GET /v1/capacity/{slotId}
 * renames the {@code reserved} field to {@code reservedCount}. This is the
 * deliberate contract drift the api-tests parity demo and raw-JSON schema
 * assertions are designed to catch.
 *
 * <p><b>X-Test-Clock</b>: any request may carry an ISO-8601 instant in this header;
 * the stub evaluates all time-based rules (cutoff, horizon, blackout listing)
 * against it instead of the real clock. This is what lets decision tables pin
 * exact timezone and DST boundaries deterministically.
 */
public final class Main {

    public static void main(String[] args) {
        int port = intOption(args, "--port", "FRESHSLOT_PORT", 8081);
        String version = stringOption(args, "--version", "FRESHSLOT_VERSION", "v1");
        String driftMode = stringOption(args, "--drift", "FRESHSLOT_DRIFT", "auto");
        boolean drift = switch (driftMode) {
            case "on" -> true;
            case "off" -> false;
            default -> "v2".equals(version);
        };
        start(port, version, drift);
    }

    public static Javalin start(int port, String version, boolean drift) {
        FreshSlotService service = new FreshSlotService();
        ObjectMapper mapper = new ObjectMapper();

        Javalin app = Javalin.create(cfg -> {
            cfg.jsonMapper(new JavalinJackson(mapper, true));
            cfg.showJavalinBanner = false;
        });

        app.exception(ApiException.class, (e, ctx) ->
                ctx.status(e.status()).json(errorJson(e.code(), e.getMessage())));
        app.exception(Exception.class, (e, ctx) ->
                ctx.status(500).json(errorJson("INTERNAL_ERROR", e.toString())));

        app.get("/health", ctx -> ctx.json(Map.of(
                "status", "UP",
                "service", "freshslot-stub",
                "version", version)));

        app.get("/v1/slots", ctx -> ctx.json(service.listSlots(
                ctx.queryParam("date"),
                ctx.queryParam("zip"),
                ctx.queryParam("serviceType"),
                clock(ctx))));

        app.post("/v1/reservations", ctx ->
                ctx.status(201).json(service.reserve(jsonBody(ctx, mapper), clock(ctx))));

        app.get("/v1/reservations/{id}", ctx ->
                ctx.json(service.getReservation(ctx.pathParam("id"))));

        app.put("/v1/reservations/{id}/reschedule", ctx -> ctx.json(service.reschedule(
                ctx.pathParam("id"), jsonBody(ctx, mapper), clock(ctx))));

        app.delete("/v1/reservations/{id}", ctx -> {
            service.cancel(ctx.pathParam("id"));
            ctx.status(204);
        });

        app.get("/v1/capacity/{slotId}", ctx -> {
            Map<String, Object> body = service.capacity(ctx.pathParam("slotId"));
            if (drift) {
                // The deliberate v2 contract drift: reserved -> reservedCount.
                Map<String, Object> drifted = new LinkedHashMap<>();
                body.forEach((k, v) -> drifted.put("reserved".equals(k) ? "reservedCount" : k, v));
                body = drifted;
            }
            ctx.json(body);
        });

        app.start(port);
        System.out.printf("FreshSlot stub %s listening on :%d (drift=%s)%n", version, port, drift);
        return app;
    }

    /** Time-based rules use the X-Test-Clock header when present, else the real clock. */
    private static Instant clock(Context ctx) {
        String header = ctx.header("X-Test-Clock");
        if (header == null || header.isBlank()) {
            return Instant.now();
        }
        try {
            return Instant.parse(header);
        } catch (DateTimeParseException e) {
            throw ApiException.validation("X-Test-Clock must be an ISO-8601 instant, got: " + header);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> jsonBody(Context ctx, ObjectMapper mapper) {
        try {
            Map<String, Object> body = mapper.readValue(ctx.body(), Map.class);
            if (body == null) {
                throw ApiException.validation("Request body must be a JSON object");
            }
            return body;
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw ApiException.validation("Request body must be valid JSON: " + e.getMessage());
        }
    }

    private static Map<String, Object> errorJson(String code, String message) {
        return Map.of("error", Map.of("code", code, "message", message));
    }

    private static String stringOption(String[] args, String flag, String envVar, String fallback) {
        for (int i = 0; i < args.length - 1; i++) {
            if (flag.equals(args[i])) {
                return args[i + 1];
            }
        }
        String env = System.getenv(envVar);
        return env != null && !env.isBlank() ? env : fallback;
    }

    private static int intOption(String[] args, String flag, String envVar, int fallback) {
        String raw = stringOption(args, flag, envVar, String.valueOf(fallback));
        return Integer.parseInt(raw);
    }
}
