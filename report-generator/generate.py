#!/usr/bin/env python3
"""FreshSlot report-generator.

Merges Maven Failsafe JUnit XML reports with the requirement registry
(test-registry.yaml) and emits a single self-contained HTML dashboard.

Stdlib only — runs anywhere CI has Python 3.11+, no pip install.

Usage:
    python3 report-generator/generate.py \
        --reports target/failsafe-reports \
        --registry test-registry.yaml \
        --out dist/dashboard.html \
        [--env staging] [--run-id 2026-07-10.1] [--stale-days 30]

Exit codes: 0 = dashboard generated (regardless of test outcomes — this tool
reports, it does not gate), 2 = unusable inputs (missing/malformed files).
"""
from __future__ import annotations

import argparse
import json
import re
import sys
from datetime import date, datetime, timezone
from pathlib import Path
from xml.etree import ElementTree as ET

TOOL_VERSION = "1.1.0"

# The registry contract is owned by the repo (enforced upstream by
# scripts/validate_registry.py); this tool accepts exactly that shape.
REQUIRED_KEYS = ("id", "description", "source", "tier", "status", "last_verified")
VALID_TIERS = ("smoke", "regression", "extended", "parity", "drift-demo")
VALID_STATUSES = ("active", "quarantined", "deprecated")

# Sort weight for requirement states: failing and gap rows float to the top.
STATE_ORDER = {"FAILING": 0, "GAP": 1, "NOT RUN": 2, "PASSING": 3}

# Worse test outcome wins when the same classname#method appears twice.
_SEVERITY = {"failed": 3, "error": 3, "skipped": 1, "passed": 0}


class RegistryError(Exception):
    """Raised when test-registry.yaml cannot be parsed against the contract."""


# ---------------------------------------------------------------------------
# Registry parsing — minimal YAML subset, exactly the repo registry's format:
# an optional top-level header (schema:, tests:) wrapping a list of flat
# mappings whose only nested value is the `tests` list. A bare top-level list
# (no header) is also accepted; the entry indent is inferred from the first
# "- id:" line.
# ---------------------------------------------------------------------------

def _scalar(value: str):
    value = value.strip()
    if len(value) >= 2 and value[0] == value[-1] and value[0] in "'\"":
        return value[1:-1]
    if value in ("null", "~"):
        return None
    return value


def parse_registry(path: Path) -> list[dict]:
    entries: list[dict] = []
    current: dict | None = None
    list_key: str | None = None
    entry_indent: int | None = None

    for lineno, raw in enumerate(path.read_text(encoding="utf-8").splitlines(), 1):
        line = raw.rstrip()
        stripped = line.strip()
        if not stripped or stripped.startswith("#"):
            continue
        indent = len(line) - len(line.lstrip(" "))

        if stripped.startswith("- ") or stripped == "-":
            if entry_indent is None:
                entry_indent = indent  # the first "- " seen defines the entry level
            if indent == entry_indent:
                # New registry entry: "- id: FS-..."
                current = {}
                entries.append(current)
                list_key = None
                rest = stripped[1:].strip()
                if not rest:
                    continue
                stripped = rest  # fall through to key: value handling
            else:
                # Item of the current nested list (tests)
                if current is None or list_key is None:
                    raise RegistryError(f"{path}:{lineno}: list item outside a list block")
                current[list_key].append(_scalar(stripped[1:].strip()))
                continue

        if ":" not in stripped:
            raise RegistryError(f"{path}:{lineno}: expected 'key: value', got {stripped!r}")
        if current is None:
            if indent == 0:
                continue  # top-level header keys before the entry list (schema:, tests:)
            raise RegistryError(f"{path}:{lineno}: mapping line before any '- ' entry")

        key, _, value = stripped.partition(":")
        key, value = key.strip(), value.strip()
        if not value:
            current[key] = []
            list_key = key
        else:
            list_key = None
            current[key] = [] if value == "[]" else _scalar(value)

    _validate_registry(entries, path)
    return entries


def _validate_registry(entries: list[dict], path: Path) -> None:
    seen: set[str] = set()
    for entry in entries:
        ident = entry.get("id", "<missing id>")
        for key in REQUIRED_KEYS:
            if key not in entry:
                raise RegistryError(f"{path}: entry {ident!r} is missing required key {key!r}")
        if ident in seen:
            raise RegistryError(f"{path}: duplicate id {ident!r}")
        seen.add(ident)
        if entry["tier"] not in VALID_TIERS:
            raise RegistryError(f"{path}: entry {ident!r} has invalid tier {entry['tier']!r}")
        if entry["status"] not in VALID_STATUSES:
            raise RegistryError(f"{path}: entry {ident!r} has invalid status {entry['status']!r}")
        tests = entry.setdefault("tests", [])
        if not isinstance(tests, list):
            raise RegistryError(f"{path}: entry {ident!r}: 'tests' must be a list")
        try:
            date.fromisoformat(entry["last_verified"])
        except (TypeError, ValueError):
            raise RegistryError(
                f"{path}: entry {ident!r} has invalid last_verified "
                f"{entry['last_verified']!r} (expected ISO date)") from None


# ---------------------------------------------------------------------------
# Failsafe JUnit XML parsing
# ---------------------------------------------------------------------------

