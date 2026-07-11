#!/usr/bin/env python3
"""Validate test-registry.yaml against the actual *IT test methods in api-tests.

Fails (exit 1) when:
  * any *IT test method in the codebase is not registered,
  * any registry entry points at a test method or class that does not exist,
  * a test method is registered more than once,
  * an entry is malformed (missing/invalid fields, bad tier/status/date),
  * a referenced decision table or source document does not exist.

Standard library only, by design: CI can run it anywhere with a bare python3.
The registry must stay within the simple YAML subset this parser understands
(flat entries, single-line scalars, one string-list per entry) — a constraint,
but one that keeps the source of truth grep-able and diff-reviewable.
"""

from __future__ import annotations

import re
import sys
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parent.parent
REGISTRY = REPO_ROOT / "test-registry.yaml"
TESTS_ROOT = REPO_ROOT / "api-tests" / "src" / "test" / "java"

REQUIRED_FIELDS = ("id", "description", "source", "decision_table",
                   "tests", "tier", "status", "last_verified")
VALID_TIERS = {"smoke", "regression", "parity", "drift-demo", "extended"}
VALID_STATUSES = {"active", "quarantined", "deprecated"}
TEST_ANNOTATIONS = re.compile(r"@(Test|ParameterizedTest|RepeatedTest|Property)\b")
METHOD_SIGNATURE = re.compile(
    r"^(?:public\s+|protected\s+|private\s+)?(?:static\s+)?(?:final\s+)?"
    r"(?:void|boolean)\s+(\w+)\s*\(")


def parse_registry(path: Path) -> list[dict]:
    """Minimal parser for the registry's constrained YAML subset."""
    entries: list[dict] = []
    entry: dict | None = None
    in_tests_list = False

    for lineno, raw in enumerate(path.read_text().splitlines(), start=1):
        line = raw.rstrip()
        stripped = line.strip()
        if not stripped or stripped.startswith("#"):
            continue
        if stripped == "tests:" and not line.startswith(" "):
            continue  # the top-level 'tests:' key
        if stripped.startswith("schema:") and not line.startswith(" "):
            continue

        if re.match(r"^  - id:", line):
            entry = {"id": stripped.split(":", 1)[1].strip(), "_line": lineno}
            entries.append(entry)
            in_tests_list = False
            continue

        if entry is None:
            fail(f"{path.name}:{lineno}: content before the first '- id:' entry: {stripped!r}")

        if re.match(r"^    tests:\s*$", line):
            entry["tests"] = []
            in_tests_list = True
            continue

        if in_tests_list and re.match(r"^      - ", line):
            entry["tests"].append(stripped[2:].strip())
            continue

        match = re.match(r"^    (\w+):\s*(.*)$", line)
        if match:
            in_tests_list = False
            key, value = match.group(1), match.group(2).strip().strip('"').strip("'")
            entry[key] = None if value == "null" else value
            continue

        fail(f"{path.name}:{lineno}: line outside the supported YAML subset: {raw!r}")

    return entries


def discover_test_methods(root: Path) -> dict[str, Path]:
    """Return {fully.qualified.Class#method: file} for every *IT test method."""
    methods: dict[str, Path] = {}
    for java_file in sorted(root.rglob("*IT.java")):
        source = java_file.read_text()
        source = re.sub(r"/\*.*?\*/", "", source, flags=re.S)   # block comments/javadoc
        source = re.sub(r"//[^\n]*", "", source)                # line comments
        package_match = re.search(r"^package\s+([\w.]+);", source, flags=re.M)
        if not package_match:
            fail(f"{java_file}: could not determine package")
        fqcn = f"{package_match.group(1)}.{java_file.stem}"

        pending_annotation = False
        for line in source.splitlines():
            stripped = line.strip()
            if TEST_ANNOTATIONS.match(stripped):
                pending_annotation = True
                continue
            signature = METHOD_SIGNATURE.match(stripped)
            if signature and pending_annotation:
                methods[f"{fqcn}#{signature.group(1)}"] = java_file
                pending_annotation = False
    return methods


def fail(message: str) -> None:
    print(f"REGISTRY INVALID: {message}", file=sys.stderr)
    sys.exit(1)


def main() -> None:
    problems: list[str] = []

    entries = parse_registry(REGISTRY)
    if not entries:
        fail("no entries found in test-registry.yaml")

    discovered = discover_test_methods(TESTS_ROOT)
    if not discovered:
        fail(f"no *IT test methods discovered under {TESTS_ROOT}")

    seen_ids: set[str] = set()
    registered: dict[str, str] = {}  # test ref -> entry id

    for entry in entries:
        eid = entry.get("id", "<missing id>")
        where = f"entry '{eid}' (line {entry.get('_line', '?')})"

        for field in REQUIRED_FIELDS:
            if field not in entry:
                problems.append(f"{where}: missing required field '{field}'")
        if eid in seen_ids:
            problems.append(f"{where}: duplicate id")
        seen_ids.add(eid)

        if entry.get("tier") not in VALID_TIERS:
            problems.append(f"{where}: tier {entry.get('tier')!r} not in {sorted(VALID_TIERS)}")
        if entry.get("status") not in VALID_STATUSES:
            problems.append(f"{where}: status {entry.get('status')!r} not in {sorted(VALID_STATUSES)}")
        if not re.fullmatch(r"\d{4}-\d{2}-\d{2}", entry.get("last_verified") or ""):
            problems.append(f"{where}: last_verified must be YYYY-MM-DD")

        source = entry.get("source") or ""
        source_path = REPO_ROOT / source.split("#", 1)[0]
        if not source_path.is_file():
            problems.append(f"{where}: source document does not exist: {source}")

        table = entry.get("decision_table")
        if table is not None and not (REPO_ROOT / table).is_file():
            problems.append(f"{where}: decision_table does not exist: {table}")

        refs = entry.get("tests") or []
        if not refs:
            problems.append(f"{where}: 'tests' list is empty")
        for ref in refs:
            if ref in registered:
                problems.append(f"{where}: {ref} already registered under '{registered[ref]}'")
            registered[ref] = eid
            if ref not in discovered:
                problems.append(f"{where}: registered test does not exist in the codebase: {ref}")

    for ref, java_file in sorted(discovered.items()):
        if ref not in registered:
            problems.append(
                f"UNREGISTERED TEST: {ref} ({java_file.relative_to(REPO_ROOT)}) — "
                f"add it to test-registry.yaml")

    if problems:
        print(f"REGISTRY INVALID — {len(problems)} problem(s):", file=sys.stderr)
        for problem in problems:
            print(f"  * {problem}", file=sys.stderr)
        sys.exit(1)

    print(f"Registry OK: {len(entries)} entries cover all "
          f"{len(discovered)} test methods in {len({str(f) for f in discovered.values()})} IT classes.")


if __name__ == "__main__":
    main()
