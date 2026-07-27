# FreshSlot — a deployment-gating, black-box API test suite (reference implementation)

A complete, runnable reference for a pattern: **an independent Java test suite that
decides whether a deployed API build is allowed to ship**, driven by decision tables,
verified for cross-deployment parity, and inventoried in a machine-checked test registry.

The domain is fictional on purpose. **FreshSlot** is an online-grocery slot-scheduling
API (delivery/pickup windows, capacity, cutoffs, customer tiers, holiday blackouts) —
rich enough to need real rule coverage, small enough to read in an afternoon. Swap in
your own API and keep the machinery.

**Adopting this against your own service** (including replacing a legacy
Cucumber suite with an LLM assistant): start at
[`docs/prompts/00-adoption-guide.md`](docs/prompts/00-adoption-guide.md) and
pin a release tag, not `main`.

```
├── stub-server/   Deterministic implementation of the FreshSlot API (Javalin).
│                  Exists so the suite runs green out of the box, and so parity
│                  mode has two targets: v1, and v2 with one deliberate contract drift.
├── api-tests/     THE POINT OF THE REPO — the black-box gating suite.
├── report-generator/           Coverage dashboard: Failsafe XML + registry → one HTML file.
├── docs/business-rules.md      The normative rule set the tables encode.
├── docs/prompts/               Prompt library for adopting the pattern with an LLM assistant.
├── test-registry.yaml          Source of truth: every test, registered and described.
├── scripts/                    Stdlib-only Python tooling (see "Repo scripts").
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

### The coverage dashboard

Every run can be flattened into one self-contained HTML file that answers the
questions raw Failsafe XML can't: `report-generator/generate.py` (Python 3.11+
stdlib, nothing to install) merges the JUnit XML with `test-registry.yaml` and
renders five views —

- **Run Summary** — pass/fail/skip totals per tier, wall clock, executed cases vs
  test methods (each decision-table row and jqwik try counts individually);
- **Requirement Status** — every registry entry as a live PASSING / FAILING /
  NOT RUN / GAP card, failing ones sorted to the top and expanded with the failure
  message and stack inline, linked to its rule source and decision table;
- **Coverage by Feature** — covered% and passing% bars per feature (derived from
  the registry id's second segment: `FS-CUTOFF-001` → `cutoff`);
- **Parity** — the migration view: parity-tier requirements plus the drift-demo
  entry, so a v1→v2 divergence is visible as a red card here;
- **Risk & Staleness** — coverage gaps, entries not verified within
  `--stale-days` (default 30), quarantined entries, and deprecated ones.

Tests that ran but have no registry entry are never silently dropped — they land
in an **Unregistered tests** footer (registry drift; `validate_registry.py` will
fail CI on the same condition).

Local generation is two commands (stubs already up):

```bash
mvn -B -pl api-tests clean verify -Denv=local-v1     # clean: failsafe reports accumulate
python3 report-generator/generate.py \
  --reports api-tests/target/failsafe-reports \
  --registry test-registry.yaml \
  --out dist/dashboard.html --env local-v1
# open dist/dashboard.html — works from file://, no external assets
```

CI publishes it on **every** run — red or green (`if: always()`); a gating suite's
report is most needed when the gate is down. Grab the `coverage-dashboard`
artifact from any workflow run, or the GitHub Pages copy for `main` at
`https://<owner>.github.io/<repo>/`. To disable Pages publishing (e.g. your host
disallows Pages), delete the "Upload Pages artifact" step and the
`publish-dashboard` job from `ci.yml` — the artifact upload is independent and
keeps working.

**The generator never gates.** Its exit code reflects generation success only
(2 = unusable inputs); test pass/fail enforcement lives exclusively in
`mvn verify` and `scripts/validate_registry.py`. Merge semantics worth knowing:
`<error>` counts as FAILING (an infrastructure blow-up must not read as "not
run"); skipped tests make their requirement NOT RUN (a skip is not evidence);
a requirement is PASSING only if *every* linked test ran green; when the same
test appears twice, the worse outcome wins; parameterized invocations
(`method(Types)[n]`) are aggregated onto their method, which is what registry
entries reference. One caveat: "wall clock" sums Failsafe's per-suite times, so
under this suite's 8-way parallelism it overstates elapsed time — read it as CPU
time.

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

## Repo scripts

All Python 3.11+, standard library only — they run anywhere CI has a bare
`python3`, and each has a stdlib `unittest` suite run by CI.

- **`scripts/validate_registry.py`** — the registry gate: fails CI if any `*IT`
  method is unregistered or any registry entry points at a nonexistent test.
- **`report-generator/generate.py`** — the coverage dashboard (see above). Never
  gates.
- **`scripts/inventory_gherkin.py <dir> [--format yaml|csv] [--tag TAG]`** —
  compacts a legacy Cucumber suite into a paste-able inventory for LLM-driven
  coverage gap analysis. A real `.feature` corpus is too big and too noisy to
  hand to an assistant raw; this walks it and emits one structured record per
  scenario (name, file, feature, rule, tags, steps with Backgrounds folded in
  and marked, docstrings/data tables summarized, Examples row counts for
  outlines). Paste the output — not the feature files — into a coverage audit
  against this repo's decision tables; [`docs/prompts/01-prd-coverage-audit.md`](docs/prompts/01-prd-coverage-audit.md)
  is the ready-made prompt that consumes it (the folder's
  [README](docs/prompts/README.md) covers the other two: building a suite from
  this reference, and the recurring registry operations).

## Hivemind — shared agent-context architecture

[`hivemind/`](hivemind/) is a second reusable pattern hosted in this repo: a
context architecture for AI coding agents that makes what one person's agent
learns available to everyone's next session. It splits into a versioned
**engine** (frontmatter contract, init/drop/wrapup/audit skills, a CI
freshness check), a **template** teams copy once and then own, and per-team
**instances** where all the facts live — the key mechanic being that context
sheets update in the same PR as the code they describe, so they can't rot
silently. Start at [`hivemind/README.md`](hivemind/README.md); the
pre-hivemind prompt library remains live in `docs/prompts/` and is archived
verbatim under `hivemind/archive/v1/`.

## CI

`.github/workflows/ci.yml` runs the full gate on every push/PR: build both modules →
start v1+v2 → smoke → regression → parity (drift demo excluded) → **generate + upload
the coverage dashboard** (`if: always()`, so it publishes on red runs too) → **assert
the drift demo fails** → registry validation → the generator's own unit tests. A red
drift-demo step is the pipeline proving the parity tooling works. On `main`, a
follow-up job additionally publishes the dashboard to GitHub Pages.

## License

[MIT](LICENSE). Fictional domain, no proprietary content — fork it, gut FreshSlot, keep
the pattern.
