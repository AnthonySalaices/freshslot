# 05 — Worked example: retiring a Cucumber scenario into decision tables

The most common starting point: a legacy Gherkin suite that is happy-path-only
and asserts less than it appears to. This page walks ONE scenario through the
whole pipeline — inventory → audit verdict → decision table → retirement — so
the transformation is concrete before you run it at scale with prompts 01–03.
Paste it alongside prompt 01 when your assistant seems to be translating
scenarios 1:1 instead of auditing them (the #1 failure mode: a Gherkin
scenario is *evidence about coverage*, never the unit being ported).

## The input scenario (typical of what it replaces)

```gherkin
Feature: Delivery slot booking
  Scenario: Customer books a delivery slot
    Given a customer with a valid account
    And an available delivery slot tomorrow at 2pm
    When they book the slot
    Then the booking is confirmed
```

## Step 1 — what the inventory says about it

`scripts/inventory_gherkin.py` emits one record (schema `gherkin-inventory/v1`):

```yaml
- name: Customer books a delivery slot
  feature: Delivery slot booking
  file: booking.feature
  tags: []
  steps:
    - "[background] a customer with a valid account"
    - an available delivery slot tomorrow at 2pm
    - when they book the slot
    - then the booking is confirmed
  examples_rows: 0
```

## Step 2 — the audit verdict (prompt 01, steps 1–3)

Against a PRD that says *"bookings must be placed ≥2h before slot start
(inclusive); late bookings are rejected with CUTOFF_PASSED; a full slot
rejects with SLOT_FULL; capacity is N per slot"*, the matrix comes out:

| requirement | covering scenario | verdict |
|---|---|---|
| happy-path booking confirms | booking.feature: Customer books… | **PARTIAL** — asserts "confirmed", never reads the booking back or checks capacity moved |
| 2h cutoff enforced, inclusive boundary | — | **UNCOVERED** ("tomorrow at 2pm" mentions time; asserts nothing about the cutoff) |
| late booking → CUTOFF_PASSED | — | UNCOVERED |
| full slot → SLOT_FULL | — | UNCOVERED |
| capacity never exceeded under load | — | UNCOVERED |

One 4-line scenario ≠ one requirement. It *touched* five and *evidenced* half
of one. That ratio (here 10:1 rows-to-scenarios) is normal.

## Step 3 — the decision table that replaces it

```csv
caseId,description,clockUtc,slotStartLocal,serviceType,expectedStatus,expectedErrorCode
BOOK-001,Happy path: booking well before cutoff confirms,2026-03-02T15:00:00Z,14:00,DELIVERY,201,
BOOK-002,Boundary: booking exactly at the 2h cutoff is accepted,2026-03-02T15:00:00Z,11:00,DELIVERY,201,
BOOK-003,One minute past the cutoff is rejected,2026-03-02T15:01:00Z,11:00,DELIVERY,422,CUTOFF_PASSED
BOOK-004,A started slot cannot be booked,2026-03-02T15:00:00Z,09:00,DELIVERY,422,CUTOFF_PASSED
```

plus capacity rows in their own table (fill to N, N+1th rejects `SLOT_FULL`,
cancel releases exactly once) and — because the rules involve time — the
timezone/DST edge rows prompt 01's step 4 demands. The happy path survives as
**one row among many**, which is the entire point.

Lifecycle behavior the Gherkin `Then` hand-waved ("is confirmed") becomes a
plain `@Test` in the same package: book → read back → assert status AND
capacity decrement (see `SmokeIT#fullReservationLifecycle` for the shape).

## Step 4 — retirement rules

- A scenario retires only when every requirement it MENTIONS has an ASSERTS
  row or lifecycle test, listed next to it in the retirement PR ("replaced
  by BOOK-001..004, CAP-001..003, SmokeIT#lifecycle").
- Retire feature-by-feature, never big-bang: turn off the Cucumber job for a
  feature only after its decision tables run green in CI for a full cycle.
- Keep the inventory YAML in the migration PR as the audit trail of what the
  old suite actually checked. Nobody will ever ask for the `.feature` files
  back once the tables exist — but the day someone claims "the old suite
  covered this," the inventory answers it.
- No QA/non-engineer stakeholders? Then Gherkin's readability premium is pure
  cost — the CSV *is* the readable artifact (a PM can review a decision table
  row-by-row far more precisely than nested Givens).
