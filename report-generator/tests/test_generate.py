"""Unit tests for report-generator/generate.py — stdlib unittest, no deps.

Run from the module directory:  python3 -m unittest discover -s tests -v
"""
import json
import re
import sys
import tempfile
import unittest
from datetime import date
from pathlib import Path
from types import SimpleNamespace

MODULE_DIR = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(MODULE_DIR))

import generate  # noqa: E402

FIXTURES = MODULE_DIR / "fixtures"
REPORTS = FIXTURES / "failsafe-reports"
REGISTRY = FIXTURES / "test-registry.yaml"


def make_args(**overrides):
    base = dict(reports=REPORTS, registry=REGISTRY, env="test", run_id="run-1",
                stale_days=30)
    base.update(overrides)
    return SimpleNamespace(**base)


class TestRegistryParse(unittest.TestCase):
    def setUp(self):
        self.entries = generate.parse_registry(REGISTRY)

    def test_entry_count_and_ids_unique(self):
        self.assertEqual(len(self.entries), 15)
        ids = [e["id"] for e in self.entries]
        self.assertEqual(len(ids), len(set(ids)))

    def test_scalar_fields(self):
        first = self.entries[0]
        self.assertEqual(first["id"], "PRD-cutoff-001")
        self.assertEqual(first["tier"], "smoke")
        self.assertEqual(first["status"], "active")
        self.assertEqual(first["last_verified"], "2026-07-02")
        self.assertEqual(first["decision_table"], "docs/decision-tables/cutoff-windows.md rows 1-6")

    def test_wrapper_header_and_null_scalar(self):
        # The repo registry wraps entries under top-level `schema:` + `tests:` keys
        # (the fixture mirrors that) and writes `decision_table: null` explicitly.
        gap = next(e for e in self.entries if e["id"] == "PRD-cutoff-003")
        self.assertIsNone(gap["decision_table"])

    def test_nested_tests_list(self):
        first = self.entries[0]
        self.assertEqual(first["tests"], [
            "com.freshslot.tests.CutoffIT#afterCutoffOrderRollsToNextSlot",
            "com.freshslot.tests.CutoffIT#beforeCutoffOrderKeepsSameDaySlot",
        ])

    def test_empty_tests_list_for_gap(self):
        gap = next(e for e in self.entries if e["id"] == "PRD-cutoff-003")
        self.assertEqual(gap["tests"], [])
        self.assertEqual(gap["status"], "active")  # GAP derives from the empty list

    def test_quotes_and_comments(self):
        with tempfile.TemporaryDirectory() as tmp:
            p = Path(tmp) / "r.yaml"
            p.write_text(
                "# leading comment\n"
                "- id: PRD-demo-001\n"
                "  description: 'quoted: value with colon'\n"
                '  source: "FreshSlot PRD §1"\n'
                "  tests:\n"
                "    - com.x.YIT#a\n"
                "  tier: smoke\n"
                "  status: active\n"
                "  last_verified: 2026-07-01\n")
            entries = generate.parse_registry(p)
        self.assertEqual(entries[0]["description"], "quoted: value with colon")
        self.assertEqual(entries[0]["source"], "FreshSlot PRD §1")

    def _expect_error(self, body, fragment):
        with tempfile.TemporaryDirectory() as tmp:
            p = Path(tmp) / "r.yaml"
            p.write_text(body)
            with self.assertRaisesRegex(generate.RegistryError, fragment):
                generate.parse_registry(p)

    def test_missing_required_key(self):
        self._expect_error(
            "- id: PRD-x-001\n  description: d\n  source: s\n"
            "  tests: []\n  tier: smoke\n  status: active\n", "last_verified")

    def test_invalid_tier(self):
        self._expect_error(
            "- id: PRD-x-001\n  description: d\n  source: s\n  tests: []\n"
            "  tier: nightly\n  status: active\n  last_verified: 2026-01-01\n",
            "invalid tier")

    def test_drift_demo_tier_accepted(self):
        with tempfile.TemporaryDirectory() as tmp:
            p = Path(tmp) / "r.yaml"
            p.write_text(
                "- id: PRD-x-001\n  description: d\n  source: s\n  tests:\n"
                "    - com.x.YIT#a\n  tier: drift-demo\n  status: active\n"
                "  last_verified: 2026-01-01\n")
            entries = generate.parse_registry(p)
        self.assertEqual(entries[0]["tier"], "drift-demo")

    def test_invalid_status_including_old_vocabulary(self):
        # "covered"/"gap"/"stale" were this tool's original vocabulary; the repo
        # contract (validate_registry.py) uses active|quarantined|deprecated.
        self._expect_error(
            "- id: PRD-x-001\n  description: d\n  source: s\n  tests: []\n"
            "  tier: smoke\n  status: covered\n  last_verified: 2026-01-01\n",
            "invalid status")

    def test_invalid_date(self):
        self._expect_error(
            "- id: PRD-x-001\n  description: d\n  source: s\n  tests: []\n"
            "  tier: smoke\n  status: active\n  last_verified: yesterday\n",
            "last_verified")

    def test_duplicate_id(self):
        entry = ("- id: PRD-x-001\n  description: d\n  source: s\n  tests: []\n"
                 "  tier: smoke\n  status: active\n  last_verified: 2026-01-01\n")
        self._expect_error(entry + entry, "duplicate id")


