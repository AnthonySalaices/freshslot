---
# Path-scoped rule stub (EXAMPLE — hivemind-drop generates real ones from
# the repo scan; delete this file once you have real rules).
# `paths:` scopes the rule: it loads only when the session touches
# matching files. Keep each rule file to the local law for its paths.
paths:
  - "src/test/resources/decision-tables/**"
---

Decision-table CSVs follow the column contract in
`docs/context/service.md`: `caseId` and `description` first, inputs next
and unprefixed, every expected-outcome column last and prefixed
`expected`. Executors stay thin — if a table seems to need executor
changes to run, reject the table, not the executor.
