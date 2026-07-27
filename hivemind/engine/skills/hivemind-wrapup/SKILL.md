---
name: hivemind-wrapup
description: End-of-session delta capture — diff what this session learned against the covering context sheet, draft the delta under the four headings, bump reviewed_at, and stage the sheet change so it rides the same PR as the code.
---

# hivemind-wrapup — the sheet rides the PR

**Use when:** a feature session is ending and code is about to go up for
review. This is the skill that makes hivemind compound: without it, sheets
are a one-time snapshot; with it, every session's learning lands where the
next session (anyone's next session) starts.

**Principle (inherited from the v1 prompt library):** the artifacts are the
memory. A decision that exists only in this chat does not exist. Land it now
or lose it.

## Step 1 — find the covering sheet(s)

Match the session's changed files against the `covers` globs of the repo's
context sheets (`docs/context/service.md`, `docs/context/features/*.md`).
If a changed area has no covering sheet, create a feature sheet from
`template/service-repo/docs/context/features/example-feature.md.tmpl`
rather than widening the service sheet's globs — sheets stay small and
specific.

## Step 2 — draft the delta

Re-read the covering sheet, then diff it against what the session actually
learned. Draft additions/corrections under the four headings:

1. **Decision log** — choices made this session that a future session
   would otherwise re-litigate: the option taken, the options rejected,
   and the one-line why. (De-facto decisions count — "probed the deployed
   behavior and pinned it" is a decision; record date and who confirmed,
   per the v1 resolution-ladder discipline.)
2. **Contract gotchas** — anything learned the hard way about interfaces:
   fields that look optional but aren't, error codes that differ from
   docs, ordering/precedence rules, idempotency surprises.
3. **Where the tests lie** — tests discovered to pass without asserting
   what their name claims, coverage that is MENTIONS-not-ASSERTS, flaky
   quarantines and their real cause if found.
4. **Breadcrumbs** — pointers a future session will want: the file where
   the real logic lives despite the naming, the log line that diagnoses
   the common failure, the script that reproduces the bug.

Apply the depth rule ruthlessly: **if the model can derive it from the
code, delete it.** The delta is what the code *cannot* say.

Also draft **corrections**: anything the sheet currently claims that the
session proved false gets fixed, not appended to.

## Step 3 — bump and stage

- Set the sheet's `reviewed_at` to the current commit SHA (the bump is
  honest here by construction: you just re-read the sheet in step 2).
- Stage the sheet edit **alongside the code changes so it rides the same
  PR.** Never a separate docs PR — separate docs PRs are how docs die.
  (Same rule the v1 registry lived by: no test merges without its registry
  entry; no code merges without its sheet delta.)

## Step 4 — human approves a diff

Present the sheet diff to the human as part of the normal PR review. The
human's job is to approve, trim, or correct a *diff* — they never write
docs from scratch. If the human strikes a delta entry, it stays struck;
don't resurrect it next session.

<!-- WORK-FILL: add a second entry-point section for our internal Claude wrapper, mirroring the Claude Code flow — same sheet format, tool-specific invocation. Keep sheets tool-agnostic markdown. -->
