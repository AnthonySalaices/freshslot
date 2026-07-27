# The frontmatter contract

Every context sheet — a service sheet (`docs/context/service.md`) or a
feature sheet (`docs/context/features/*.md`) — begins with a YAML frontmatter
block. This contract is the **only** agreement between sheets and the things
that read them (the skills, `ci/check-freshness.py`, and any future tooling).
Treat it like an API: sheets that honor it work with every engine version
that honors it; nothing else about a sheet's body is machine-read.

## Shape

```markdown
---
covers:
  - "src/main/java/**/slots/**"
  - "src/test/resources/decision-tables/cutoff-rules.csv"
reviewed_at: 2109d6091e63f672dc568fe521c4d2c98fedd736
tickets:
  - "<!-- WORK-FILL: ticket-system URL or ID (added on the internal copy only) -->"
hld: "<!-- WORK-FILL: link to the high-level design doc (added on the internal copy only) -->"
---

(markdown body — free-form, human- and agent-readable, never machine-parsed)
```

## Required fields

### `covers` — list of glob patterns

The set of paths, relative to the repo root, that this sheet describes.
Semantics:

- Globs use `*` (within a segment), `**` (across segments), and `?`.
- A file matching any glob of a sheet is "covered" by that sheet. Overlap
  between sheets is allowed (a feature sheet covers a slice of what the
  service sheet covers); tooling reports per sheet and never de-duplicates.
- `covers` is a claim of *description*, not ownership. CODEOWNERS answers
  "who reviews this"; `covers` answers "which sheet explains this".
- Keep the list short and honest. A sheet claiming `**` is claiming it
  re-verifies on every commit — the freshness check will hold it to that.

### `reviewed_at` — full commit SHA

The commit of **this repo** against which a human last verified the sheet's
body is true. Rules:

- Full 40-character SHA, not a short SHA, not a branch name, not a date.
- Updated in exactly two places: `hivemind-wrapup` (bumped to the current
  SHA when a session's delta is folded in and approved) and
  `hivemind-audit` (bumped when the monthly audit re-verifies the sheet).
- Never bump `reviewed_at` without actually re-reading the sheet against
  the code. A fresh SHA on a stale sheet is worse than a stale SHA — it
  silences the only alarm.

## Optional fields

### `tickets` — list of strings

Ticket references relevant to the sheet's subject (the epic that built the
feature, the incident that motivated an invariant). Opaque to tooling:
carried, displayed, never interpreted.

### `hld` — string

Link to the high-level design document for the covered area, if one exists.
Opaque to tooling.

## Compatibility rules

1. **Readers ignore unknown fields.** Teams may add their own frontmatter
   keys; engine tooling must skip anything it doesn't recognize.
2. **Writers never remove required fields.** A sheet without `covers` and
   `reviewed_at` is not a context sheet; the freshness check reports it as
   malformed rather than guessing.
3. **Adding a required field is a major engine version bump** (see
   [README.md](README.md)); adding an optional field is minor.
4. The body is free-form markdown. No tooling may ever depend on body
   structure — headings are conventions for humans and agents, not schema.
   (Feature sheets conventionally use the four-heading format: decision
   log, contract gotchas, where the tests lie, breadcrumbs — see the
   template — but that is convention, not contract.)
