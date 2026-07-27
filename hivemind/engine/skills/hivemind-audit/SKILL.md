---
name: hivemind-audit
description: Monthly drift audit — read a context sheet, read the current code it covers, and file a PR correcting anything stale. The scheduled backstop for what hivemind-wrapup misses.
---

# hivemind-audit — the monthly drift audit

**Use when:** on a monthly cadence per repo, or immediately when
`ci/check-freshness.py` flags a sheet and nobody has a wrapup in flight
for it. Wrapup catches drift at the moment it happens; the audit catches
what slipped past — refactors that skipped wrapup, upstream changes,
sheets that were wrong from the start.

**Gather first:** the output of `ci/check-freshness.py` for the repo (start
with the flagged sheets; audit clean ones last).

## Per sheet, in order

1. **Read the sheet in full.** Note every concrete claim it makes: names,
   paths, values, behaviors, "X calls Y", "test T asserts R".
2. **Read the code it covers** (the `covers` globs) at current HEAD. For
   each claim, reach a verdict — the v1 coverage-audit discipline applies,
   claims are not facts until checked:
   - **TRUE** — still accurate, leave it;
   - **STALE** — was true, isn't; correct it in place;
   - **UNVERIFIABLE** — refers to something that no longer exists or that
     you cannot check from this repo; rewrite it as a pointer to where the
     truth lives, or delete it;
   - **DERIVABLE** — true but the code says it plainly; delete it (the
     depth rule: if the model can derive it from the code, it doesn't
     belong in the sheet).
3. **Check the frontmatter:** `covers` globs still match the real layout
   (renamed dirs are the classic silent breakage); optional `tickets`/`hld`
   links still resolve.
4. **Bump `reviewed_at`** to the current SHA — this is the second of the
   two legitimate places to bump it (see `engine/CONTRACT.md`), and only
   after steps 1–3 actually happened.

## File the PR

One PR per repo per audit, containing every sheet correction. The PR
description lists, per sheet, what changed and the claim-level verdicts for
anything deleted (so a deletion is a recorded decision, not a silent loss).
Reviewers are the people most recently active in the covered code — the
audit PR doubles as "does anyone disagree this is how it works now?"

If an audit finds a sheet mostly DERIVABLE and deletes most of it, that is
success, not failure — a short true sheet beats a long half-true one.

## Escalation

A sheet that comes back STALE two audits running has an owner problem, not
a docs problem: its covered area is changing without wrapups. Raise it with
the team rather than silently re-correcting forever.
