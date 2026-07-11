# 02 — Build the suite from this reference

**Use when:** standing up an `api-tests/`-style deploy-gating module against a
real service, mirroring this repo's architecture instead of re-deriving it.

**Gather first:**

- Your service's endpoint list and error envelope shape.
- The Maven coordinates of your service's **published contract jar** (the DTO
  artifact your service's own build releases) — in this reference the `dto/`
  package is simulated in-tree; in your suite it must be a real dependency.
- Real environment facts: base URLs per env, the *names* of the env vars that
  hold credentials (never the secrets), a health/liveness path.
- The decision tables you accepted from prompt `01`.

---

## The prompt

```text
You are building a deployment-gating, black-box API test module for
[SERVICE_NAME], replicating the architecture of the FreshSlot reference suite
([REPO_URL]) exactly, adapted to a real service. If you can read the repo,
study the api-tests module first. If you cannot fetch URLs, I have pasted the
five reference files at the bottom — treat them as normative.

TARGET SERVICE FACTS:
- endpoints: [LIST: METHOD PATH — purpose, e.g. "GET /v1/things?x=… — list"]
- error envelope: [SHAPE, e.g. {"error":{"code","message"}} + code list]
- health endpoint: [PATH]
- environments: [NAME → BASE_URL pairs]; credentials arrive via the env vars
  [ENV_VAR_NAMES] (the yaml stores the names, never values)
- contract jar: [GROUP:ARTIFACT:VERSION] (DTOs come from THIS artifact — do
  not hand-write DTOs). NO CONTRACT JAR? (common outside Boot shops) — use the
  degraded mode this reference itself demonstrates: thin hand-written DTO
  records in-tree (`@JsonIgnoreProperties(ignoreUnknown = true)`, see the
  `dto/` package and its package-info for the documented blind spot), and
  compensate by pinning MORE endpoints with raw JSON schemas
  (`additionalProperties:false`), not just the 2–3 integration-critical ones.
- auth: the reference's spec factory assumes one bearer token from an env var.
  A different scheme (cookie session, API key, mTLS, signed requests) belongs
  in the SAME single seam — the base request-spec factory — and the yaml still
  stores env-var NAMES only, never values.
- time-based rules and how tests control "now": [CLOCK_STRATEGY — e.g. a
  pre-prod X-Test-Clock header behind a profile, or relative-time computation]

BUILD, in this order, mirroring the reference piece for piece:

1. pom.xml — Java 21 (maven-compiler-plugin release=21), enforcer requiring
   JDK 21+/Maven 3.9+, JUnit 5, maven-failsafe-plugin bound to
   integration-test+verify with **/*IT.java, REST Assured, AssertJ, jqwik,
   the contract jar from above. Tier selection = failsafe's native -Dgroups;
   deliberately-failing demo tags (if any) excluded by default via an
   excludedGroups property.
2. Env switching — src/test/resources/env/[ENV].yaml per environment with
   baseUrl, parityBaseUrl, timeouts (5s connect / 10s read), and
   credentials.<name>EnvVar entries; a loader keyed on -Denv with a helpful
   failure listing available envs.
3. Base plumbing — a spec factory applying base URL, timeouts, auth header
   when the credential env var is set; a pre-suite health check against
   [HEALTH PATH] with retry/backoff, memoized per base URL. THIS IS THE ONLY
   RETRY IN THE MODULE: functional calls never retry.
4. Parallel execution — junit-platform.properties (concurrent, fixed
   parallelism) and a unique-id helper so every test owns its data outright:
   [UNIQUENESS_STRATEGY — what your domain's equivalent of "a fresh ZIP owns
   its slots" is].
5. Packages by domain capability — [CAPABILITY_PACKAGES, e.g. pricing/,
   fulfillment/] — one thin @ParameterizedTest + @CsvFileSource executor per
   decision table (tables pasted below), display name "[{0}] {1}".
6. Raw-JSON schema pins for the 2–3 most integration-critical responses
   (additionalProperties:false, all fields required) that BYPASS the contract
   jar — DTOs ignore unknown/missing fields, so they are blind to field
   renames; the schemas are not.
7. jqwik invariants for: [INVARIANTS, e.g. "resource is never over-allocated",
   "failed mutation leaves prior state intact"] — tagged into the regression
   tier, bounded tries.
8. (Single deployment, no migration in flight? SKIP this step and omit
   `parityBaseUrl` from every env yaml — parity registry entries then simply
   read NOT-RUN. The pom's `drift-demo` exclusion is harmless to keep.)
   Parity mode — a verifier firing one identical request at baseUrl and
   parityBaseUrl, deep-diffing JSON minus an ignore-list of generated fields
   [IGNORE_FIELDS, e.g. ids, timestamps]; tier "parity".
9. test-registry.yaml at repo root — schema fields per entry: id, description,
   source, decision_table (path or null), tests (list of FQCN#method), tier,
   status (active|quarantined|deprecated), last_verified — fully populated,
   plus the reference repo's scripts/validate_registry.py adapted only in its
   TESTS_ROOT path.
10. CI workflow — build; start/await the target [OR deploy step]; smoke tier;
    full regression; parity; registry validation. Report-only steps (e.g. a
    coverage dashboard) run with if: always() and never gate.
11. Coverage dashboard — copy `report-generator/` from the reference
    UNMODIFIED: it consumes only Failsafe XML + your adapted
    test-registry.yaml, and it never gates (exit code = generation success
    only). Publish it from CI with `if: always()` — the report matters most
    on red runs.

RULES:
- Black box only: base URL in, assertions on responses out. No app internals,
  no shared fixtures, no sleeps, no retries outside the health check.
- Every test method must appear in test-registry.yaml (the validator enforces
  both directions).
- Decision-table CSVs are used verbatim as given below — if a table seems to
  need executor cleverness, stop and say so instead of coding around it.
- Emit complete files, one code block per file, path as the first line.

=== ACCEPTED DECISION TABLES ===
[PASTE CSVs FROM PROMPT 01]

=== REFERENCE FILES (paste these five if the assistant cannot fetch the repo) ===
--- api-tests/pom.xml ---
[PASTE]
--- api-tests/src/test/resources/env/local-v1.yaml ---
[PASTE]
--- api-tests/src/test/java/dev/freshslot/tests/http/Api.java ---
[PASTE]
--- api-tests/src/test/java/dev/freshslot/tests/cutoffrules/CutoffRulesIT.java ---
[PASTE]
--- api-tests/src/test/resources/decision-tables/cutoff-rules.csv ---
[PASTE]
```

---

## Reviewing the output

- Build it against a real environment immediately; the reference's phased
  discipline applies — get ONE smoke IT green before accepting the rest.
- Check the health check is genuinely the only retry, and that timeouts made
  it into the spec factory, not just the yaml.
- Run the adapted validate_registry.py: the emitted registry must pass with
  zero edits.
- The five pasted files are the contract for "mirroring": diff the generated
  module's structure against them before reviewing test logic.
