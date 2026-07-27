---
name: hivemind-drop
description: Per-repo drop — scan a service repo's structure and generate its thin CLAUDE.md router, path-scoped rule stubs, and docs/context/service.md skeleton. Interview only for what scanning cannot find.
---

# hivemind-drop — wire one service repo into the hivemind

**Use when:** the team instance exists (`hivemind-init` has run) and a
service repo has no hivemind wiring yet. Run once per repo, with someone
who knows the codebase available for the short interview at the end.

**Gather first:** the instance repo's location (for the import line) and
the templates under `template/service-repo/`.

## Step 1 — scan (no questions yet)

Read the repo's structure and derive everything derivable:

- **Layout:** modules/packages, entry points, build tool, test layout.
- **Rule-stub candidates:** directories with their own conventions — a
  `decision-tables/` dir with a column contract, a `migrations/` dir, a
  generated-code dir nobody should hand-edit. Each becomes a path-scoped
  stub in `.claude/rules/`.
- **Sheet skeleton facts:** the service's endpoints or public surface, its
  dependencies as visible in build files, where its tests live and how
  they're tiered.

Do not put scanned facts into prose the code already states — the depth
rule on every sheet section is *"if the model can derive it from the code,
delete it."* The scan's job is structure, not narration.

## Step 2 — generate

From `template/service-repo/`, generate into the target repo:

1. **`CLAUDE.md`** — from `CLAUDE.md.tmpl`: 5–10 lines that import the
   team instance, import the team conventions, point at
   `docs/context/`, and leave a "local quirks" section. A router, not a
   document — anything longer than 10 lines is content that belongs in a
   sheet.
2. **`.claude/rules/`** — one stub per rule-stub candidate found in the
   scan, using the `paths:` frontmatter pattern from
   `rules/example-feature.md`. Stubs state the local law for that path
   ("tables follow the column contract in X — reject output that needs
   executor changes"), not general advice.
3. **`docs/context/service.md`** — from `service.md.tmpl`: frontmatter per
   `engine/CONTRACT.md` (`covers` seeded from the scan, `reviewed_at` set
   to the repo's current SHA after review), sections pre-filled with scan
   facts where derivable-from-structure, left as annotated blanks
   otherwise.

## Step 3 — the interview (only what scanning can't find)

Three questions, verbatim — they target the knowledge that dies with
people, and their answers go into the service sheet:

1. **"What here looks refactorable but isn't?"** — the code an agent will
   confidently 'clean up' and break. Each answer is a sheet entry with the
   *why* (the constraint, not just "don't").
2. **"Which tests lie?"** — tests that pass without asserting what their
   name claims, tests quarantined for reasons nobody wrote down, coverage
   that looks real but is MENTIONS-not-ASSERTS (the v1 prompt library's
   distinction — a test that mentions a rule does not necessarily assert
   it). Goes under the sheet's "where the tests lie" heading.
3. **"What's the weirdest load-bearing thing in this codebase?"** — the
   header nobody may rename, the sleep that isn't accidental, the ordering
   dependency. One entry each, with the failure story if known.

If an answer is "I don't know, ask X" — record that pointer in the sheet
rather than dropping the question. A named human is better context than a
blank.

## Finishing

- Open one PR containing all generated files. The interviewee reviews the
  sheet's interview-derived entries; structural content needs no review
  beyond CI.
- From now on, `hivemind-wrapup` grows the sheets and
  `ci/check-freshness.py` watches them.