def parse_reports(reports_dir: Path) -> tuple[dict[str, dict], dict]:
    """Return ({'classname#method': result}, run_totals).

    Failsafe names each @ParameterizedTest invocation "method(Types...)[n]" and
    each jqwik/@Test case by its bare method name. Registry entries reference the
    method, so two levels apply:
      1. per INVOCATION (classname + raw name): duplicates — rerun leftovers, or
         the same case scattered across report files by parallel execution — are
         collapsed, worse outcome wins;
      2. per METHOD: distinct invocations aggregate (worse outcome wins, times
         summed, per-outcome counts kept) so run totals reflect every executed row.
    """
    cases: dict[tuple[str, str], dict] = {}
    totals = {"suites": 0, "wallClockSec": 0.0}

    for xml_file in sorted(reports_dir.glob("*.xml")):
        try:
            root = ET.parse(xml_file).getroot()
        except ET.ParseError as exc:
            print(f"warning: skipping unparseable report {xml_file}: {exc}", file=sys.stderr)
            continue
        suites = [root] if root.tag == "testsuite" else list(root.iter("testsuite"))
        for suite in suites:
            totals["suites"] += 1
            totals["wallClockSec"] += _time_attr(suite)
            for case in suite.iter("testcase"):
                result = _parse_testcase(case, xml_file.name)
                key = (result["classname"], result["displayName"])
                prev = cases.get(key)
                if prev is None or _SEVERITY[result["status"]] > _SEVERITY[prev["status"]]:
                    cases[key] = result

    tests: dict[str, dict] = {}
    for result in cases.values():
        existing = tests.get(result["ref"])
        if existing is None:
            tests[result["ref"]] = result
            continue
        existing["invocations"] += 1
        existing["timeSec"] = round(existing["timeSec"] + result["timeSec"], 3)
        for outcome, n in result["counts"].items():
            existing["counts"][outcome] = existing["counts"].get(outcome, 0) + n
        if _SEVERITY[result["status"]] > _SEVERITY[existing["status"]]:
            # Worse outcome wins; surface the failing invocation's identity.
            for field in ("status", "message", "detail", "displayName", "sourceFile"):
                existing[field] = result[field]
    return tests, totals


def _method_name(raw_name: str) -> str:
    """Normalize a Failsafe testcase name to its Java method name."""
    name = re.sub(r"\(.*$", "", raw_name)     # strip "(String, int, ...)" and beyond
    name = re.sub(r"\[\d+\]$", "", name)      # strip a bare invocation index
    return name.strip() or raw_name


def _time_attr(node: ET.Element) -> float:
    try:
        return float(node.get("time", "0").replace(",", ""))
    except ValueError:
        return 0.0


def _parse_testcase(case: ET.Element, source_file: str) -> dict:
    classname = case.get("classname", "")
    raw_name = case.get("name", "")
    method = _method_name(raw_name)
    status, message, detail = "passed", None, None
    for tag in ("failure", "error", "skipped"):
        node = case.find(tag)
        if node is not None:
            status = "failed" if tag == "failure" else tag
            message = node.get("message") or (node.text or "").strip().splitlines()[0:1]
            if isinstance(message, list):
                message = message[0] if message else None
            detail = (node.text or "").strip() or None
            break
    return {
        "ref": f"{classname}#{method}",
        "classname": classname,
        "name": method,
        "displayName": raw_name,
        "invocations": 1,
        "counts": {status: 1},
        "timeSec": _time_attr(case),
        "status": status,
        "message": message,
        "detail": detail,
        "sourceFile": source_file,
    }


# ---------------------------------------------------------------------------
# Merge: registry x run results
# ---------------------------------------------------------------------------

def compute_state(entry: dict, tests: dict[str, dict]) -> str:
    if not entry["tests"]:
        return "GAP"
    results = [tests.get(ref) for ref in entry["tests"]]
    if any(r and r["status"] in ("failed", "error") for r in results):
        return "FAILING"
    if results and all(r and r["status"] == "passed" for r in results):
        return "PASSING"
    return "NOT RUN"  # some linked test missing from the run, or skipped


def feature_of(requirement_id: str) -> str:
    parts = requirement_id.split("-")
    return parts[1].lower() if len(parts) >= 3 else "other"


def find_orphans(registry: list[dict], tests: dict[str, dict]) -> list[dict]:
    referenced = {ref for entry in registry for ref in entry["tests"]}
    return [t for ref, t in sorted(tests.items()) if ref not in referenced]


