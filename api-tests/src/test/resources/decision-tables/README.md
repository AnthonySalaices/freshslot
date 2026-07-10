# Decision tables

One CSV per business feature. Each row is one decided case, executed verbatim by a
`@ParameterizedTest` + `@CsvFileSource` integration test — the CSV **is** the
specification, the test method is only the executor.

## Column convention

**Inputs come first and are unprefixed; expected outcomes come last and every one
is prefixed `expected`.** Anything the row leaves empty is "not applicable"
(JUnit maps empty cells to `null`, and the executor skips that assertion).

| column style | meaning |
|---|---|
| `caseId` | Stable id (e.g. `CUT-004`), referenced from `test-registry.yaml` and failure output |
| `description` | Human sentence: what rule facet this row pins down |
| other unprefixed | Inputs: the request the executor must build |
| `expected*` | Outcomes: status code, error code, counts, flags |

## Coverage style

Every table covers, at minimum: the happy path, negative cases (each error code the
feature can produce), boundary rows (exactly at a cutoff/horizon/capacity limit and
one step past it), and timezone edges (same UTC instant in different zones, the
2026-03-08 US spring-forward, and no-DST Phoenix).

## Determinism

Rows pin "now" via the `clockUtc` column, sent as the `X-Test-Clock` header the
stub honors. That is what makes exact DST-boundary rows repeatable forever.
Against a real deployment, replace the header with a pre-production time-travel
hook or compute request times relative to the real clock (see root README).