class TestReportsParse(unittest.TestCase):
    def setUp(self):
        self.tests, self.totals = generate.parse_reports(REPORTS)

    def test_counts(self):
        statuses = [t["status"] for t in self.tests.values()]
        self.assertEqual(len(statuses), 15)
        self.assertEqual(statuses.count("passed"), 12)
        self.assertEqual(statuses.count("failed"), 2)
        self.assertEqual(statuses.count("skipped"), 1)
        self.assertEqual(self.totals["suites"], 7)
        self.assertAlmostEqual(self.totals["wallClockSec"], 90.259, places=2)

    def test_failure_message_and_detail(self):
        t = self.tests["com.freshslot.tests.CutoffIT#cutoffBoundaryExactMinuteRejected"]
        self.assertEqual(t["status"], "failed")
        self.assertIn("expected: <REJECTED> but was: <ACCEPTED>", t["message"])
        self.assertIn("CutoffIT.java:118", t["detail"])

    def test_skipped_with_message(self):
        t = self.tests["com.freshslot.tests.CapacityIT#capacityRestoredOnCancellation"]
        self.assertEqual(t["status"], "skipped")
        self.assertIn("FS-1182", t["message"])

    def test_testcase_time_parsed(self):
        t = self.tests["com.freshslot.tests.parity.SlotParityIT#v1AndV2ReturnIdenticalSlotGrid"]
        self.assertAlmostEqual(t["timeSec"], 18.114)

    def test_testsuites_wrapper_and_error_node(self):
        xml = ("<testsuites><testsuite name='com.x.YIT' time='1.0' tests='1'>"
               "<testcase classname='com.x.YIT' name='boom' time='1.0'>"
               "<error message='java.net.ConnectException: refused' type='ConnectException'>"
               "stack</error></testcase></testsuite></testsuites>")
        with tempfile.TemporaryDirectory() as tmp:
            (Path(tmp) / "TEST-com.x.YIT.xml").write_text(xml)
            tests, totals = generate.parse_reports(Path(tmp))
        self.assertEqual(tests["com.x.YIT#boom"]["status"], "error")
        self.assertIn("ConnectException", tests["com.x.YIT#boom"]["message"])
        self.assertEqual(totals["suites"], 1)

    def test_parameterized_invocations_normalized_and_aggregated(self):
        # Real Failsafe names @ParameterizedTest invocations "method(Types)[n]".
        xml = ("<testsuite name='com.x.RowsIT' time='3.0' tests='3'>"
               "<testcase classname='com.x.RowsIT' name='rows(String, int)[1]' time='1.0'/>"
               "<testcase classname='com.x.RowsIT' name='rows(String, int)[2]' time='1.0'>"
               "<failure message='row 2 broke'>stack</failure></testcase>"
               "<testcase classname='com.x.RowsIT' name='rows(String, int)[3]' time='1.0'/>"
               "</testsuite>")
        with tempfile.TemporaryDirectory() as tmp:
            (Path(tmp) / "TEST-com.x.RowsIT.xml").write_text(xml)
            tests, _ = generate.parse_reports(Path(tmp))
        self.assertEqual(list(tests), ["com.x.RowsIT#rows"])
        agg = tests["com.x.RowsIT#rows"]
        self.assertEqual(agg["invocations"], 3)
        self.assertEqual(agg["status"], "failed")           # worse outcome wins
        self.assertEqual(agg["message"], "row 2 broke")
        self.assertEqual(agg["displayName"], "rows(String, int)[2]")
        self.assertEqual(agg["counts"], {"passed": 2, "failed": 1})
        self.assertAlmostEqual(agg["timeSec"], 3.0)

    def test_duplicate_ref_keeps_worse_outcome(self):
        fail = ("<testsuite name='com.x.YIT' time='1' tests='1'>"
                "<testcase classname='com.x.YIT' name='t' time='1'>"
                "<failure message='m'>s</failure></testcase></testsuite>")
        ok = ("<testsuite name='com.x.YIT' time='1' tests='1'>"
              "<testcase classname='com.x.YIT' name='t' time='1'/></testsuite>")
        with tempfile.TemporaryDirectory() as tmp:
            (Path(tmp) / "TEST-a.xml").write_text(fail)
            (Path(tmp) / "TEST-b.xml").write_text(ok)
            tests, _ = generate.parse_reports(Path(tmp))
        self.assertEqual(tests["com.x.YIT#t"]["status"], "failed")
        # Rerun leftovers must not inflate totals: same invocation counted once.
        self.assertEqual(tests["com.x.YIT#t"]["invocations"], 1)
        self.assertEqual(tests["com.x.YIT#t"]["counts"], {"failed": 1})


