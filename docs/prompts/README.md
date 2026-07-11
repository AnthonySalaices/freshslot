# Prompt library

Copy-paste prompts for driving this repo's pattern with your internal LLM
assistant, against **your own service** — everything service-specific is a
`[BRACKETED PLACEHOLDER]`. Nothing here is FreshSlot-specific except the file
formats, which are the point: the prompts force the assistant to produce
artifacts this repo's tooling already understands.

| prompt | use it when | produces |
|---|---|---|
| [`01-prd-coverage-audit.md`](01-prd-coverage-audit.md) | You have PRDs/specs and (optionally) a legacy Cucumber suite, and need to know what to test | Requirement catalog → coverage matrix → gap list → **decision tables in this repo's CSV format** |
| [`02-build-suite-from-reference.md`](02-build-suite-from-reference.md) | You're standing up an `api-tests/`-style gating suite against a real service | Module skeleton: pom, env yamls, base plumbing, executors, registry — mirroring this repo piece by piece |
| [`03-registry-operations.md`](03-registry-operations.md) | The suite exists and you're operating it | The four recurring ops: sync check, PRD diff, coverage report, new-test intake — each with exact inputs and output format |
| [`04-target-app-hooks.md`](04-target-app-hooks.md) | Before generating any tests — the service under test needs its affordances | The four hooks (health, `X-Test-Clock` incl. plain-Spring wiring, error envelope, data isolation) + the no-hook fallback |
| [`05-cucumber-to-tables-worked-example.md`](05-cucumber-to-tables-worked-example.md) | Your assistant is porting Gherkin scenarios 1:1 instead of auditing them | One scenario walked end-to-end: inventory → verdicts → decision table → retirement rules |

**Order.** Adopting from scratch: `01` (decide coverage) → `02` (build the
suite around the tables) → `03` (recurring operations). If you already have a
suite and just inherited this pattern, start at `03`. The end-to-end playbook
— reference pinning, pipeline wiring, operating principles, parity use — is
[`00-adoption-guide.md`](00-adoption-guide.md).

**Before prompt 01**: if a legacy Cucumber/Gherkin suite exists, run

```bash
python3 scripts/inventory_gherkin.py <features-dir> > gherkin-inventory.yaml
```

and paste the inventory, **never raw `.feature` files** — the inventory is
complete (Backgrounds folded, tags merged, Examples counted) at a fraction of
the tokens, and its structure is what prompt 01's matrix step keys on.

## The one non-negotiable rule

Any decision table the assistant produces **must match this repo's CSV
conventions** (see `api-tests/src/test/resources/decision-tables/README.md`):

- header row first; **inputs first and unprefixed, expected outcomes last and
  every one prefixed `expected`**;
- first two columns are `caseId` (stable, e.g. `CUT-004`) and `description`;
- empty cell = "not applicable" (executors skip that assertion);
- rows cover happy, negative, boundary, and timezone/DST edges;
- no commas inside unquoted cells.

The executors (`@ParameterizedTest` + `@CsvFileSource`) stay thin and dumb on
purpose — if an assistant's output needs executor changes to run, reject the
output, not the executor. The same discipline applies to registry output: it
must satisfy `scripts/validate_registry.py` unchanged.
