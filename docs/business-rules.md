# FreshSlot business rules

The normative rule set for the fictional FreshSlot slot-scheduling API. Every entry in
`test-registry.yaml` names one of these sections as its `source`; the decision tables
in `api-tests/src/test/resources/decision-tables/` encode these rules row by row.

## Service catalog

- Slots are hourly, on the hour, **08:00–20:00 local time** (13 per day, per ZIP, per service type).
- Slot identity is deterministic and public: `slot-<date>-<zip>-<serviceType>-<HH>`
  (e.g. `slot-2026-03-03-60601-DELIVERY-08`).
- Service types: `DELIVERY` and `PICKUP`.
- Timezone is derived from the ZIP prefix: `0–3` → America/New_York, `4–7` → America/Chicago,
  `8` → America/Denver (except `85…` → America/Phoenix, which observes no DST), `9` → America/Los_Angeles.

## Cutoff windows

- An order must be placed **at least N hours before slot start, in the slot's local timezone**:
  DELIVERY N=2, PICKUP N=1.
- The boundary is inclusive: placing an order exactly at `start − N h` succeeds; one second
  later it is rejected with `CUTOFF_PASSED` (422).
- Slot listings only offer slots whose cutoff has not passed.

## Capacity limits

- Default capacity is **3 per slot**. The 08:00 slot each day is a low-capacity "flash" slot
  with capacity **1**.
- A booking beyond capacity is rejected with `SLOT_FULL` (409). Full slots are not listed
  as available.
- Cancelling releases the slot's capacity exactly once (cancel is idempotent).

## Customer tier horizon

- `STANDARD` customers may book at most **3 days ahead**; `PREMIUM` at most **7 days ahead**
  (both inclusive), measured from "today" **in the slot's local timezone**.
- Violations are rejected with `HORIZON_EXCEEDED` (422). Tier affects only the horizon —
  never cutoffs or capacity.
- Slot listings extend to the maximum (premium) horizon.

## Holiday blackouts

- No slots exist on blackout dates: **2026-11-26, 2026-12-25, 2027-01-01, 2027-07-04**.
- Listings return an empty `slots` array with `"blackout": true`; reservations are rejected
  with `BLACKOUT_DATE` (422); capacity lookups return `SLOT_NOT_FOUND` (404).

## Rescheduling

- `PUT /v1/reservations/{id}/reschedule` validates the target slot under **all** booking rules
  (existence → blackout → horizon → cutoff → capacity, in that precedence order), using the
  **reservation's** customer tier.
- **Reschedule preserves the original on failure**: if the target is invalid for any reason,
  the reservation keeps its original slot, stays `CONFIRMED`, and no capacity moves on either
  slot. A reschedule is all-or-nothing.
- On success the reservation keeps its id, moves atomically (old slot released, new slot
  consumed), and records the previous slot in `rescheduledFrom`.
- Rescheduling to the same slot is an idempotent no-op. Cancelled reservations cannot be
  rescheduled (`RESERVATION_CANCELLED`, 409).

## Error model

All errors use one envelope: `{"error": {"code": "...", "message": "..."}}` with codes
`VALIDATION_ERROR` (400), `SLOT_NOT_FOUND` / `RESERVATION_NOT_FOUND` (404),
`SLOT_FULL` / `RESERVATION_CANCELLED` (409), `CUTOFF_PASSED` / `HORIZON_EXCEEDED` /
`BLACKOUT_DATE` (422).

## Contract surfaces

The three most integration-critical responses — slot listing, the reservation resource, and
capacity — are additionally pinned by raw JSON Schemas (`api-tests/src/test/resources/schemas/`)
that assert exact field names, types, and `additionalProperties: false`, independent of the
DTO bindings.

## Deployment parity

Any two deployments given the same request (same pinned clock, same untouched slot) must
answer identically except for generated ids and server-set timestamps. The v2 stub violates
this on purpose on the capacity endpoint (`reserved` → `reservedCount`) to demonstrate
detection.
