# 01 — PRD coverage audit

**Use when:** you have product requirements (PRDs, specs, a rules wiki) and —
optionally — a legacy Cucumber suite, and you need a defensible answer to
"what does the gating suite have to cover, and what's missing today?"

**Gather first:**

1. The PRD/spec text for the feature areas in scope (paste the relevant
   sections, not whole documents). If your PRDs embed test cases or acceptance
   criteria, include them — they are requirement statements and belong in
   step 1's extraction (and step 2 must check they are *asserted* somewhere,
   not merely restated in a scenario name).
2. If a legacy Gherkin suite exists:
   `python3 scripts/inventory_gherkin.py <features-dir> > gherkin-inventory.yaml`
   — paste that inventory. Do **not** paste `.feature` files; the inventory
   already folds Backgrounds, merges tags, and counts Examples rows.
3. One existing decision table from this repo as a format anchor (e.g.
   `api-tests/src/test/resources/decision-tables/cutoff-rules.csv`).

Work one feature area at a time. A whole product in one pass produces mush.

---

## The prompt

```text
You are auditing test coverage for [SERVICE_NAME]'s [FEATURE_AREA] ahead of
adopting a decision-table-driven, black-box deploy-gating test suite.

INPUTS (pasted below):
- PRD/spec excerpts for [FEATURE_AREA].
- OPTIONAL: a structured inventory of the existing Cucumber suite (schema
  "gherkin-inventory/v1"): one record per scenario with name, file, feature,
  rule, tags, steps (backgrounds folded and marked "[background]"; docstrings
  and data tables summarized), and examples_rows for outlines.
- One sample decision table showing the required CSV output format.

Do the following four steps IN ORDER, each producing its own section:

STEP 1 — REQUIREMENT EXTRACTION.
Read the PRD excerpts and enumerate every independently-testable behavioral
requirement. For each: a stable id [REQ-PREFIX]-[feature]-[NNN], a one-sentence
statement, the PRD section it comes from, and its kind (happy path / negative /
boundary / timezone-or-clock edge / cross-cutting invariant). Requirements must
be observable at the API boundary — implementation details are out of scope.
Flag any pair of PRD statements that contradict each other instead of silently
picking one.

STEP 2 — COVERAGE MATRIX.
Cross every requirement from step 1 against the Gherkin inventory (match on
scenario names, tags, and step text — be skeptical: a scenario that mentions a
rule does not necessarily assert it; say MENTIONS vs ASSERTS). Emit a markdown
table: requirement id | statement | covering scenarios (file + name, or "—") |
verdict (COVERED / PARTIAL / UNCOVERED / CONTRADICTED-BY-TEST). If no inventory
was provided, mark everything UNCOVERED and say so.

STEP 3 — GAP LIST.
List every PARTIAL and UNCOVERED requirement, ordered by risk (money-touching
and irreversible operations first, then boundaries, then cosmetics). For each
gap say concretely what test evidence is missing (e.g. "no row exercises the
boundary exactly AT the cutoff", "negative case tested only via UI").

STEP 4 — DECISION TABLES.
For each feature with gaps, emit ONE decision table as a CSV code block in
EXACTLY this repo's format:
- header row first; input columns first and unprefixed; every expected-outcome
  column last and prefixed "expected";
- first two columns: caseId (e.g. [CASE-PREFIX]-001) and description (one
  sentence, no commas);
- empty cell = not applicable;
- include the already-covered happy path rows too (tables are the full
  specification, not a delta), and mark rows that close a step-3 gap by
  listing their caseIds beneath the table;
- rows must include: happy, negative (one per error code the feature can
  produce), boundary (exactly at each limit and one step past it), and
  timezone/DST edges where any rule involves time ([TIMEZONE_NOTES]).
Where the PRD is ambiguous, do NOT invent a value: emit the row with the
ambiguous cell as "??" and list the open question under the table.

Format constraints: no prose outside the four sections; cite PRD sections for
every requirement; never claim coverage you cannot point to a scenario for.

=== PRD EXCERPTS ===
[PASTE PRD SECTIONS]

=== GHERKIN INVENTORY (optional) ===
[PASTE OUTPUT OF scripts/inventory_gherkin.py]

=== SAMPLE DECISION TABLE (format anchor) ===
[PASTE ONE CSV FROM api-tests/src/test/resources/decision-tables/]
```

---

## Reviewing the output

- Every step-4 CSV must load in this repo's executors unchanged — same header
  discipline as `decision-tables/*.csv`. If it doesn't, reject and re-ask; do
  not adapt an executor to a malformed table.
- "??" cells and flagged contradictions are the audit's most valuable output.
  Resolution ladder, in order: (1) the PRD owner answers; (2) the DEPLOYED
  system's current behavior is the de-facto spec — probe it, fill the cell,
  and mark the row's description "(de facto, probed [DATE], confirmed by
  [OWNER])" so the value is a recorded decision, not an assumption; (3) if
  neither is available the row ships as "??" and the case is a documented
  coverage hole, never a guessed assertion. Expect non-engineer PRDs to
  produce MANY "??" cells on exact numbers (hours, limits, inclusivity) —
  that is the audit working, not failing; each answer gets pinned in a row
  once and never re-litigated.
- The step-2 verdicts are claims, not facts. Spot-check a sample of COVERED
  rows against the actual scenarios before trusting the matrix.
- Feed the accepted tables into prompt `02` (new suite) or op 4 of prompt `03`
  (existing suite intake).
