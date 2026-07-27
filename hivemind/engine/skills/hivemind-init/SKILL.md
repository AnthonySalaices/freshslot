---
name: hivemind-init
description: One-time ecosystem interview that fills a team instance's map.md — the service table plus the cross-service invariants section. Run once per team by a designated member after copying the template.
---

# hivemind-init — seed the ecosystem map

**Use when:** a team has just copied `hivemind/template/` into their new
instance repo and `map.md` is still the empty skeleton. Run once, by one
designated team member who can answer (or knows who to ask) for every
service. Expect ~10 minutes per service; do them in one sitting if possible
so the "talks to" columns cross-check each other.

**Gather first:** the list of service names in scope, and access to whoever
holds tribal knowledge about recent incidents.

## Part 1 — the service interview (per service, ~10 min)

Ask exactly these five questions per service. Push back on long answers —
the map is a router, not documentation:

1. **What does this service own, in one sentence?** If the answer needs two
   sentences, it's two rows or the sentence isn't found yet. Keep asking
   "so what is it *for*?" until it fits.
2. **What does it call synchronously?** (Other services in the map, plus
   notable external dependencies.)
3. **What does it emit and consume asynchronously?** Topics/queues/events,
   by name.
4. **Where is the repo?** One link.
5. **Which team owns it?** One name.

Fill the `map.md` service table **mechanically** from the answers — one row
per service, no editorializing, no extra columns. If two services' "talks
to" answers disagree (A says it calls B; B has never heard of A), record
both and flag the disagreement to the interviewee instead of silently
picking one — a map that starts with a known lie rots on day one.

## Part 2 — seed the cross-service invariants

When the table is full, ask the one question that surfaces real invariants:

> **"What are the last three incidents or near-misses where two services
> disagreed about something?"**

Not "what are your invariants" — nobody answers that well. Incidents are
concrete. For each answer, write one entry in the "Cross-service
invariants" section:

- one sentence stating the invariant (what must stay true across which
  services);
- one reference link (postmortem, ticket, PR — whatever exists). An
  invariant with no reference is an opinion; park it in the interview notes
  and only promote it when someone finds the receipt.

Three is the floor, not the target — keep going while the interviewee has
incidents to name.

## The hard cap

**Ecosystem-level context stops here.** The map is the service table plus
the invariants section — nothing else. Per-service depth (endpoints, rules,
gotchas, test lore) belongs in each service repo's `docs/context/`, placed
there by `hivemind-drop` and grown by `hivemind-wrapup`. If an interviewee
offers a great service-specific fact, save it in a note for that repo's
drop session; do not widen the map. (Inherited from the v1 prompt library's
audit discipline: work one area at a time — a whole product in one pass
produces mush.)

## Finishing

- Set the map sheet's `reviewed_at` frontmatter to the instance repo's
  current commit SHA (see `engine/CONTRACT.md`).
- Open a PR with the filled map; the interviewees are the reviewers. Their
  approval is the map's first verification.
