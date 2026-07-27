# Hivemind

A reusable context architecture for AI coding agents.

## The problem

Agent context today is per-person and unshared: everyone's assistant
relearns the same codebase traps, the lessons live in individual chat
histories, and the few docs that exist rot silently because nothing checks
them against the code. The result is a team of agents with no shared
memory — every session starts from zero, and the tenth engineer's agent
falls into the same hole the first one climbed out of in March.

## The model

Three layers, one contract:

- **Engine** (`engine/`) — versioned machinery: the frontmatter contract,
  four skills (init, drop, wrapup, audit), and a CI freshness check.
  Contains zero team facts. Teams pin it by git tag; upgrading is a
  one-line bump.
- **Template** (`template/`) — copied once per team, then owned by them.
  Skeleton map, default conventions, per-repo file templates.
- **Instance** — each team's copy: their `map.md`, their conventions,
  their service repos' context sheets. Where every fact lives.

The only agreement holding it together is the frontmatter contract
(`engine/CONTRACT.md`): every context sheet declares what it `covers` and
the commit it was last `reviewed_at`. Everything — skills, CI, audits —
reads sheets through that contract, which is what makes the engine
upgradeable underneath a team's content.

## The flow

Work happens normally. At session end, `hivemind-wrapup` diffs what was
learned against the covering sheet, drafts the delta (decision log,
contract gotchas, where the tests lie, breadcrumbs), bumps `reviewed_at`,
and stages the sheet so it **rides the same PR as the code**. The human
approves a diff — they never write docs from scratch. CI flags sheets
whose covered files drifted; a monthly audit corrects what slipped past.
Everyone's next session starts where the last one left off.

## Build order

One team instance proven end-to-end before any machinery is extracted or
generalized; two pilot teams running it before wider rollout. The
architecture earns each layer of abstraction by surviving contact first.
