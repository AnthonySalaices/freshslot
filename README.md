# FreshSlot — a deployment-gating, black-box API test suite (reference implementation)

A complete, runnable reference for a pattern: **an independent Java test suite that
decides whether a deployed API build is allowed to ship**, driven by decision tables,
verified for cross-deployment parity, and inventoried in a machine-checked test registry.

The domain is fictional on purpose. **FreshSlot** is an online-grocery slot-scheduling
API (delivery/pickup windows, capacity, cutoffs, customer tiers, holiday blackouts) —
rich enough to need real rule coverage, small enough to read in an afternoon. Swap in
your own API and keep the machinery.

```
├── stub-server/   Deterministic implementation of the FreshSlot API (Javalin).
│                  Exists so the suite runs green out of the box, and so parity
│                  mode has two targets: v1, and v2 with one deliberate contract drift.
├── api-tests/     THE POINT OF THE REPO — the black-box gating suite.
├── docs/business-rules.md      The normative rule set the tables encode.
├── test-registry.yaml          Source of truth: every test, registered and described.
├── scripts/validate_registry.py  CI gate: registry ⇆ codebase, both directions.
└── .github/workflows/ci.yml    The whole gate, wired end to end.
```

## Quickstart — three commands to green

Requires JDK 21+ and Maven 3.9+ (enforced by the build).

```bash
mvn -B package            # build both modules
scripts/start-stubs.sh    # start v1 on :8081 and v2 on :8082
mvn -B -pl api-tests verify -Dgroups=smoke
```

Then go wider:

```bash
mvn -B -pl api-tests verify -Dgroups=regression                              # everything
mvn -B -pl api-tests verify -Dgroups=parity                                  # v1 vs v2
mvn -B -pl api-tests verify -Dgroups=drift-demo -DexcludedGroups=none        # FAILS by design — see below
python3 scripts/validate_registry.py                                          # registry gate
```

(Plain `mvn verify` with no `-Dgroups` runs every green tier; the deliberately failing
`drift-demo` tag is excluded by default in the pom and only runs when requested.)

The stubs also run under Docker: `docker compose up --build`.

## Why this pattern

**Black-box deploy gating.** Unit tests tell you the code you wrote does what you meant.
They cannot tell you that the *artifact you deployed*, with its real config, wiring, and
middleware, honors the business contract. This suite talks to a base URL and nothing
else — no test hooks into internals, no shared database fixtures — so a green run means
"this deployment behaves correctly from where the clients stand", which is exactly the
question a release pipeline needs answered. The same suite runs against localhost, a
staging cluster, or a canary: only `-Denv=<name>` changes.

**Decision-table-driven coverage.** The business rules live in CSVs
(`api-tests/src/test/resources/decision-tables/`), one per feature, one row per decided
case — happy, negative, boundary, and timezone-edge rows, inputs on the left, `expected*`
columns on the right. The `@ParameterizedTest` methods are thin executors; the table is
the specification. This keeps rule coverage reviewable by non-engineers (a PM can read
`cutoff-rules.csv` and spot the missing case), makes gaps visible as missing rows rather
than missing code, and turns "what do we cover?" into a diff-able artifact.

**Parity verification for migrations.** When you rewrite, replatform, or upgrade a
service, the question isn't "is v2 correct?" but "does v2 answer *identically* to v1?"
Parity mode fires one identical request at both deployments and deep-diffs the JSON,
ignoring only a configured list of legitimately instance-specific fields (generated ids,
server timestamps). The repo ships the failure you're buying it for: the v2 stub renames
one field on one endpoint, and `ParityDriftDemoIT` catches it with a field-level diff —
CI runs that test and asserts it goes red.

**The registry as source of truth.** `test-registry.yaml` maps every test method to the
business rule it guards, its decision table, tier, and status. It's not documentation
that rots: `scripts/validate_registry.py` (stdlib-only Python) fails CI if any `*IT`
method is unregistered or any entry points at a test that no longer exists. When an
auditor, a new teammate, or an incident review asks "what exactly does the gate check?",
the answer is one grep-able file that is provably in sync with the code.

## The pieces

### Test tiers

Tests carry JUnit `@Tag`s; Maven Failsafe's native `-Dgroups` selects the tier.

| tier | question it answers | when |
|---|---|---|
| `smoke` | Is the deployment alive and able to serve one full customer journey? | every deploy, first |
| `regression` | Does every business rule hold? (tables, lifecycles, schemas, invariants) | every deploy, after smoke |
| `parity` | Do two deployments answer identically? | migrations, canaries |
| `drift-demo` | The deliberately failing parity demo — never part of a green tier | on purpose only |