class TestMergeStates(unittest.TestCase):
    def setUp(self):
        self.tests, _ = generate.parse_reports(REPORTS)
        self.registry = generate.parse_registry(REGISTRY)
        self.states = {e["id"]: generate.compute_state(e, self.tests)
                       for e in self.registry}

    def test_passing_all_green(self):
        self.assertEqual(self.states["PRD-cutoff-001"], "PASSING")
        self.assertEqual(self.states["PRD-capacity-004"], "PASSING")

    def test_failing_any_red(self):
        self.assertEqual(self.states["PRD-cutoff-002"], "FAILING")
        # one of two parity tests failed -> FAILING
        self.assertEqual(self.states["PRD-pricing-003"], "FAILING")

    def test_gap_by_status_or_no_tests(self):
        self.assertEqual(self.states["PRD-cutoff-003"], "GAP")
        self.assertEqual(self.states["PRD-capacity-003"], "GAP")

    def test_not_run_when_test_missing_from_run(self):
        self.assertEqual(self.states["PRD-cutoff-004"], "NOT RUN")

    def test_not_run_when_test_skipped(self):
        self.assertEqual(self.states["PRD-capacity-002"], "NOT RUN")

    def test_error_counts_as_failing(self):
        entry = {"status": "active", "tests": ["com.x.YIT#t"]}
        state = generate.compute_state(
            entry, {"com.x.YIT#t": {"status": "error"}})
        self.assertEqual(state, "FAILING")

    def test_feature_derivation(self):
        self.assertEqual(generate.feature_of("PRD-cutoff-004"), "cutoff")
        self.assertEqual(generate.feature_of("FS-CUTOFF-001"), "cutoff")  # repo id style
        self.assertEqual(generate.feature_of("PRD-x"), "other")


class TestOrphans(unittest.TestCase):
    def test_orphan_detected_and_registered_not_flagged(self):
        tests, _ = generate.parse_reports(REPORTS)
        registry = generate.parse_registry(REGISTRY)
        orphans = {t["ref"] for t in generate.find_orphans(registry, tests)}
        self.assertEqual(orphans,
                         {"com.freshslot.tests.SlotSearchIT#fuzzySearchReturnsRankedSlots"})


