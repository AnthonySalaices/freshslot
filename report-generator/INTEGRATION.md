# Wiring report-generator into the FreshSlot repo

`report-generator` merges the Failsafe JUnit XML from an integration run with
`test-registry.yaml` and emits **one self-contained HTML file** (`dist/dashboard.html`)
— inline CSS/JS, data embedded as JSON, no external assets, works from `file://`,
an artifact download, or GitHub Pages. Python 3.11+ stdlib only; nothing to install.

## Where the module sits

Copy this directory to the repo root, next to the registry:

```
freshslot/
├── pom.xml
├── test-registry.yaml
├── src/test/java/…                      # the IT suite (Failsafe)
└── report-generator/
    ├── generate.py                      # the whole tool — single file
    ├── fixtures/                        # sample run + registry (used by unit tests, demos)
    │   ├── failsafe-reports/*.xml
    │   └── test-registry.yaml
    ├── tests/test_generate.py           # stdlib unittest, no deps
    └── INTEGRATION.md                   # this file
```

`dist/` is build output — add `dist/` to `.gitignore` if it isn't already covered.

## Local usage

```bash
python3 report-generator/generate.py \
  --reports target/failsafe-reports \
  --registry test-registry.yaml \
  --out dist/dashboard.html \
  --env local
# then open dist/dashboard.html in a browser
```

Options: `--env <label>` and `--run-id <label>` show in the header chips
(run-id defaults to a UTC timestamp); `--stale-days N` sets the Risk &
Staleness threshold (default 30). Tabs are deep-linkable
(`dashboard.html#requirements`, `#coverage`, `#parity`, `#risk`).

Unit tests: `cd report-generator && python3 -m unittest discover -s tests`

## GitHub Actions step

Run **after** `mvn verify`, with `if: always()` so the dashboard is produced
precisely when it is most needed — on a red run. (Failsafe writes its XML even
when ITs fail; `mvn verify`'s non-zero exit still fails the job, the dashboard
step just runs before the job dies.)

```yaml
  integration-tests:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v4
      - uses: actions/setup-java@v4
        with: { distribution: temurin, java-version: 21, cache: maven }

      - name: Integration tests
        run: mvn -B verify

      - name: Generate requirement dashboard
        if: always()                       # report on red runs too
        run: |
          python3 report-generator/generate.py \
            --reports target/failsafe-reports \
            --registry test-registry.yaml \
            --out dist/dashboard.html \
            --env ci \
            --run-id "${{ github.run_number }}"

      - name: Upload dashboard artifact
        if: always()
        uses: actions/upload-artifact@v4
        with:
          name: requirement-dashboard
          path: dist/dashboard.html

      # -- publish to Pages (main branch only) --
      - name: Upload Pages artifact
        if: always() && github.ref == 'refs/heads/main'
        uses: actions/upload-pages-artifact@v3
        with:
          path: dist/

  publish-dashboard:
    if: always() && github.ref == 'refs/heads/main'
    needs: integration-tests
    runs-on: ubuntu-latest
    permissions: { pages: write, id-token: write }
    environment:
      name: github-pages
      url: ${{ steps.deployment.outputs.page_url }}
    steps:
      - id: deployment
        uses: actions/deploy-pages@v4
```

Notes:
- `--out dist/dashboard.html` — for Pages, either rename to `dist/index.html` in
  the generate step or link to `<pages-url>/dashboard.html` directly.
- Ubuntu runners ship Python 3.11+; no `setup-python` or `pip install` needed.
- Optional gate on registry hygiene in the same job (before `mvn verify`):
  `python3 -m unittest discover -s report-generator/tests` keeps the generator
  itself honest; the registry validator remains the gating tool for registry content.
- Exit code is **0 whenever generation succeeds**, regardless of test outcomes —
  gating stays with `mvn verify` and the registry validator. Non-zero (2) only
  for unusable inputs: missing reports dir, missing/malformed registry.

## README paragraph to add

> **Requirement dashboard.** Every CI run publishes a single-file HTML dashboard
> that merges the Failsafe results with `test-registry.yaml`: live requirement
> status (passing / failing / not run / gap), coverage by feature, v1→v2 parity
> status, and a risk view of coverage gaps and stale verifications. Grab the
> `requirement-dashboard` artifact from any run (or the Pages link for `main`),
> or build it locally with
> `python3 report-generator/generate.py --reports target/failsafe-reports --registry test-registry.yaml --out dist/dashboard.html`.
> Tests that run but aren't in the registry surface in the dashboard's
> "Unregistered tests" footer — fix registry drift when you see one.

## Decisions made (defaults you may want to revisit)

Merge semantics:
- **`<error>` counts as FAILING** (red), same as `<failure>` — infrastructure
  errors shouldn't read as "not run". The error count is shown separately in the
  Run Summary note.
- **Skipped tests → NOT RUN** for their requirement (a skip is not evidence of
  passing). The skip message is shown inline on the requirement.
- A requirement is **PASSING only if every linked test ran and passed**; any
  linked test missing from the run makes it NOT RUN (unless another linked test
  failed, which wins).
- **Duplicate testcase refs** across report files (e.g. rerun leftovers): the
  *worse* outcome is kept.
- **Feature** = second hyphen-segment of the id (`PRD-cutoff-004` → `cutoff`);
  ids without three segments fall into feature `other`.

Metrics:
- **Deprecated entries are excluded** from all counts, coverage bars, and risk
  lists; they render greyed at the bottom of Requirement Status and are listed
  in Risk & Staleness for visibility.
- **Covered % = requirements with linked tests (status ≠ gap) / active total**;
  **Passing % = PASSING / active total** (not "of covered" — a director reading
  75% should read it against everything the feature owes).
- **Stale = registry `status: stale` OR `last_verified` older than
  `--stale-days`** (default 30); the Risk table says which reason(s) apply.
- **Wall clock = sum of `<testsuite time>`** — correct for Failsafe's default
  sequential execution; under `forkCount` parallelism it overstates (it's CPU
  time, not elapsed).

Robustness:
- An unparseable XML file is skipped with a stderr warning (a torn file from a
  killed run shouldn't kill reporting); a malformed *registry* is a hard error
  (exit 2) since it's a fixed contract.
- Registry parsing is a **minimal YAML subset** on purpose: a top-level list of
  flat mappings whose only nested value is the `tests` list; comments, quoted
  scalars, and `[]` are supported. Anything fancier (anchors, multi-line
  strings, nested maps) is rejected — the registry validator enforces the same
  shape upstream.
- An empty reports directory generates a dashboard (everything NOT RUN) with a
  stderr warning, exit 0 — so a wiring mistake is visible instead of silent.
