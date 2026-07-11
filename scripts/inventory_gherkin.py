#!/usr/bin/env python3
"""Compact a Cucumber/Gherkin suite into a structured, paste-able inventory.

Walks a directory tree of .feature files and emits one record per scenario to
stdout — YAML by default, CSV with --format csv:

    name, feature file, feature name, rule (if any), scenario type
    (Scenario / Scenario Outline), tags (feature + rule + scenario, merged),
    step count, the steps themselves (keyword + text), and the total Examples
    row count for outlines.

Backgrounds (feature-level and Rule-level) are folded into each scenario's
steps and marked "[background]". Docstrings and data tables are summarized
("[docstring N lines]", "[table RxC]"), never dumped.

Purpose: a legacy Cucumber suite is usually too large to hand to an LLM raw.
This inventory is the compact form to paste into a coverage gap analysis
(see docs/prompts/) instead of the .feature files themselves.

Usage:
    python3 scripts/inventory_gherkin.py <dir> [--format yaml|csv] [--tag TAG]

Standard library only, by design — runs anywhere CI has a bare python3.
Exit codes: 0 = inventory emitted (an empty suite warns on stderr but still
emits), 2 = unusable input (missing directory).
"""

from __future__ import annotations

import argparse
import csv
import json
import re
import sys
from pathlib import Path

SCENARIO_KEYWORDS = {"Scenario": "Scenario", "Example": "Scenario",
                     "Scenario Outline": "Scenario Outline",
                     "Scenario Template": "Scenario Outline"}
STEP_KEYWORDS = ("Given", "When", "Then", "And", "But", "*")
EXAMPLES_KEYWORDS = ("Examples", "Scenarios")
CSV_COLUMNS = ("file", "feature", "rule", "type", "name", "tags",
               "step_count", "examples_rows", "steps")


def parse_feature_file(path: Path, root: Path) -> dict:
    """Parse one .feature file into {feature, rules, scenarios[...]}."""
    feature_name = None
    feature_tags: list[str] = []
    rule_name = None
    rule_tags: list[str] = []
    feature_background: list[dict] = []
    rule_background: list[dict] = []
    pending_tags: list[str] = []
    scenarios: list[dict] = []
    rules_seen: set[str] = set()

    current: dict | None = None        # scenario being built
    mode = None                        # None | "background" | "steps" | "examples"
    last_step: dict | None = None
    docstring_delim: str | None = None
    examples_header_seen = False

    def flush() -> None:
        nonlocal current, last_step
        if current is not None:
            # Scenarios under a Rule get feature + rule backgrounds; others feature-only.
            background = feature_background + (rule_background if current["rule"] is not None else [])
            current["steps"] = (
                [dict(s, background=True) for s in background] + current["steps"])
            scenarios.append(current)
        current = None
        last_step = None

    for raw in path.read_text(encoding="utf-8").splitlines():
        stripped = raw.strip()

        if docstring_delim is not None:
            if stripped.startswith(docstring_delim):
                docstring_delim = None
            elif last_step is not None:
                last_step["docstring_lines"] += 1
            continue

        if not stripped or stripped.startswith("#"):
            continue

        if stripped.startswith(('"""', "```")):
            docstring_delim = stripped[:3]
            if last_step is not None:
                last_step["docstring_lines"] = 0
            continue

        if stripped.startswith("@"):
            pending_tags.extend(t.lstrip("@") for t in stripped.split() if t.startswith("@"))
            continue

        if stripped.startswith("|"):
            cells = [c.strip() for c in stripped.strip("|").split("|")]
            if mode == "examples" and current is not None:
                if examples_header_seen:
                    current["examples_rows"] += 1
                else:
                    examples_header_seen = True
            elif last_step is not None:
                last_step["table_rows"] += 1
                last_step["table_cols"] = max(last_step["table_cols"], len(cells))
            continue

        keyword, _, rest = stripped.partition(":")
        keyword, rest = keyword.strip(), rest.strip()

        if keyword == "Feature":
            feature_name = rest
            feature_tags = pending_tags
            pending_tags = []
            mode = None
            continue
        if keyword == "Rule":
            flush()
            rule_name = rest
            rules_seen.add(rest)
            rule_tags = pending_tags
            pending_tags = []
            rule_background = []
            mode = None
            continue
        if keyword == "Background":
            flush()
            mode = "background"
            pending_tags = []
            continue
        if keyword in SCENARIO_KEYWORDS and stripped.startswith(keyword + ":"):
            flush()
            scenario_type = SCENARIO_KEYWORDS[keyword]
            current = {
                "name": rest,
                "file": str(path.relative_to(root)),
                "feature": feature_name,
                "rule": rule_name,
                "type": scenario_type,
                "tags": sorted(set(feature_tags + rule_tags + pending_tags)),
                "steps": [],
                "examples_rows": 0 if scenario_type == "Scenario Outline" else None,
            }
            pending_tags = []
            mode = "steps"
            continue
        if keyword in EXAMPLES_KEYWORDS and stripped.startswith(keyword + ":"):
            mode = "examples"
            examples_header_seen = False
            pending_tags = []  # Examples-block tags are consumed, not inventoried
            continue

        first_word = stripped.split(" ", 1)[0]
        if first_word in STEP_KEYWORDS:
            text = stripped[len(first_word):].strip()
            step = {"kind": first_word, "text": text, "background": False,
                    "table_rows": 0, "table_cols": 0, "docstring_lines": -1}
            if mode == "background":
                (rule_background if rule_name is not None else feature_background).append(step)
            elif current is not None:
                current["steps"].append(step)
            last_step = step
            continue

        # Anything else is free-text description — ignored.

    flush()
    return {"feature": feature_name, "rules": len(rules_seen), "scenarios": scenarios}