### Environment switching

`-Denv=<name>` loads `api-tests/src/test/resources/env/<name>.yaml`: base URL, parity
base URL, timeouts, and the **name** of the environment variable holding the credential —
the YAML never contains secrets. `local-v1` / `local-v2` point at the two stubs; add
`staging.yaml` with your real URLs and nothing else changes.

### The DTO package and why raw JSON schemas exist beside it

`dev.freshslot.tests.dto` simulates the "shared contract jar". In the real-world version
these DTOs come from the application's own released artifact, not from this repo — the
suite compiles against the contract the service actually shipped. That's convenient and
type-safe, and it has a blind spot the industry keeps rediscovering: **DTO-jar
contract-drift blindness**. Client bindings ignore unknown fields and default missing
ones, so when a producer renames `reserved` to `reservedCount`, every DTO-based
assertion still passes — the DTO just quietly reports `reserved = null/0`. Consumers
break in production while the gate stays green.

So the three integration-critical responses (slot listing, reservation, capacity) are
*also* pinned by raw JSON Schemas (`resources/schemas/`, `additionalProperties: false`,
all fields required) that bypass the DTOs entirely. Try it:
`mvn -B -pl api-tests verify -Denv=local-v2 -Dit.test=Capacity*` — the DTO-based
capacity tests stay green against the drifted v2, while
`ContractSchemasIT#capacityMatchesRawSchema` goes red. Two or three schema pins per
service is cheap insurance; you do not need one per endpoint.

### Property-based invariants (jqwik)

Decision tables enumerate decided cases; properties assert what must hold for *any*
input. Three invariants run as `@Property` tests alongside JUnit in the same tier:

- **Capacity is never exceeded** — no booking pressure can overbook a slot or break
  `remaining = capacity − reserved` (`CapacityInvariantIT`).
- **The cutoff is always enforced, in every timezone** — the test recomputes the verdict
  from the slot's own zone; UTC-naive implementations surface as counterexamples
  (`CutoffInvariantIT`).
- **A failed reschedule never orphans the original reservation** — across every failure
  mode, the customer keeps their slot and no capacity leaks (`RescheduleInvariantIT`).

### Health check and timeouts — the only retry in the repo

Before the first request to any base URL, a memoized health probe retries
`GET /health` with exponential backoff (~20s budget). That is the **only** retry
anywhere: waiting for an environment to come up is legitimately eventually-consistent,
but retrying functional calls converts real defects into flakiness, which is fatal for
a gate people must trust. HTTP timeouts are aggressive (5s connect / 10s read, per env
yaml) — a gating suite should fail fast, not hang a pipeline.

### Parallelism and test data

The whole suite runs concurrently (`junit-platform.properties`, fixed parallelism 8).
That's safe because every test generates unique identifiers (`support/Ids`): slots are
keyed by ZIP, and each test draws a fresh ZIP from a non-repeating sequence, so no two
tests ever share a slot or a reservation. Suite wall-clock against the local stubs is a
few seconds.

## How this maps to a real-world setup

| in this repo | in production use |
|---|---|
| `stub-server` | your actual deployed service (the stub exists only so this repo is self-contained) |
| `dto/` package in-tree | the service's published contract jar, consumed as a versioned dependency |
| `X-Test-Clock` header | a pre-production time-travel hook, or tests that compute request times relative to the real clock (the header is a stub affordance; see `TestClocks`) |
| `env/local-v1.yaml` | one yaml per real environment (dev, staging, canary, prod-readonly) |
| stubs started by CI | the deployment being gated, already running |
| v2's deliberate drift | the next release candidate / the rewrite you're migrating to |
| `credentials.apiTokenEnvVar` | the env-var name your CI secret store populates |

Notes for adopters, encoding choices made here: cutoff and horizon boundaries are
inclusive; rule precedence is existence → blackout → horizon → cutoff → capacity;
blackout dates and the flash-slot capacity are fixed stub constants documented in
`docs/business-rules.md`. Every decided behavior lives in that file — if your API
differs, edit the tables, not the executors.

## CI

`.github/workflows/ci.yml` runs the full gate on every push/PR: build both modules →
start v1+v2 → smoke → regression → parity (drift demo excluded) → **assert the drift
demo fails** → registry validation. A red drift-demo step is the pipeline proving the
parity tooling works.

## License

[MIT](LICENSE). Fictional domain, no proprietary content — fork it, gut FreshSlot, keep
the pattern.
