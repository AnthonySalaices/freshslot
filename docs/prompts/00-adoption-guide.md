# Adoption Guide — using this reference to gate a real service

This folder contains everything needed to replicate this repo's pattern against
your own API using an LLM assistant (internal wrapper, CLI agent, or chat).
The prompts are ordered; this page is the end-to-end playbook. For the folder
map, the inventory tool's usage, and the decision-table CSV conventions —
which are canonical there — see [README.md](README.md).

## What lives where

- **[README.md](README.md)** — the folder map, the `inventory_gherkin.py`
  usage, and the one non-negotiable CSV rule.
- **[01-prd-coverage-audit.md](01-prd-coverage-audit.md)** — turn PRDs + a
  legacy test suite into a requirement inventory, coverage matrix, gap list,
  and decision tables in this repo's CSV format.
- **[02-build-suite-from-reference.md](02-build-suite-from-reference.md)** —
  replicate `api-tests/` against your real service: your contract artifact,
  your environments, your endpoints.
- **[03-registry-operations.md](03-registry-operations.md)** — the four
  recurring operations against `test-registry.yaml` once the suite exists
  (sync check, PRD diff, coverage report, new-test intake).
- **[04-target-app-hooks.md](04-target-app-hooks.md)** — what the service
  under test must provide (health endpoint, the `X-Test-Clock` hook with
  plain-Spring wiring, error envelope, data-isolation affordance). Wire these
  BEFORE generating tests.
- **[05-cucumber-to-tables-worked-example.md](05-cucumber-to-tables-worked-example.md)**
  — one Gherkin scenario walked through inventory → audit → decision table →
  retirement, including the retirement rules. The antidote to 1:1 scenario
  porting.

The prompt files in this folder are canonical. If any external copy of these
prompts disagrees with this folder, this folder wins.

## Order of operations

1. **Pin your reference.** Use this repo at a release tag (first one:
   `v1.0.0`), never `main` — your generated suite should trace to an
   immutable pattern. If your assistant can't fetch URLs, prompt 02 embeds a
   five-file fallback (`api-tests/pom.xml`, `env/local-v1.yaml`,
   `http/Api.java`, `CutoffRulesIT.java` and its `cutoff-rules.csv`): paste
   those and you have ~90% of the pattern.
2. **Inventory the legacy suite.** If a Cucumber/Gherkin suite exists, run
   `python3 scripts/inventory_gherkin.py <features-dir> > gherkin-inventory.yaml`
   (`--format csv` and `--tag <tag>` are available) and keep the output —
   prompt 01 consumes the inventory, never raw `.feature` files.
3. **Run prompt 01 per feature area**, not across all PRDs at once. Merge the
   resulting matrices; the decision-table CSVs must match
   `api-tests/src/test/resources/decision-tables/` column conventions exactly
   (the rule set is in [README.md](README.md)).
4. **Run prompt 02** to stand up the suite in a new repo, pasting prompt 01's
   CSVs where it asks. Its review discipline applies verbatim: get ONE smoke
   IT green against a real environment before accepting the rest, and review
   the first generated IT class hard — it becomes the template for everything
   after.
5. **Wire the pipeline gate**: `mvn -B -pl api-tests verify -Denv=<env>
   -Dgroups=smoke` on every deploy, full `-Dgroups=regression` after smoke (as
   this repo's CI does on every push; nightly is the floor if your suite grows
   slow), `scripts/validate_registry.py` in the same stage. Keep the
   deliberately-failing parity drift demo (`drift-demo` tag) excluded from
   green tiers, as this repo's pom does by default. **Single deployment, no
   migration?** Skip parity entirely (prompt 02 step 8 and `parityBaseUrl`);
   the drift-demo machinery is likewise migration-only. Publish the coverage
   dashboard from the same stage with `if: always()` (prompt 02 step 11).
6. **Run prompt 03** to set up the recurring registry operations once the
   pattern is stable, and adopt its runbook cadence (sync check on PRs, PRD
   diff on requirement changes, coverage report per sprint).

## Wrapper constraints (corporate assistants, paste-only workflows)

The prompts assume nothing about tooling, but context windows are the binding
constraint in a wrapper. Chunk every input: prompt 01 per feature area (it
says so for quality reasons — token budgets make it mandatory), prompt 03's
sync check per module and PRD diff per changed requirement, and paste the
gherkin inventory rather than `.feature` files (that is what it is for — it is
~10x smaller). If the assistant cannot read this repo directly, prompt 02's
five-file fallback plus one pasted decision table is the minimum viable
reference set.

**The artifacts are the memory — do not rely on session context.** Nothing in
this workflow assumes the assistant remembers previous sessions (wrappers
reset; models rotate). All state lives in machine-checked files: the decision
tables ARE the test cases, `test-registry.yaml` is the inventory of what
exists and why, the gherkin inventory is the frozen record of legacy coverage,
and prompt 01's matrix is the living gap list. To resume in a fresh session,
re-paste three things — the registry, the feature area's decision table(s),
and the remaining gap list — and continue. Treat any test case that exists
only in chat history as not existing: land it in a CSV + registry entry in
the same session it was decided, or expect to lose it.

## Operating principles (the ones that keep the gate trusted)

- **CI decides; local explains.** The pipeline run is the source of truth;
  engineers reproduce failures locally with the same env yamls and
  class-scoped runs (`-Dit.test="Capacity*"` — failsafe matches class-name
  patterns). Nobody runs full regression locally as a habit — that's CI's job.
- **Smoke stays under ~2 minutes, forever.** It's a budget, not a guideline.
  Growth goes into `regression` (or an intermediate tier), never into smoke.
- **Cases scale; methods don't.** New coverage lands as decision-table rows
  feeding existing parameterized tests. Hundreds of methods for thousands of
  cases means tables aren't being used.
- **The registry gates with the tests.** No test PR merges without its
  registry entry — `validate_registry.py` enforces it both directions.
- **One retry in the whole suite** (the pre-suite health probe in
  `http/HealthCheck.java`). Retrying functional assertions converts defects
  into flakiness and kills trust.
- **Shared-environment etiquette at scale:** tests that exhaust shared state
  (e.g. filling a slot to capacity) use per-run-unique identifiers — this
  repo's fresh-ZIP-per-test sequence is the template — so concurrent humans +
  CI don't collide.

## Migration / parity use

For a v1→v2 migration with identical contracts, the same suite is the parity
gate: identical requests to both deployments, deep-diffed with an ignore-list
for legitimately instance-specific fields (see `parity/ParityVerifier.java`).
Green parity across the full decision-table surface is the cutover sign-off
artifact.
