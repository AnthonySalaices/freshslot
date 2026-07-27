# Hivemind team-instance template

**Copy this, don't fork it.** This directory is the starting skeleton for a
team instance. Once copied, your team owns every byte of it — there is no
upstream to sync, no merge conflicts with the template, no shared state.
The only thing you share with other teams is the pinned engine.

Everything in here is skeleton plus sensible defaults, and every default is
deletable — files say so where it matters.

## Setup

1. **Copy** this directory's contents into a new internal repo
   (`<team>-hivemind` or similar). Copy, not fork, not submodule.
2. **Pin an engine version** in a top-level `hivemind.yml`:

   ```yaml
   engine: v1.0
   ```

   Upgrading later is a one-line bump of that value after reading the
   engine release notes (see `engine/README.md` for the compatibility
   rules).
3. **Run `hivemind-init`** (engine skill) — the one-time ecosystem
   interview that fills `map.md`: ~10 minutes per service for the table,
   then the incident question that seeds the cross-service invariants.
4. **Run `hivemind-drop`** (engine skill) in each service repo — it
   generates that repo's thin `CLAUDE.md` router, `.claude/rules/` stubs,
   and `docs/context/service.md` from the `service-repo/` templates here.
5. From then on the loop is: work → `hivemind-wrapup` → sheet delta rides
   the same PR → everyone's next session starts smarter. The freshness
   check (`engine/ci/`) and the monthly `hivemind-audit` are the backstop.

## What's in here

- `map.md` — the ecosystem map skeleton (service table + cross-service
  invariants). Filled by `hivemind-init`, owned by the team after.
- `conventions/engineering.md` — default engineering conventions. Delete
  anything that doesn't fit.
- `service-repo/` — the per-repo templates `hivemind-drop` instantiates:
  - `CLAUDE.md.tmpl` — the 5–10 line router.
  - `.claude/rules/example-feature.md` — the path-scoped rule pattern.
  - `docs/context/service.md.tmpl` — the service sheet skeleton.
  - `docs/context/features/example-feature.md.tmpl` — the four-heading
    feature sheet skeleton.