def build_payload(registry: list[dict], tests: dict[str, dict], totals: dict,
                  args: argparse.Namespace, today: date) -> dict:
    requirements = []
    for entry in registry:
        state = compute_state(entry, tests)
        last_verified = date.fromisoformat(entry["last_verified"])
        days_since = (today - last_verified).days
        stale_by_date = days_since > args.stale_days
        quarantined = entry["status"] == "quarantined"
        requirements.append({
            "id": entry["id"],
            "feature": feature_of(entry["id"]),
            "description": entry["description"],
            "source": entry["source"],
            "decisionTable": entry.get("decision_table"),
            "tier": entry["tier"],
            "status": entry["status"],
            "lastVerified": entry["last_verified"],
            "daysSinceVerified": days_since,
            "stale": quarantined or stale_by_date,
            "staleByDate": stale_by_date,
            "quarantined": quarantined,
            "deprecated": entry["status"] == "deprecated",
            "state": state,
            "tests": [
                tests.get(ref) or {"ref": ref, "status": "not run", "timeSec": None,
                                   "invocations": 0, "message": None, "detail": None}
                for ref in entry["tests"]
            ],
        })
    requirements.sort(key=lambda r: (r["deprecated"], STATE_ORDER[r["state"]], r["id"]))

    active = [r for r in requirements if not r["deprecated"]]
    req_counts = {s: sum(1 for r in active if r["state"] == s) for s in STATE_ORDER}

    features = []
    for name in sorted({r["feature"] for r in active}):
        rows = [r for r in active if r["feature"] == name]
        total = len(rows)
        gaps = sum(1 for r in rows if r["state"] == "GAP")
        passing = sum(1 for r in rows if r["state"] == "PASSING")
        failing = sum(1 for r in rows if r["state"] == "FAILING")
        features.append({
            "name": name,
            "total": total,
            "gaps": gaps,
            "passing": passing,
            "failing": failing,
            "notRun": sum(1 for r in rows if r["state"] == "NOT RUN"),
            "coveredPct": round(100 * (total - gaps) / total) if total else 0,
            "passingPct": round(100 * passing / total) if total else 0,
        })

    # Tier and summary counts are per INVOCATION (every decision-table row and
    # jqwik property run counts), while requirement matching is per method.
    tier_of = {ref: e["tier"] for e in registry for ref in e["tests"]}
    by_tier: dict[str, dict] = {}
    case_counts = {"passed": 0, "failed": 0, "error": 0, "skipped": 0}
    for ref, result in tests.items():
        tier = tier_of.get(ref, "unregistered")
        bucket = by_tier.setdefault(tier, {"tier": tier, "total": 0, "passed": 0,
                                           "failed": 0, "skipped": 0})
        for outcome, n in result["counts"].items():
            case_counts[outcome] += n
            bucket["total"] += n
            bucket[{"passed": "passed", "failed": "failed", "error": "failed",
                    "skipped": "skipped"}[outcome]] += n
    tier_rank = {"smoke": 0, "regression": 1, "extended": 2, "parity": 3, "drift-demo": 4,
                 "unregistered": 5}
    by_tier_list = sorted(by_tier.values(), key=lambda b: tier_rank.get(b["tier"], 9))

    stale_reqs = [r for r in active if r["stale"]]
    return {
        "meta": {
            "env": args.env,
            "runId": args.run_id,
            "generatedAt": datetime.now(timezone.utc).astimezone().isoformat(timespec="seconds"),
            "staleDays": args.stale_days,
            "reportsDir": str(args.reports),
            "registryPath": str(args.registry),
            "toolVersion": TOOL_VERSION,
        },
        "summary": {
            "tests": {
                "total": sum(case_counts.values()),
                "passed": case_counts["passed"],
                "failed": case_counts["failed"] + case_counts["error"],
                "errors": case_counts["error"],
                "skipped": case_counts["skipped"],
                "methods": len(tests),
            },
            "suites": totals["suites"],
            "wallClockSec": round(totals["wallClockSec"], 3),
            "byTier": by_tier_list,
            "requirements": {**req_counts, "total": len(active),
                             "deprecated": len(requirements) - len(active)},
        },
        "requirements": requirements,
        "features": features,
        "orphans": find_orphans(registry, tests),
        "risk": {
            "gaps": [r["id"] for r in active if r["state"] == "GAP"],
            "stale": [{"id": r["id"], "daysSince": r["daysSinceVerified"],
                       "flagged": r["quarantined"]} for r in stale_reqs],
            "deprecated": [r["id"] for r in requirements if r["deprecated"]],
        },
    }


# ---------------------------------------------------------------------------
# Output
# ---------------------------------------------------------------------------

def render_html(payload: dict) -> str:
    blob = json.dumps(payload, indent=None, separators=(",", ":"))
    # Keep the embedded JSON from terminating its own <script> block.
    blob = blob.replace("</", "<\\/")
    return TEMPLATE.replace("__PAYLOAD__", blob)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="FreshSlot requirement dashboard generator")
    parser.add_argument("--reports", type=Path, required=True,
                        help="directory of failsafe-reports/*.xml")
    parser.add_argument("--registry", type=Path, required=True,
                        help="path to test-registry.yaml")
    parser.add_argument("--out", type=Path, required=True,
                        help="output HTML file (e.g. dist/dashboard.html)")
    parser.add_argument("--env", default="local", help="environment label shown in the header")
    parser.add_argument("--run-id", default=None, help="run identifier shown in the header")
    parser.add_argument("--stale-days", type=int, default=30,
                        help="flag requirements not verified in this many days (default 30)")
    args = parser.parse_args(argv)

    if not args.reports.is_dir():
        print(f"error: --reports {args.reports} is not a directory", file=sys.stderr)
        return 2
    try:
        registry = parse_registry(args.registry)
    except FileNotFoundError:
        print(f"error: --registry {args.registry} not found", file=sys.stderr)
        return 2
    except RegistryError as exc:
        print(f"error: {exc}", file=sys.stderr)
        return 2

    tests, totals = parse_reports(args.reports)
    if not tests:
        print(f"warning: no test results found in {args.reports}; "
              "requirements will show as NOT RUN", file=sys.stderr)

    if args.run_id is None:
        args.run_id = datetime.now(timezone.utc).strftime("run-%Y%m%d-%H%M%S")

    payload = build_payload(registry, tests, totals, args, today=date.today())
    args.out.parent.mkdir(parents=True, exist_ok=True)
    args.out.write_text(render_html(payload), encoding="utf-8")

    s = payload["summary"]
    print(f"dashboard written to {args.out} — {s['tests']['total']} tests "
          f"({s['tests']['failed']} failed, {s['tests']['skipped']} skipped), "
          f"{s['requirements']['total']} requirements "
          f"({s['requirements']['FAILING']} failing, {s['requirements']['GAP']} gaps), "
          f"{len(payload['orphans'])} unregistered tests")
    return 0


# ---------------------------------------------------------------------------
# HTML template — one self-contained file: inline CSS/JS, data as a JSON blob,
# no external assets. Works from file://.
# ---------------------------------------------------------------------------

