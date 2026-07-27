#!/usr/bin/env python3
"""Hivemind freshness check.

Scans for context sheets (markdown files whose YAML frontmatter has a
`covers` key, per engine/CONTRACT.md) and flags any sheet whose covered
files have changed in git since the commit recorded in `reviewed_at`.

Exit codes:
  0  always, unless --strict
  1  with --strict, if any sheet is STALE, MALFORMED, or UNREVIEWED

Stdlib only; requires a git checkout with history reaching each
reviewed_at commit (use fetch-depth: 0 in CI).

Usage:
  check-freshness.py [ROOT ...] [--strict]
"""

import argparse
import os
import re
import subprocess
import sys
from pathlib import Path

SHA_RE = re.compile(r"^[0-9a-f]{40}$")
SKIP_DIRS = {".git", "node_modules", "target", "dist", "__pycache__"}


def parse_frontmatter(text):
    """Parse the minimal YAML subset the contract uses: scalar values and
    flat lists of strings. Returns a dict, or None if no frontmatter."""
    if not text.startswith("---\n"):
        return None
    end = text.find("\n---", 4)
    if end == -1:
        return None
    fm, key = {}, None
    for raw in text[4:end].splitlines():
        line = raw.rstrip()
        if not line or line.lstrip().startswith("#"):
            continue
        item = re.match(r"^\s+-\s+(.*)$", line)
        if item and key:
            fm.setdefault(key, []).append(item.group(1).strip().strip("\"'"))
        elif re.match(r"^\S", line) and ":" in line:
            key, _, value = line.partition(":")
            key, value = key.strip(), value.strip().strip("\"'")
            if value:
                fm[key] = value
                key = None
        else:
            key = None
    return fm


def glob_to_regex(glob):
    """Translate a covers glob to a regex. `**` crosses path segments,
    `*` and `?` stay within one."""
    out, i = [], 0
    while i < len(glob):
        c = glob[i]
        if c == "*":
            if glob[i : i + 3] == "**/":
                out.append(r"(?:[^/]+/)*")
                i += 3
                continue
            if glob[i : i + 2] == "**":
                out.append(r".*")
                i += 2
                continue
            out.append(r"[^/]*")
        elif c == "?":
            out.append(r"[^/]")
        else:
            out.append(re.escape(c))
        i += 1
    return re.compile("^" + "".join(out) + "$")


def git(*args):
    return subprocess.run(
        ["git", *args], capture_output=True, text=True, check=False
    )


def find_sheets(roots):
    for root in roots:
        for dirpath, dirnames, filenames in os.walk(root):
            dirnames[:] = [d for d in dirnames if d not in SKIP_DIRS]
            for name in sorted(filenames):
                if not name.endswith((".md", ".md.tmpl")):
                    continue
                path = Path(dirpath) / name
                fm = parse_frontmatter(path.read_text(encoding="utf-8"))
                if fm is not None and "covers" in fm:
                    yield path, fm


def annotate(level, path, message):
    """Emit a GitHub Actions annotation when running in Actions."""
    if os.environ.get("GITHUB_ACTIONS"):
        print(f"::{level} file={path}::{message}")


def main():
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("roots", nargs="*", default=["."],
                    help="directories to scan for sheets (default: .)")
    ap.add_argument("--strict", action="store_true",
                    help="exit 1 on any STALE, MALFORMED, or UNREVIEWED sheet")
    args = ap.parse_args()

    problems = 0
    sheets = list(find_sheets(args.roots or ["."]))
    if not sheets:
        print("no context sheets found (no markdown with a `covers` frontmatter key)")
        return 0

    for path, fm in sheets:
        rel = os.path.relpath(path)
        covers = fm.get("covers")
        reviewed_at = fm.get("reviewed_at", "")
        if isinstance(covers, str):
            covers = [covers]

        if not covers or not reviewed_at:
            print(f"MALFORMED   {rel}: missing required field "
                  f"{'covers' if not covers else 'reviewed_at'} (see engine/CONTRACT.md)")
            annotate("warning", rel, "context sheet missing required frontmatter")
            problems += 1
            continue

        if not SHA_RE.match(reviewed_at):
            print(f"UNREVIEWED  {rel}: reviewed_at is not a full commit SHA "
                  f"({reviewed_at!r}) — sheet has never been verified")
            annotate("warning", rel, "context sheet has never been reviewed")
            problems += 1
            continue

        if git("cat-file", "-e", f"{reviewed_at}^{{commit}}").returncode != 0:
            print(f"MALFORMED   {rel}: reviewed_at commit {reviewed_at[:12]} "
                  f"not found in this repo (shallow clone? typo?)")
            annotate("warning", rel, "reviewed_at commit not found")
            problems += 1
            continue

        diff = git("diff", "--name-only", f"{reviewed_at}..HEAD")
        if diff.returncode != 0:
            print(f"MALFORMED   {rel}: git diff failed: {diff.stderr.strip()}")
            problems += 1
            continue

        regexes = [glob_to_regex(g) for g in covers]
        changed = [f for f in diff.stdout.splitlines()
                   if any(r.match(f) for r in regexes)]
        if changed:
            shown = ", ".join(changed[:5])
            more = f" (+{len(changed) - 5} more)" if len(changed) > 5 else ""
            print(f"STALE       {rel}: {len(changed)} covered file(s) changed "
                  f"since {reviewed_at[:12]}: {shown}{more}")
            annotate("warning", rel,
                     f"{len(changed)} covered file(s) changed since last review"
                     " — run hivemind-wrapup or hivemind-audit")
            problems += 1
        else:
            print(f"OK          {rel}")

    print(f"\n{len(sheets)} sheet(s) checked, {problems} flagged")
    return 1 if (args.strict and problems) else 0


if __name__ == "__main__":
    sys.exit(main())