class TestPayload(unittest.TestCase):
    def setUp(self):
        tests, totals = generate.parse_reports(REPORTS)
        registry = generate.parse_registry(REGISTRY)
        self.payload = generate.build_payload(
            registry, tests, totals, make_args(), today=date(2026, 7, 10))
        self.by_id = {r["id"]: r for r in self.payload["requirements"]}

    def test_requirement_summary_counts(self):
        r = self.payload["summary"]["requirements"]
        self.assertEqual(r["total"], 14)          # 15 minus 1 deprecated
        self.assertEqual(r["deprecated"], 1)
        self.assertEqual(r["FAILING"], 2)
        self.assertEqual(r["GAP"], 2)
        self.assertEqual(r["NOT RUN"], 2)
        self.assertEqual(r["PASSING"], 8)

    def test_sort_failing_and_gap_first(self):
        states = [r["state"] for r in self.payload["requirements"]
                  if not r["deprecated"]]
        self.assertEqual(states, sorted(states, key=generate.STATE_ORDER.get))
        self.assertTrue(self.payload["requirements"][-1]["deprecated"])

    def test_stale_by_quarantine_and_by_date(self):
        stale = {s["id"]: s for s in self.payload["risk"]["stale"]}
        self.assertIn("PRD-pricing-004", stale)        # registry status: quarantined
        self.assertTrue(stale["PRD-pricing-004"]["flagged"])
        self.assertIn("PRD-cutoff-004", stale)         # last_verified 2026-06-01, >30d
        self.assertFalse(stale["PRD-cutoff-004"]["flagged"])
        self.assertNotIn("PRD-cutoff-001", stale)
        self.assertNotIn("PRD-notify-003", stale)      # deprecated excluded

    def test_deprecated_excluded_from_features(self):
        notify = next(f for f in self.payload["features"] if f["name"] == "notify")
        self.assertEqual(notify["total"], 2)
        self.assertEqual(notify["passingPct"], 100)

    def test_feature_math(self):
        cutoff = next(f for f in self.payload["features"] if f["name"] == "cutoff")
        self.assertEqual(cutoff["total"], 4)
        self.assertEqual(cutoff["gaps"], 1)
        self.assertEqual(cutoff["coveredPct"], 75)
        self.assertEqual(cutoff["passingPct"], 25)

    def test_by_tier_includes_unregistered_bucket(self):
        tiers = {b["tier"]: b for b in self.payload["summary"]["byTier"]}
        self.assertEqual(tiers["unregistered"]["total"], 1)
        self.assertEqual(tiers["parity"]["total"], 3)
        self.assertEqual(tiers["parity"]["failed"], 1)
        self.assertEqual(tiers["smoke"]["failed"], 0)

    def test_missing_test_marked_not_run_in_requirement(self):
        req = self.by_id["PRD-cutoff-004"]
        self.assertEqual(req["tests"][0]["status"], "not run")


class TestEndToEnd(unittest.TestCase):
    def test_main_generates_selfcontained_html(self):
        with tempfile.TemporaryDirectory() as tmp:
            out = Path(tmp) / "dist" / "dashboard.html"
            rc = generate.main([
                "--reports", str(REPORTS), "--registry", str(REGISTRY),
                "--out", str(out), "--env", "staging", "--run-id", "ci-42"])
            self.assertEqual(rc, 0)
            html = out.read_text(encoding="utf-8")
        # payload embedded and parseable
        m = re.search(r'<script id="payload" type="application/json">(.*?)</script>',
                      html, re.S)
        self.assertIsNotNone(m)
        payload = json.loads(m.group(1).replace("<\\/", "</"))
        self.assertEqual(payload["meta"]["env"], "staging")
        self.assertEqual(payload["meta"]["runId"], "ci-42")
        self.assertEqual(len(payload["orphans"]), 1)
        # self-contained: no external fetches
        for pattern in ('src="http', "src='http", 'href="http', "@import", "url(http"):
            self.assertNotIn(pattern, html)
        # embedded JSON cannot terminate its own script block early
        self.assertNotIn("</", m.group(1))

    def test_main_bad_reports_dir_exits_2(self):
        with tempfile.TemporaryDirectory() as tmp:
            rc = generate.main([
                "--reports", str(Path(tmp) / "nope"), "--registry", str(REGISTRY),
                "--out", str(Path(tmp) / "d.html")])
        self.assertEqual(rc, 2)

    def test_main_bad_registry_exits_2(self):
        with tempfile.TemporaryDirectory() as tmp:
            bad = Path(tmp) / "bad.yaml"
            bad.write_text("- id: PRD-x-001\n  tier: smoke\n")
            rc = generate.main([
                "--reports", str(REPORTS), "--registry", str(bad),
                "--out", str(Path(tmp) / "d.html")])
        self.assertEqual(rc, 2)


if __name__ == "__main__":
    unittest.main()
