# WORK-SETUP — internal-side checklist

The steps to stand hivemind up on the internal side. This file stays in the
public repo as the checklist *shape*; every employer-specific value is a
`WORK-FILL` marker resolved only on the internal copy.

## 1. Create the internal team-instance repo

- [ ] New internal repo from `hivemind/template/` — **copy, don't fork**
      (see `template/README.md`).
- [ ] Pin the engine: `hivemind.yml` with `engine: v1.0`.

## 2. Archive the existing work context structure FIRST

Before migrating anything, repeat this repo's Phase-0 discipline on the
internal side:

- [ ] Copy every existing internal agent-context file (CLAUDE.md files,
      prompt docs, rules, snippets) — untouched, original relative layout —
      into the instance repo's `archive/v1/`.
- [ ] Add `archive/v1/README.md`: date, source commit/location, and the
      read-only notice ("preserved verbatim … do not edit").
- [ ] Commit the archive alone, before any other change.
- [ ] Mine it while building the instance: every still-accurate convention,
      trap, or prompt migrates into `map.md`, `conventions/`, or a service
      sheet — then write `archive/MIGRATION.md` (per file: what moved,
      where it went, what was dropped and why). Nothing gets silently lost.

## 3. Resolve every WORK-FILL marker

`grep -rn "WORK-FILL" .` across the copied files. Markers in this repo at
the time of writing:

- [ ] `hivemind/engine/CONTRACT.md:19` — `tickets` example: real
      ticket-system URL/ID format.
- [ ] `hivemind/engine/CONTRACT.md:20` — `hld` example: real design-doc
      link format.
- [ ] `hivemind/engine/ci/freshness.yml:6` — swap the GitHub Actions
      workflow for the internal CI system's equivalent.
- [ ] `hivemind/engine/skills/hivemind-wrapup/SKILL.md:68` — second
      entry-point section for the internal Claude wrapper (same sheet
      format, tool-specific invocation; sheets stay tool-agnostic).
- [ ] `hivemind/template/conventions/engineering.md:46` — team stack
      rules, parent-pom rule, CI gate command, topic-provisioning rule.

(Re-run the grep on the internal copy — this list is a snapshot, the grep
is the truth.)

## 4. Wire internal CI

- [ ] Freshness check running on PRs in each dropped repo, report-only
      annotations (the internal equivalent of `engine/ci/freshness.yml`).

## 5. Internal-tool entry point for wrap-up

- [ ] Add the internal-wrapper invocation path for `hivemind-wrapup`
      (resolves the SKILL.md marker from step 3).

## 6. Seed one service fully before touching the other five

- [ ] Run `hivemind-init` (the ecosystem interview) once for the team.
- [ ] Run `hivemind-drop` in ONE service repo; run real feature sessions
      with `hivemind-wrapup` there until the loop demonstrably compounds.
- [ ] Only then drop the remaining repos, one at a time.