def render_step(step: dict) -> str:
    parts = [f"{step['kind']} {step['text']}"]
    if step["table_rows"]:
        parts.append(f"[table {step['table_rows']}x{step['table_cols']}]")
    if step["docstring_lines"] >= 0:
        parts.append(f"[docstring {step['docstring_lines']} lines]")
    if step["background"]:
        parts.append("[background]")
    return " ".join(parts)


def collect(root: Path, tag: str | None) -> dict:
    features = 0
    rules = 0
    scenarios: list[dict] = []
    for feature_file in sorted(root.rglob("*.feature")):
        parsed = parse_feature_file(feature_file, root)
        features += 1
        rules += parsed["rules"]
        scenarios.extend(parsed["scenarios"])

    if tag is not None:
        wanted = tag.lstrip("@")
        scenarios = [s for s in scenarios if wanted in s["tags"]]

    for scenario in scenarios:
        scenario["rendered_steps"] = [render_step(s) for s in scenario["steps"]]
        scenario["step_count"] = len(scenario["steps"])

    return {
        "root": str(root),
        "features": features,
        "rules": rules,
        "scenarios": scenarios,
    }


# ---------------------------------------------------------------------------
# Output
# ---------------------------------------------------------------------------

_BARE_YAML = re.compile(r"^[A-Za-z0-9_./-]+$")


def yaml_scalar(value) -> str:
    if value is None:
        return "null"
    if isinstance(value, int):
        return str(value)
    if _BARE_YAML.fullmatch(value):
        return value
    return json.dumps(value, ensure_ascii=False)


def emit_yaml(inventory: dict, out) -> None:
    scenarios = inventory["scenarios"]
    outlines = sum(1 for s in scenarios if s["type"] == "Scenario Outline")
    print("schema: gherkin-inventory/v1", file=out)
    print(f"root: {yaml_scalar(inventory['root'])}", file=out)
    print("summary:", file=out)
    print(f"  features: {inventory['features']}", file=out)
    print(f"  rules: {inventory['rules']}", file=out)
    print(f"  scenarios: {len(scenarios)}", file=out)
    print(f"  scenario_outlines: {outlines}", file=out)
    print(f"  example_rows: {sum(s['examples_rows'] or 0 for s in scenarios)}", file=out)
    print(f"  steps_total: {sum(s['step_count'] for s in scenarios)}", file=out)
    print("scenarios:", file=out)
    for s in scenarios:
        print(f"  - name: {yaml_scalar(s['name'])}", file=out)
        print(f"    file: {yaml_scalar(s['file'])}", file=out)
        print(f"    feature: {yaml_scalar(s['feature'])}", file=out)
        print(f"    rule: {yaml_scalar(s['rule'])}", file=out)
        print(f"    type: {yaml_scalar(s['type'])}", file=out)
        print(f"    tags: [{', '.join(yaml_scalar(t) for t in s['tags'])}]", file=out)
        print(f"    step_count: {s['step_count']}", file=out)
        print(f"    examples_rows: {yaml_scalar(s['examples_rows'])}", file=out)
        print("    steps:", file=out)
        for step in s["rendered_steps"]:
            print(f"      - {yaml_scalar(step)}", file=out)


def emit_csv(inventory: dict, out) -> None:
    writer = csv.writer(out, lineterminator="\n")
    writer.writerow(CSV_COLUMNS)
    for s in inventory["scenarios"]:
        writer.writerow([
            s["file"], s["feature"], s["rule"] or "", s["type"], s["name"],
            ";".join(s["tags"]), s["step_count"],
            "" if s["examples_rows"] is None else s["examples_rows"],
            " | ".join(s["rendered_steps"]),
        ])


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        description="Inventory a Cucumber .feature suite for LLM-driven gap analysis")
    parser.add_argument("directory", type=Path, help="root directory of .feature files")
    parser.add_argument("--format", choices=("yaml", "csv"), default="yaml")
    parser.add_argument("--tag", default=None,
                        help="only include scenarios carrying this tag (with or without @)")
    args = parser.parse_args(argv)

    if not args.directory.is_dir():
        print(f"error: {args.directory} is not a directory", file=sys.stderr)
        return 2

    inventory = collect(args.directory, args.tag)
    if inventory["features"] == 0:
        print(f"warning: no .feature files under {args.directory}", file=sys.stderr)

    if args.format == "csv":
        emit_csv(inventory, sys.stdout)
    else:
        emit_yaml(inventory, sys.stdout)
    return 0


if __name__ == "__main__":
    sys.exit(main())
