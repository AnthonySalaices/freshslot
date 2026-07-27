# 03 — Registry operations

**Use when:** the suite exists and you're operating it. Four recurring ops,
each a self-contained prompt with exact inputs and an exact output format.
All registry output must be in this repo's registry format — the constrained
YAML subset that `scripts/validate_registry.py` parses (wrapper `schema:` +
`tests:` keys, one flat mapping per entry, fields `id, description, source,
decision_table, tests, tier, status, last_verified`, single-line scalars,
`tests` as the only nested list; open `test-registry.yaml` itself for the
concrete shape) — and must pass the validator unchanged.

Deterministic checks stay with the scripts (`validate_registry.py` gates,
`report-generator/generate.py` reports). These prompts cover the judgment
half: proposing entries, assessing impact, narrating, and triaging.

---

## Op 1 — Sync check (propose the fix, not just the finding)

Run `python3 scripts/validate_registry.py` first. If it fails, paste its
output; the op turns findings into ready-to-paste fixes.

```text
You are reconciling a deploy-gating test registry with its codebase.

INPUTS:
1. The current test-registry.yaml (below).
2. The validator's failure output (unregistered tests and/or dangling refs).
3. For each unregistered test: its source file's class javadoc and method
   code (below).

For EVERY unregistered test, propose a fix: either (a) add its FQCN#method to
an EXISTING entry whose description it genuinely evidences, or (b) a complete
NEW entry — id following the existing scheme [ID_PREFIX]-[FEATURE]-[NNN],
one-sentence description of the guarded behavior (not the test mechanics),
source pointing into [RULES_DOC_PATH], decision_table path or null, tier one
of smoke|regression|parity (`drift-demo` is reserved for a deliberately-failing
tooling demo — never assign it to a real test), status active,
last_verified [TODAY].
For every dangling ref: say whether the test was renamed (propose the rename)
or deleted (propose removing the ref, or deprecating the entry if it loses
its last test — never silently delete an entry).

OUTPUT FORMAT — exactly two sections:
## Proposed registry changes
One YAML code block per change, in the registry's exact format, with a
one-line justification comment above each.
## Cannot resolve
Tests/refs where the right entry is genuinely ambiguous, each with the
specific question a human must answer.

=== test-registry.yaml ===
[PASTE]
=== validator output ===
[PASTE]
=== unregistered test sources ===
[PASTE]
```

---

## Op 2 — PRD diff (spec changed; what must change here?)

```text
A product requirement changed. Assess the blast radius on the gating suite.

INPUTS:
1. The requirement change: OLD text and NEW text (below).
2. The current test-registry.yaml (below).
3. Every decision table whose feature plausibly overlaps (below).

OUTPUT FORMAT — exactly three sections:
## Impact table
Markdown table: registry entry id | verdict (UNAFFECTED / ROWS-CHANGE /
ROWS-ADDED / ENTRY-OBSOLETE / NEW-ENTRY-NEEDED) | which decision-table rows
(caseIds) | why, quoting the changed PRD words.
## Decision-table edits
Per affected table, a CSV code block containing ONLY changed/added rows in
the table's exact column layout (expected* columns last), plus a list of
caseIds to delete. Never renumber surviving caseIds.
## Registry edits
YAML code block(s) in the registry's exact format: new entries, description
updates, entries to set status: deprecated. Reset last_verified to null? No —
keep the old date; verification dates are updated only by green runs.

Rule: if the change contradicts an unchanged requirement elsewhere in the
inputs, STOP after the impact table and raise the contradiction instead of
emitting edits.

=== requirement change ===
OLD: [PASTE]
NEW: [PASTE]
=== test-registry.yaml ===
[PASTE]
=== candidate decision tables ===
[PASTE]
```

---

## Op 3 — Coverage report (numbers → narrative)

Generate the dashboard first (`report-generator/generate.py`); this op turns
its payload into prose for people who won't open it.

```text
Write the coverage narrative for [SERVICE_NAME]'s deploy gate, audience
[AUDIENCE, e.g. "engineering leadership, monthly"].

INPUTS:
1. The dashboard's embedded JSON payload (below) — fields: summary
   (tests/byTier/requirements), requirements[] (id, feature, state, stale,
   quarantined, tests), features[] (coveredPct, passingPct, gaps), orphans[],
   risk (gaps/stale/deprecated).
2. OPTIONAL: the previous period's payload for trend.

OUTPUT FORMAT — markdown, max one page:
## Headline
One sentence: gate green or red, N of M requirements passing, direction vs
last period.
## By feature
Table: feature | requirements | covered% | passing% | change vs last period |
one-line comment ONLY where covered%<100, passing%<100, or it moved.
## Risks
Bullets, worst first: failing requirements (with the failing caseId and
message), coverage gaps, stale/quarantined entries (with days), unregistered
tests. Every bullet names an owner-actionable next step.
## Not in the numbers
Anything the payload cannot show (e.g. NOT-RUN parity entries because only
one deployment exists) so readers don't over-trust the percentages.

Rules: never average away a red (one failing requirement is a headline, not a
rounding error); quote ids verbatim; no adjectives without a number.

=== dashboard payload ===
[PASTE]
=== previous payload (optional) ===
[PASTE]
```

---

## Op 4 — New-test intake (PR adds tests; make the registry true)

```text
A pull request adds or changes integration tests. Produce the registry and
decision-table updates that make the PR mergeable (CI runs
validate_registry.py, which fails on any unregistered *IT method).

INPUTS:
1. The PR diff, tests only (below).
2. The current test-registry.yaml (below).
3. Any decision table the diff touches (below).

OUTPUT FORMAT — exactly three sections:
## Registry updates
YAML code block(s), registry's exact format: new entries and/or FQCN#method
additions to existing entries. Tier by evidence: journey-critical fast checks
= smoke (rare — justify), cross-deployment comparisons = parity, everything
else = regression; never `drift-demo` (reserved for the deliberate-failure
demo). status: active, last_verified [TODAY], source pointing
into [RULES_DOC_PATH] (scattered PRDs instead of one rules doc? either point
each entry at its PRD section, or — better — consolidate the prompt-01 audit
output into a business-rules.md equivalent as a migration byproduct and point
there), decision_table set iff the test is a @CsvFileSource
executor.
## Decision-table deltas
If the diff adds parameterized cases inline that belong in a table, emit the
rows (table's exact column layout) and say the test should read them from the
CSV instead — inline case data in executors is a smell in this pattern.
## Review flags
Bullets: tests asserting nothing observable, tests with retries/sleeps (the
pattern allows exactly one retry, in the health check), tests sharing mutable
data with others (parallelism hazard: [UNIQUENESS_STRATEGY]), duplicate
coverage of an existing caseId.

=== PR diff (tests) ===
[PASTE]
=== test-registry.yaml ===
[PASTE]
=== touched decision tables ===
[PASTE]
```
