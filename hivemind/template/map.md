---
# reviewed_at is set by hivemind-init when the map is first filled, and
# bumped by hivemind-audit thereafter (full commit SHA of this instance
# repo — see the engine's CONTRACT.md).
reviewed_at: REPLACE_ME
---

# Ecosystem map

One row per service. The one-sentence "Owns" rule is strict: if it needs
two sentences, it's two rows or the sentence isn't found yet. Per-service
depth does NOT go here — it lives in each service repo's `docs/context/`.

| Service | Owns (one sentence) | Talks to | Repo |
|---|---|---|---|
| `freshslot-slots` *(EXAMPLE — delete)* | Delivery/pickup slot inventory: availability, cutoffs, capacity, reservations. | sync → `freshslot-stores`; async → emits `reservation-events`, consumes `store-hours` | github.example/grocer/freshslot-slots |

Owning team goes in the row if teams differ per service; drop the mention
if one team owns everything.

## Cross-service invariants

<!--
Entries come from the hivemind-init interview question: "what are the last
three incidents or near-misses where two services disagreed about
something?" Each entry is:

- One sentence: what must stay true, across which services.
  Reference: <link to the postmortem / ticket / PR that proves it matters>

An invariant with no reference link is an opinion — park it in interview
notes until someone finds the receipt.

EXAMPLE (delete):
- A cancelled reservation releases slot capacity exactly once, no matter
  how many services observe the cancellation event.
  Reference: github.example/grocer/postmortems/2026-03-double-release.md
-->