TEMPLATE = r"""<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>FreshSlot — Requirement Dashboard</title>
<style>
:root{
  --surface:#fcfcfb; --page:#f9f9f7; --ink:#0b0b0b; --ink2:#52514e; --muted:#898781;
  --grid:#e1e0d9; --baseline:#c3c2b7; --ring:rgba(11,11,11,.10);
  --good:#0ca30c; --good-ink:#006300; --good-bg:#e8f5e8;
  --crit:#d03b3b; --crit-ink:#a32626; --crit-bg:#fbe9e9;
  --warn:#fab219; --warn-ink:#7a5200; --warn-bg:#fdf3da;
  --neut-bg:#f0efec; --cov:#2a78d6;
}
@media (prefers-color-scheme: dark){
  :root{
    --surface:#1a1a19; --page:#0d0d0d; --ink:#fff; --ink2:#c3c2b7; --muted:#898781;
    --grid:#2c2c2a; --baseline:#383835; --ring:rgba(255,255,255,.10);
    --good:#0ca30c; --good-ink:#4bc44b; --good-bg:#12290f;
    --crit:#e66767; --crit-ink:#f09090; --crit-bg:#331414;
    --warn:#fab219; --warn-ink:#f5c761; --warn-bg:#302408;
    --neut-bg:#262624; --cov:#3987e5;
  }
}
*{box-sizing:border-box}
body{margin:0;background:var(--page);color:var(--ink);
  font:15px/1.5 system-ui,-apple-system,"Segoe UI",sans-serif}
.wrap{max-width:1080px;margin:0 auto;padding:28px 24px 64px}
a{color:inherit}
code,.mono{font-family:ui-monospace,SFMono-Regular,Menlo,Consolas,monospace;font-size:.92em}
h1{font-size:22px;margin:0;font-weight:650}
h2{font-size:17px;margin:0 0 14px;font-weight:650}
h3{font-size:14px;margin:26px 0 10px;font-weight:650;color:var(--ink2);
  text-transform:uppercase;letter-spacing:.04em}
.sub{color:var(--ink2);font-size:13px;margin-top:4px}
header.top{display:flex;flex-wrap:wrap;align-items:baseline;gap:10px 16px;margin-bottom:18px}
.metachips{display:flex;flex-wrap:wrap;gap:8px;margin-left:auto}
.chip{border:1px solid var(--ring);background:var(--surface);border-radius:999px;
  padding:3px 12px;font-size:12.5px;color:var(--ink2)}
.chip b{color:var(--ink);font-weight:600}

.banner{display:flex;align-items:center;gap:14px;border-radius:10px;padding:16px 20px;
  margin-bottom:22px;border:1px solid var(--ring);border-left:6px solid var(--good);
  background:var(--good-bg)}
.banner.bad{border-left-color:var(--crit);background:var(--crit-bg)}
.banner .mark{font-size:26px;line-height:1;font-weight:700;color:var(--good-ink)}
.banner.bad .mark{color:var(--crit-ink)}
.banner .headline{font-size:17px;font-weight:650}
.banner .detail{font-size:13px;color:var(--ink2)}

nav.tabs{display:flex;flex-wrap:wrap;gap:4px;border-bottom:1px solid var(--grid);margin-bottom:22px}
nav.tabs button{appearance:none;border:0;background:none;color:var(--ink2);cursor:pointer;
  font:inherit;font-size:14px;font-weight:550;padding:9px 14px;border-radius:8px 8px 0 0;
  border-bottom:2px solid transparent;margin-bottom:-1px}
nav.tabs button:hover{background:var(--surface);color:var(--ink)}
nav.tabs button[aria-selected="true"]{color:var(--ink);border-bottom-color:var(--ink);font-weight:650}
nav.tabs .count{display:inline-block;min-width:18px;text-align:center;font-size:11.5px;
  border-radius:999px;padding:0 6px;margin-left:6px;background:var(--neut-bg);color:var(--ink2)}
nav.tabs .count.bad{background:var(--crit-bg);color:var(--crit-ink);font-weight:650}
section.view{display:none}
section.view.active{display:block}

.card{background:var(--surface);border:1px solid var(--ring);border-radius:10px;padding:18px 20px}
.tiles{display:grid;grid-template-columns:repeat(auto-fit,minmax(150px,1fr));gap:12px;margin-bottom:22px}
.tile{background:var(--surface);border:1px solid var(--ring);border-radius:10px;padding:14px 16px}
.tile .k{font-size:12.5px;color:var(--ink2);display:flex;align-items:center;gap:6px}
.tile .v{font-size:26px;font-weight:650;margin-top:2px}
.tile .v small{font-size:13px;font-weight:500;color:var(--muted)}
.tile.good .v{color:var(--good-ink)} .tile.bad .v{color:var(--crit-ink)}
.tile.warn .v{color:var(--warn-ink)}

table{width:100%;border-collapse:collapse;font-size:14px}
th{color:var(--muted);font-weight:550;font-size:12.5px;text-align:left;
  padding:6px 10px;border-bottom:1px solid var(--grid);white-space:nowrap}
td{padding:8px 10px;border-bottom:1px solid var(--grid);vertical-align:top}
tr:last-child td{border-bottom:0}
td.num,th.num{text-align:right;font-variant-numeric:tabular-nums}

.badge{display:inline-flex;align-items:center;gap:5px;border-radius:999px;padding:2px 10px;
  font-size:12px;font-weight:600;white-space:nowrap;border:1px solid var(--ring)}
.badge .ic{font-weight:700}
.badge.PASSING{background:var(--good-bg);color:var(--good-ink)}
.badge.FAILING{background:var(--crit-bg);color:var(--crit-ink)}
.badge.GAP{background:var(--warn-bg);color:var(--warn-ink)}
.badge.NOTRUN,.badge.neutral{background:var(--neut-bg);color:var(--ink2)}
.badge.stale{background:var(--warn-bg);color:var(--warn-ink)}
.tierchip{display:inline-block;border:1px solid var(--grid);border-radius:5px;background:var(--page);
  padding:1px 7px;font-size:11.5px;color:var(--ink2);text-transform:uppercase;letter-spacing:.03em}

.filters{display:flex;flex-wrap:wrap;gap:10px;align-items:center;margin-bottom:14px}
.filters label{font-size:12.5px;color:var(--ink2);display:flex;align-items:center;gap:6px}
.filters select{font:inherit;font-size:13.5px;color:var(--ink);background:var(--surface);
  border:1px solid var(--baseline);border-radius:7px;padding:5px 8px}
.filters .reset{appearance:none;font:inherit;font-size:12.5px;color:var(--ink2);cursor:pointer;
  background:none;border:1px solid var(--baseline);border-radius:7px;padding:5px 10px}
.filters .reset:hover{color:var(--ink)}
.filters .shown{margin-left:auto;font-size:12.5px;color:var(--muted)}

details.req{background:var(--surface);border:1px solid var(--ring);border-radius:10px;
  margin-bottom:8px;overflow:hidden}
details.req[open]{border-color:var(--baseline)}
details.req.deprecated{opacity:.62}
details.req summary{display:grid;grid-template-columns:118px 150px 1fr auto;gap:6px 14px;
  align-items:center;padding:11px 16px;cursor:pointer;list-style:none}
details.req summary::-webkit-details-marker{display:none}
details.req summary:hover{background:color-mix(in srgb,var(--grid) 30%,transparent)}
.req .rid{font-weight:650;font-size:13.5px;white-space:nowrap}
.req .rdesc{color:var(--ink2);font-size:13.5px}
.req .rmeta{display:flex;gap:8px;align-items:center;font-size:12px;color:var(--muted);white-space:nowrap}
.reqbody{border-top:1px solid var(--grid);padding:14px 16px;font-size:13.5px}
.reqbody .src{color:var(--ink2);margin-bottom:10px}
.testrow{display:flex;flex-wrap:wrap;gap:4px 12px;align-items:baseline;padding:6px 0;
  border-top:1px dashed var(--grid)}
.testrow:first-of-type{border-top:0}
.testrow .t-time{color:var(--muted);font-size:12px;font-variant-numeric:tabular-nums}
.failmsg{width:100%;background:var(--crit-bg);border:1px solid var(--ring);
  border-left:4px solid var(--crit);border-radius:6px;padding:8px 12px;margin-top:6px;
  font-size:12.5px;color:var(--ink)}
.failmsg pre{margin:6px 0 0;white-space:pre-wrap;word-break:break-word;font-size:11.5px;
  color:var(--ink2);max-height:180px;overflow:auto}
.skipmsg{width:100%;color:var(--warn-ink);font-size:12.5px;margin-top:2px}

.bars .featrow{display:grid;grid-template-columns:110px 1fr 210px;gap:6px 18px;
  align-items:center;padding:13px 0;border-bottom:1px solid var(--grid)}
.bars .featrow:last-child{border-bottom:0}
.featname{font-weight:650;text-transform:capitalize}
.featname .n{display:block;font-weight:400;font-size:12px;color:var(--muted)}
.barpair{display:grid;gap:7px}
.barline{display:grid;grid-template-columns:64px 1fr 46px;gap:10px;align-items:center;font-size:12px}
.barline .lbl{color:var(--ink2)}
.barline .pct{text-align:right;font-variant-numeric:tabular-nums;font-weight:600}
.track{height:12px;border-radius:4px;background:var(--neut-bg);position:relative;overflow:hidden}
.fill{position:absolute;inset:0 auto 0 0;border-radius:4px;min-width:2px}
.fill.cov{background:var(--cov)}
.fill.pass{background:var(--good)}
.featstats{display:flex;gap:6px;flex-wrap:wrap;justify-content:flex-end}

.empty{color:var(--muted);font-size:13.5px;padding:14px 4px;font-style:italic}
.note{font-size:12.5px;color:var(--muted);margin-top:14px}

footer.orphans{margin-top:40px;border-top:1px solid var(--grid);padding-top:22px}
footer.orphans .card{border-left:5px solid var(--warn)}
footer.orphans p{font-size:13px;color:var(--ink2);margin:4px 0 12px}
.pagefoot{margin-top:26px;font-size:12px;color:var(--muted)}
@media (max-width:760px){
  details.req summary{grid-template-columns:1fr auto}
  .req .rdesc{grid-column:1/-1}
  .bars .featrow{grid-template-columns:1fr;gap:10px}
  .featstats{justify-content:flex-start}
}
</style>
</head>
<body>
<script id="payload" type="application/json">__PAYLOAD__</script>
<div class="wrap">
  <header class="top">
    <div>
      <h1>FreshSlot — Requirement Dashboard</h1>
      <div class="sub">Live requirement status from the latest integration-test run</div>
    </div>
    <div class="metachips" id="metachips"></div>
  </header>

  <div class="banner" id="banner" role="status">
    <span class="mark" id="banner-mark" aria-hidden="true"></span>
    <div>
      <div class="headline" id="banner-headline"></div>
      <div class="detail" id="banner-detail"></div>
    </div>
  </div>

  <nav class="tabs" role="tablist" id="tabs"></nav>

  <section class="view" id="view-summary" role="tabpanel">
    <div class="tiles" id="summary-tiles"></div>
    <div class="card">
      <h2>Tests by tier</h2>
      <table id="tier-table"></table>
    </div>
    <div class="note" id="summary-note"></div>
  </section>

  <section class="view" id="view-requirements" role="tabpanel">
    <div class="filters" id="req-filters">
      <label>Feature <select id="f-feature"><option value="">all</option></select></label>
      <label>Tier <select id="f-tier"><option value="">all</option></select></label>
      <label>State <select id="f-state"><option value="">all</option></select></label>
      <button class="reset" id="f-reset" type="button">Reset</button>
      <span class="shown" id="f-shown"></span>
    </div>
    <div id="req-list"></div>
  </section>

  <section class="view" id="view-coverage" role="tabpanel">
    <div class="card bars" id="feature-bars">
      <h2>Coverage by feature</h2>
      <div id="featrows"></div>
      <div class="note">Covered = requirements with linked tests (registry status not
        “gap”). Passing = requirements whose linked tests are all green in this run.
        Deprecated requirements are excluded.</div>
    </div>
  </section>

  <section class="view" id="view-parity" role="tabpanel">
    <div class="card">
      <h2>v1 → v2 migration status</h2>
      <p class="sub" id="parity-sub" style="margin-bottom:14px"></p>
      <div id="parity-list"></div>
    </div>
  </section>

  <section class="view" id="view-risk" role="tabpanel">
    <h3 style="margin-top:0">Coverage gaps</h3>
    <div class="card"><table id="gap-table"></table></div>
    <h3 id="stale-h3">Stale verification</h3>
    <div class="card"><table id="stale-table"></table></div>
    <h3>Deprecated (excluded from metrics)</h3>
    <div class="card"><div id="deprecated-list" style="font-size:13.5px"></div></div>
  </section>

  <footer class="orphans" id="orphans"></footer>
  <div class="pagefoot" id="pagefoot"></div>
</div>

<script>
"use strict";
const D = JSON.parse(document.getElementById("payload").textContent);

/* ---------- helpers ---------- */
const $ = (id) => document.getElementById(id);
const esc = (s) => String(s ?? "").replace(/[&<>"']/g,
  (c) => ({"&":"&amp;","<":"&lt;",">":"&gt;",'"':"&quot;","'":"&#39;"}[c]));
const fmtSec = (s) => {
  if (s == null) return "—";
  if (s < 60) return s.toFixed(1) + "s";
  return Math.floor(s / 60) + "m " + Math.round(s % 60) + "s";
};
// State glyphs: shape + label everywhere, never color alone.
const STATE = {
  "PASSING": {ic: "✓", cls: "PASSING"},
  "FAILING": {ic: "✕", cls: "FAILING"},
  "GAP":     {ic: "▲", cls: "GAP"},
  "NOT RUN": {ic: "◌", cls: "NOTRUN"},
};
const TSTATE = {
  passed:  {ic: "✓", cls: "PASSING", label: "passed"},
  failed:  {ic: "✕", cls: "FAILING", label: "failed"},
  error:   {ic: "✕", cls: "FAILING", label: "error"},
  skipped: {ic: "◌", cls: "NOTRUN",  label: "skipped"},
  "not run": {ic: "◌", cls: "NOTRUN", label: "not in this run"},
};
const stateBadge = (state) => {
  const s = STATE[state];
  return `<span class="badge ${s.cls}"><span class="ic" aria-hidden="true">${s.ic}</span>${state}</span>`;
};
const testBadge = (status) => {
  const s = TSTATE[status] || TSTATE["not run"];
  return `<span class="badge ${s.cls}"><span class="ic" aria-hidden="true">${s.ic}</span>${s.label}</span>`;
};

/* ---------- header, banner, footer ---------- */
$("metachips").innerHTML = [
  `env <b>${esc(D.meta.env)}</b>`,
  `run <b>${esc(D.meta.runId)}</b>`,
  `generated <b>${esc(D.meta.generatedAt.replace("T", " "))}</b>`,
].map((c) => `<span class="chip">${c}</span>`).join("");

(function banner() {
  const t = D.summary.tests, r = D.summary.requirements;
  const bad = t.failed > 0;
  $("banner").classList.toggle("bad", bad);
  $("banner-mark").textContent = bad ? "✕" : "✓";
  $("banner-headline").textContent = bad
    ? `RUN FAILING — ${t.failed} of ${t.total} tests failed`
    : `RUN PASSING — all ${t.total - t.skipped} executed tests green`;
  $("banner-detail").textContent =
    `${r.PASSING} of ${r.total} requirements passing · ${r.FAILING} failing · ` +
    `${r.GAP} gaps · ${r["NOT RUN"]} not run · wall clock ${fmtSec(D.summary.wallClockSec)}`;
})();

$("pagefoot").textContent =
  `Generated by report-generator v${D.meta.toolVersion} from ${D.meta.reportsDir} + ` +
  `${D.meta.registryPath} · staleness threshold ${D.meta.staleDays} days`;

/* ---------- tabs ---------- */
// The Parity view covers migration verification: the parity tier plus the
// deliberately failing drift-demo tier (red there is the demo working).
const parityReqs = D.requirements.filter(
  (r) => (r.tier === "parity" || r.tier === "drift-demo") && !r.deprecated);
const TABS = [
  ["summary", "Run Summary", null],
  ["requirements", "Requirement Status",
    D.summary.requirements.FAILING + D.summary.requirements.GAP],
  ["coverage", "Coverage by Feature", null],
  ["parity", "Parity", parityReqs.filter((r) => r.state === "FAILING").length],
  ["risk", "Risk & Staleness", D.risk.gaps.length + D.risk.stale.length],
];
$("tabs").innerHTML = TABS.map(([id, label, n], i) =>
  `<button role="tab" data-tab="${id}" aria-selected="${i === 0}">${label}` +
  (n != null ? `<span class="count${n > 0 ? " bad" : ""}">${n}</span>` : "") +
  `</button>`).join("");
function showTab(id) {
  document.querySelectorAll("nav.tabs button").forEach((b) =>
    b.setAttribute("aria-selected", String(b.dataset.tab === id)));
  document.querySelectorAll("section.view").forEach((s) =>
    s.classList.toggle("active", s.id === "view-" + id));
}
$("tabs").addEventListener("click", (e) => {
  const b = e.target.closest("button[data-tab]");
  if (b) { showTab(b.dataset.tab); history.replaceState(null, "", "#" + b.dataset.tab); }
});
const initial = location.hash.slice(1);
showTab(TABS.some(([id]) => id === initial) ? initial : "summary");

/* ---------- run summary ---------- */
(function summary() {
  const t = D.summary.tests, r = D.summary.requirements;
  const tiles = [
    ["Tests passed", t.passed, t.passed === t.total ? "good" : "", "✓"],
    ["Tests failed", t.failed, t.failed ? "bad" : "good", t.failed ? "✕" : "✓"],
    ["Skipped", t.skipped, t.skipped ? "warn" : "", "◌"],
    ["Wall clock", fmtSec(D.summary.wallClockSec), "", "⏱"],
    ["Requirements passing", `${r.PASSING}<small> / ${r.total}</small>`,
      r.FAILING ? "" : "good", "✓"],
    ["Coverage gaps", r.GAP, r.GAP ? "warn" : "good", "▲"],
  ];
  $("summary-tiles").innerHTML = tiles.map(([k, v, cls, ic]) =>
    `<div class="tile ${cls}"><div class="k"><span aria-hidden="true">${ic}</span>${k}</div>` +
    `<div class="v">${v}</div></div>`).join("");

  const rows = D.summary.byTier.map((b) => {
    const total = b.total || 1;
    const seg = (n, color) => n ? `<span style="display:inline-block;height:12px;border-radius:4px;` +
      `min-width:6px;width:${Math.round(100 * n / total)}%;background:${color};margin-right:2px"></span>` : "";
    return `<tr><td><span class="tierchip">${esc(b.tier)}</span></td>` +
      `<td class="num">${b.total}</td><td class="num">${b.passed}</td>` +
      `<td class="num">${b.failed}</td><td class="num">${b.skipped}</td>` +
      `<td style="width:38%"><div style="white-space:nowrap;font-size:0">` +
      seg(b.passed, "var(--good)") + seg(b.failed, "var(--crit)") +
      seg(b.skipped, "var(--warn)") + `</div></td></tr>`;
  }).join("");
  $("tier-table").innerHTML =
    `<thead><tr><th>Tier</th><th class="num">Tests</th><th class="num">Passed</th>` +
    `<th class="num">Failed</th><th class="num">Skipped</th>` +
    `<th>Passed / failed / skipped</th></tr></thead><tbody>${rows}</tbody>`;
  $("summary-note").textContent =
    `${D.summary.suites} test suites · ${t.total} executed cases across ` +
    `${t.methods} test methods (decision-table rows and property tries count individually) · ` +
    `${t.errors} error(s) counted as failures · ` +
    `tier “unregistered” = tests with no registry entry (see footer).`;
})();

/* ---------- requirement status ---------- */
function reqCard(r) {
  const stale = r.staleByDate && !r.deprecated
    ? ` <span class="badge stale"><span class="ic" aria-hidden="true">◷</span>stale</span>` : "";
  const quar = r.quarantined && !r.deprecated
    ? ` <span class="badge stale"><span class="ic" aria-hidden="true">⚑</span>quarantined</span>` : "";
  const dep = r.deprecated
    ? ` <span class="badge neutral"><span class="ic" aria-hidden="true">⊘</span>deprecated</span>` : "";
  const tests = r.tests.length ? r.tests.map((t) => {
    const failedName = t.displayName && t.displayName !== t.name
      ? `<code>${esc(t.displayName)}</code> — ` : "";
    const fail = (t.status === "failed" || t.status === "error") && (t.message || t.detail)
      ? `<div class="failmsg">${failedName}<b>${esc(t.message || "(no message)")}</b>` +
        (t.detail ? `<pre>${esc(t.detail)}</pre>` : "") + `</div>` : "";
    const skip = t.status === "skipped" && t.message
      ? `<div class="skipmsg">◌ ${esc(t.message)}</div>` : "";
    const rows = t.invocations > 1
      ? `<span class="t-time">${t.invocations} rows</span>` : "";
    return `<div class="testrow">${testBadge(t.status)}<code>${esc(t.ref)}</code>${rows}` +
      `<span class="t-time">${t.timeSec != null ? fmtSec(t.timeSec) : ""}</span>${fail}${skip}</div>`;
  }).join("") : `<div class="empty">No linked tests — this requirement is a coverage gap.</div>`;
  return `<details class="req${r.deprecated ? " deprecated" : ""}" data-feature="${esc(r.feature)}"` +
    ` data-tier="${esc(r.tier)}" data-state="${esc(r.state)}"${r.state === "FAILING" ? " open" : ""}>` +
    `<summary>${stateBadge(r.state)}<span class="rid mono">${esc(r.id)}</span>` +
    `<span class="rdesc">${esc(r.description)}</span>` +
    `<span class="rmeta"><span class="tierchip">${esc(r.tier)}</span>${stale}${quar}${dep}` +
    `<span>verified ${esc(r.lastVerified)}</span></span></summary>` +
    `<div class="reqbody"><div class="src">Source: ${esc(r.source)}` +
    (r.decisionTable ? ` · Decision table: <code>${esc(r.decisionTable)}</code>` : "") +
    `</div>${tests}</div></details>`;
}

(function requirements() {
  const feats = [...new Set(D.requirements.map((r) => r.feature))].sort();
  const tiers = [...new Set(D.requirements.map((r) => r.tier))].sort();
  const states = ["FAILING", "GAP", "NOT RUN", "PASSING"];
  feats.forEach((f) => $("f-feature").insertAdjacentHTML("beforeend",
    `<option value="${esc(f)}">${esc(f)}</option>`));
  tiers.forEach((t) => $("f-tier").insertAdjacentHTML("beforeend",
    `<option value="${esc(t)}">${esc(t)}</option>`));
  states.forEach((s) => $("f-state").insertAdjacentHTML("beforeend",
    `<option value="${esc(s)}">${esc(s)}</option>`));

  $("req-list").innerHTML = D.requirements.map(reqCard).join("");

  function apply() {
    const f = $("f-feature").value, t = $("f-tier").value, s = $("f-state").value;
    let shown = 0;
    document.querySelectorAll("#req-list details.req").forEach((el) => {
      const ok = (!f || el.dataset.feature === f) && (!t || el.dataset.tier === t) &&
                 (!s || el.dataset.state === s);
      el.style.display = ok ? "" : "none";
      if (ok) shown++;
    });
    $("f-shown").textContent = `${shown} of ${D.requirements.length} requirements`;
  }
  ["f-feature", "f-tier", "f-state"].forEach((id) => $(id).addEventListener("change", apply));
  $("f-reset").addEventListener("click", () => {
    ["f-feature", "f-tier", "f-state"].forEach((id) => { $(id).value = ""; });
    apply();
  });
  apply();
})();

/* ---------- coverage by feature ---------- */
(function coverage() {
  $("featrows").innerHTML = D.features.map((f) => {
    const bar = (lbl, pct, cls) =>
      `<div class="barline"><span class="lbl">${lbl}</span>` +
      `<div class="track"><div class="fill ${cls}" style="width:${pct}%"></div></div>` +
      `<span class="pct">${pct}%</span></div>`;
    const gapchip = f.gaps
      ? `<span class="badge GAP"><span class="ic" aria-hidden="true">▲</span>${f.gaps} gap${f.gaps > 1 ? "s" : ""}</span>`
      : `<span class="badge neutral">no gaps</span>`;
    const failchip = f.failing
      ? `<span class="badge FAILING"><span class="ic" aria-hidden="true">✕</span>${f.failing} failing</span>` : "";
    return `<div class="featrow"><div class="featname">${esc(f.name)}` +
      `<span class="n">${f.total} requirement${f.total > 1 ? "s" : ""}</span></div>` +
      `<div class="barpair">${bar("covered", f.coveredPct, "cov")}${bar("passing", f.passingPct, "pass")}</div>` +
      `<div class="featstats">${failchip}${gapchip}</div></div>`;
  }).join("");
})();

/* ---------- parity ---------- */
(function parity() {
  const pass = parityReqs.filter((r) => r.state === "PASSING").length;
  $("parity-sub").textContent = parityReqs.length
    ? `Requirements proving the v2 API matches v1 behavior. ${pass} of ${parityReqs.length} parity requirements passing.`
    : "";
  $("parity-list").innerHTML = parityReqs.length
    ? parityReqs.map(reqCard).join("")
    : `<div class="empty">No parity-tier requirements in the registry.</div>`;
})();

/* ---------- risk & staleness ---------- */
(function risk() {
  const byId = Object.fromEntries(D.requirements.map((r) => [r.id, r]));
  const gaps = D.risk.gaps.map((id) => byId[id]);
  $("gap-table").innerHTML = gaps.length
    ? `<thead><tr><th>Requirement</th><th>Description</th><th>Source</th><th>Tier</th>` +
      `<th>Last verified</th></tr></thead><tbody>` +
      gaps.map((r) =>
        `<tr><td><span class="badge GAP"><span class="ic" aria-hidden="true">▲</span>GAP</span> ` +
        `<span class="mono">${esc(r.id)}</span></td><td>${esc(r.description)}</td>` +
        `<td>${esc(r.source)}</td><td><span class="tierchip">${esc(r.tier)}</span></td>` +
        `<td class="num">${esc(r.lastVerified)}</td></tr>`).join("") + `</tbody>`
    : `<tbody><tr><td class="empty">No coverage gaps. 🎉</td></tr></tbody>`;

  $("stale-h3").textContent = `Stale verification (older than ${D.meta.staleDays} days)`;
  const stale = D.risk.stale.map((s) => ({...byId[s.id], flagged: s.flagged}));
  $("stale-table").innerHTML = stale.length
    ? `<thead><tr><th>Requirement</th><th>Description</th><th>Why flagged</th>` +
      `<th class="num">Days since verified</th><th>State</th></tr></thead><tbody>` +
      stale.map((r) =>
        `<tr><td><span class="badge stale"><span class="ic" aria-hidden="true">◷</span>stale</span> ` +
        `<span class="mono">${esc(r.id)}</span></td><td>${esc(r.description)}</td>` +
        `<td>${r.flagged ? "registry status: <b>quarantined</b>" : ""}` +
        `${r.flagged && r.staleByDate ? " · " : ""}` +
        `${r.staleByDate ? `last verified ${esc(r.lastVerified)}` : ""}</td>` +
        `<td class="num">${r.daysSinceVerified}</td><td>${stateBadge(r.state)}</td></tr>`).join("") +
      `</tbody>`
    : `<tbody><tr><td class="empty">Nothing stale — all requirements verified within ` +
      `${D.meta.staleDays} days.</td></tr></tbody>`;

  $("deprecated-list").innerHTML = D.risk.deprecated.length
    ? D.risk.deprecated.map((id) =>
        `<div style="padding:3px 0"><span class="badge neutral"><span class="ic" aria-hidden="true">⊘</span>deprecated</span> ` +
        `<span class="mono">${esc(id)}</span> <span style="color:var(--ink2)">— ${esc(byId[id].description)}</span></div>`).join("")
    : `<div class="empty">None.</div>`;
})();

/* ---------- unregistered tests footer ---------- */
(function orphans() {
  if (!D.orphans.length) {
    $("orphans").innerHTML = `<div class="note">No unregistered tests — every executed test maps to a registry entry.</div>`;
    return;
  }
  $("orphans").innerHTML =
    `<div class="card"><h2><span aria-hidden="true" style="color:var(--warn-ink)">▲</span> ` +
    `Unregistered tests (${D.orphans.length})</h2>` +
    `<p>These tests ran but have no entry in <code>test-registry.yaml</code> — registry drift. ` +
    `Add them to a requirement or register the requirement they prove.</p>` +
    `<table><thead><tr><th>Test</th><th>Result</th><th class="num">Time</th><th>Report file</th></tr></thead><tbody>` +
    D.orphans.map((t) =>
      `<tr><td><code>${esc(t.ref)}</code></td><td>${testBadge(t.status)}</td>` +
      `<td class="num">${fmtSec(t.timeSec)}</td><td><code>${esc(t.sourceFile)}</code></td></tr>`).join("") +
    `</tbody></table></div>`;
})();
</script>
</body>
</html>
"""


if __name__ == "__main__":
    sys.exit(main())
