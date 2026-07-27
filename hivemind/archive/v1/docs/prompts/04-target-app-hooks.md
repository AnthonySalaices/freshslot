# 04 — What the target app must provide

The suite is black-box and framework-agnostic: it needs a base URL, not a
framework. But four affordances on the **service under test** decide how much
of this pattern you get. Wire them before generating tests (prompt 02's output
assumes they exist), in pre-production only. This page is self-contained on
purpose — paste it to the assistant that is modifying your service.

## The four affordances

1. **`GET /health` → 200 when ready.** The suite's only retry is a pre-suite
   probe of this endpoint (~20s budget). Any JSON body is fine. Boot apps get
   this from Actuator; **plain Spring wires it in ten lines** — one
   `@RestController` method returning `{"status":"UP"}` (or a plain servlet
   mapped in `web.xml`). Two rules: it must return 200 only once the app can
   actually serve traffic (it is registered after context refresh, which in
   practice gives you that for free), and it must not require auth.
2. **A deterministic-time hook** — the big one; see below.
3. **A uniform error envelope** with machine-readable codes
   (`{"error":{"code","message"}}` here; yours may differ — decision tables
   assert codes, so whatever it is must be stable and documented).
4. **Test-data isolation by construction**: tests must be able to mint
   identifiers that don't collide (this repo: a fresh random ZIP per test owns
   all its slots; per-store systems use unique future dates instead). If every
   test hits the same golden record, parallelism and re-runs are over before
   they start.

## The time hook: `X-Test-Clock`

The contract this repo's tables pin (copy it exactly and the sample executors
work unchanged):

- Request header `X-Test-Clock: <ISO-8601 instant>` (e.g.
  `2026-03-08T13:00:00Z`). Per request — two requests with different pinned
  clocks may interleave.
- Every time-based business rule evaluates "now" against that instant for
  that request. Stored business timestamps use it too.
- Malformed value → 400 in the standard envelope. Absent header → real clock.
- **Gated so production cannot be time-traveled**: honored only when a
  pre-prod flag/profile is active; ignored entirely otherwise.

### Wiring it in a plain Spring app (not Boot)

Time becomes an injected dependency; the header overrides it per request:

```java
@Configuration
public class TimeConfig {
    @Bean public Clock baseClock() { return Clock.systemUTC(); }
    @Bean public RequestClock requestClock(Clock base, Environment env) {
        return new RequestClock(base, env);
    }
}

public class RequestClock {
    private final Clock base; private final boolean enabled;
    public RequestClock(Clock base, Environment env) {
        this.base = base;
        this.enabled = env.acceptsProfiles(Profiles.of("test-clock"));
    }
    public Instant now() {
        if (enabled && RequestContextHolder.getRequestAttributes()
                instanceof ServletRequestAttributes a) {
            String h = a.getRequest().getHeader("X-Test-Clock");
            if (h != null && !h.isBlank()) {
                try { return Instant.parse(h); }
                catch (DateTimeParseException e) {
                    throw new YourValidationException("X-Test-Clock must be ISO-8601");
                }
            }
        }
        return base.instant();
    }
}
```

Plain-Spring notes (each of these bites someone):

- **Spring 6 = `jakarta.servlet.*`; Spring 5 = `javax.servlet.*`** — one import.
- Outside Spring MVC, `RequestContextHolder` is empty until you register
  `org.springframework.web.context.request.RequestContextListener` in
  `web.xml` (or `servletContext.addListener(...)`).
- Profile activation without Boot: `-Dspring.profiles.active=test-clock` on
  the pre-prod JVM, or a `web.xml` `<context-param>` — production config just
  omits it.
- XML-config shops: `<bean id="baseClock" class="java.time.Clock"
  factory-method="systemUTC"/>` and constructor-wire the rest.
- Services resolve `Instant now = requestClock.now()` **once per request** and
  pass the value down; domain code takes `now` as a parameter and stays pure.
- Migrating existing `Instant.now()` / `new Date()` call sites is a separate,
  incremental project. You do NOT need the whole migration first: wire the
  hook, migrate the rules the suite pins, enforce no-new-ambient-time, and
  sweep the rest incrementally. The essentials, inline (self-sufficient — the
  full playbook lives in the companion `freshslot-service` repo at
  `docs/guides/MIGRATING-TO-INJECTED-TIME.md`, but you don't need to fetch
  it):
  - inventory ambient calls: grep for `Instant.now(`, `System.currentTimeMillis(`,
    `new Date()`, `Calendar.getInstance(`, `LocalDate.now(`, `LocalDateTime.now(`,
    `ZonedDateTime.now(`; plus the hidden ones — Hibernate `@CreationTimestamp`,
    Spring Data auditing (`@EnableJpaAuditing(dateTimeProviderRef=...)` fixes it),
    SQL `CURRENT_TIMESTAMP` defaults, JWT library clocks;
  - keep infrastructure time ambient on purpose (metrics, log timestamps,
    `System.nanoTime()` latency) — write the exemption list down;
  - enforce with an ArchUnit rule or the `de.thetaphi:forbiddenapis` Maven
    plugin so new ambient calls fail the build;
  - a request-scoped override does NOT cross `@Async`/executor boundaries —
    pass the resolved `Instant` value into async work, don't hope a
    ThreadLocal follows it.

### If you truly cannot add the hook

Tests then compute request times **relative to the real clock** ("book a slot
2h1m from now, expect the cutoff rejection"). It works, but: exact DST-edge
rows become unpinnable, boundary rows gain a race window, and TTL tests need
real sleeps. Ship the hook if you can; the fallback is a last resort, and if
you take it, mark the affected rows in the registry so nobody wonders why
those cases are approximate.

## Other ambient inputs (the weather pattern)

Any other nondeterministic input a rule consumes (a feature flag service, an
inventory feed, a weather source) gets the same treatment: put it behind an
injected interface, add a pre-prod-only per-request override header
(`X-Test-<Thing>`), reject unknown values with 400. One pattern, applied
uniformly, keeps every decision table deterministic.
