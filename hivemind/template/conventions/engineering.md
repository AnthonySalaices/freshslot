# Engineering conventions

> **Defaults. Delete anything that doesn't fit your team.** What survives
> is law for every agent session in every repo that imports this file —
> keep it short enough that it's all load-bearing.

## Commits and PRs

- **Conventional commits** (`feat:`, `fix:`, `chore:`, `test:`, `docs:`)
  with a scope where it helps (`feat(slots): …`).
- **The sheet rides the PR.** A PR that changes behavior in an area a
  context sheet covers includes the sheet delta in the same PR (run
  `hivemind-wrapup` before pushing). No separate docs PRs; no "docs
  later". Same discipline both ways: reviewers treat a missing sheet
  delta like a missing test.
- PRs stay small enough to review in one sitting; stacked PRs beat one
  giant one.

## Testing

- **Black-box first.** New behavior gets a test at the API boundary before
  (or alongside) unit tests of internals: base URL in, assertions on
  responses out. Tests that reach into app internals don't gate deploys.
- **Cases scale; methods don't.** Bulk coverage lands as data rows
  (decision tables, parameterized cases) feeding thin executors — if new
  coverage needs executor cleverness, reject the case format, not the
  executor.
- **One retry per suite, in the health probe.** Retrying functional
  assertions converts defects into flakiness and kills trust in the gate.
- **Tests own their data.** Mint per-run-unique identifiers; a test that
  shares mutable state with another is a parallelism incident waiting.
- Smoke tiers have a hard time budget (default: 2 minutes, forever).
  Growth goes into slower tiers, never into smoke.

## Agents and context

- Anything an agent learned that exists only in chat history does not
  exist. Land it in a sheet (via `hivemind-wrapup`) in the same session
  it was learned, or expect to lose it.
- Where the spec is ambiguous, don't invent a value: record the open
  question ("??"), then resolve via owner answer or probed de-facto
  behavior — and record which one it was, with a date.
- Sheets obey the depth rule: if the model can derive it from the code,
  delete it.

<!-- WORK-FILL: our team's copy adds stack rules, parent-pom rule, CI gate command, topic-provisioning rule -->
