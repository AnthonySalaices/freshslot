# Hivemind engine

The engine is the versioned machinery of hivemind: the frontmatter contract,
the four skills, and the freshness CI check. It contains **zero team-specific
facts** — it only ever reads from a team instance's `map.md`, `conventions/`,
and the frontmatter of context sheets. If you find yourself wanting to put a
fact about your services in here, it belongs in your team instance instead.

## The model: engine / template / instance

| layer | lives where | owned by | changes how |
|---|---|---|---|
| **engine** | this directory, in the hivemind repo | hivemind maintainers | versioned releases via git tags |
| **template** | `../template/`, in the hivemind repo | hivemind maintainers | copied once per team, then never pulled from again |
| **instance** | one repo per team, created by copying the template | the team | like any team-owned repo — PRs, no upstream |

The engine is shared and upgraded; the template is copied and forgotten; the
instance is where every fact lives. The only agreement holding the three
together is the frontmatter contract ([CONTRACT.md](CONTRACT.md)) — skills
and CI read sheets through that contract and nothing else, which is what
makes engine upgrades safe.

## Versioning

Teams pin the engine by git tag in their instance's top-level `hivemind.yml`:

```yaml
engine: v1.0
```

Engine releases are tagged `vX.Y`. Upgrading is a one-line bump of that value
(plus re-reading the release notes). The contract file is the compatibility
boundary: a release that changes required frontmatter fields is a major
bump and says so loudly; everything else — skill wording, script internals,
new optional fields — is minor and safe to take blind.

## What's in here

- [`CONTRACT.md`](CONTRACT.md) — the frontmatter contract every context
  sheet honors. The one agreement the whole ecosystem depends on.
- [`skills/hivemind-init/`](skills/hivemind-init/SKILL.md) — one-time
  ecosystem interview; produces the team's `map.md`.
- [`skills/hivemind-drop/`](skills/hivemind-drop/SKILL.md) — per-repo drop:
  scans a service repo, generates its thin CLAUDE.md, rule stubs, and
  service sheet skeleton.
- [`skills/hivemind-wrapup/`](skills/hivemind-wrapup/SKILL.md) — end-of-
  session delta capture; the sheet change rides the same PR as the code.
- [`skills/hivemind-audit/`](skills/hivemind-audit/SKILL.md) — monthly
  drift audit; files a PR correcting stale sheets.
- [`ci/check-freshness.py`](ci/check-freshness.py) — flags sheets whose
  covered files changed since they were last reviewed; sample workflow in
  [`ci/freshness.yml`](ci/freshness.yml).

## Operating principle (inherited from this repo's v1 prompt library)

**The artifacts are the memory — never rely on session context.** Wrappers
reset and models rotate; anything an agent learned that exists only in chat
history does not exist. Every skill here ends by landing what was learned in
a file that rides a PR — that is the entire point of the system.
