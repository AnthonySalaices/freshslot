"""Unit tests for scripts/inventory_gherkin.py — stdlib unittest, no deps.

Run from the repo root:  python3 -m unittest discover -s scripts/tests -v
"""
import csv
import io
import sys
import unittest
from contextlib import redirect_stdout
from pathlib import Path

SCRIPTS_DIR = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(SCRIPTS_DIR))

import inventory_gherkin  # noqa: E402

FIXTURES = Path(__file__).resolve().parent / "fixtures"


def run_main(*argv):
    out = io.StringIO()
    with redirect_stdout(out):
        rc = inventory_gherkin.main(list(argv))
    return rc, out.getvalue()


class TestInventory(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.inventory = inventory_gherkin.collect(FIXTURES, tag=None)
        cls.by_name = {s["name"]: s for s in cls.inventory["scenarios"]}

    def test_summary_counts(self):
        self.assertEqual(self.inventory["features"], 2)
        self.assertEqual(self.inventory["rules"], 2)
        self.assertEqual(len(self.inventory["scenarios"]), 5)

    def test_feature_background_folded_and_marked(self):
        s = self.by_name["Booking before the delivery cutoff succeeds"]
        self.assertEqual(s["step_count"], 6)  # 2 background + 4 own
        self.assertTrue(s["rendered_steps"][0].endswith("[background]"))
        self.assertTrue(s["rendered_steps"][1].endswith("[background]"))
        self.assertIn("Given the store catalog", s["rendered_steps"][0])
        self.assertFalse(any("[background]" in r for r in s["rendered_steps"][2:]))

    def test_rule_background_folded_and_rule_recorded(self):
        s = self.by_name["Reschedule to a full flash slot keeps the original"]
        self.assertEqual(s["rule"], "A failed reschedule preserves the original reservation")
        self.assertEqual(s["step_count"], 5)  # 1 rule background + 4 own
        self.assertIn("existing CONFIRMED reservation", s["rendered_steps"][0])
        self.assertTrue(s["rendered_steps"][0].endswith("[background]"))

    def test_tags_merge_feature_rule_scenario(self):
        smoke = self.by_name["Booking before the delivery cutoff succeeds"]
        self.assertEqual(smoke["tags"], ["booking", "cutoff", "smoke"])
        rule_scenario = self.by_name["Reschedule to a full flash slot keeps the original"]
        self.assertEqual(rule_scenario["tags"], ["preserve-original", "reschedule"])

    def test_outline_examples_rows_across_blocks(self):
        outline = self.by_name["Cutoff boundary per service type"]
        self.assertEqual(outline["type"], "Scenario Outline")
        self.assertEqual(outline["examples_rows"], 3)  # 2 + 1, headers excluded
        # Examples tables must not be misattributed to the last step as a data table.
        self.assertFalse(any("[table" in r for r in outline["rendered_steps"]))

    def test_plain_scenario_has_null_examples(self):
        self.assertIsNone(self.by_name["Double cancel frees capacity exactly once"]["examples_rows"])

    def test_docstring_summarized_not_dumped(self):
        s = self.by_name["Reservation payload matches the contract"]
        rendered = " ".join(s["rendered_steps"])
        self.assertIn("[docstring 4 lines]", rendered)
        self.assertNotIn("reservationId", rendered)

    def test_data_table_summarized(self):
        s = self.by_name["Reschedule to a full flash slot keeps the original"]
        self.assertTrue(any("[table 2x2]" in r for r in s["rendered_steps"]))

    def test_star_step_kind_preserved(self):
        s = self.by_name["Double cancel frees capacity exactly once"]
        self.assertTrue(any(r.startswith("* the slot capacity") for r in s["rendered_steps"]))

    def test_tag_filter_with_and_without_at(self):
        for tag in ("smoke", "@smoke"):
            filtered = inventory_gherkin.collect(FIXTURES, tag=tag)["scenarios"]
            self.assertEqual([s["name"] for s in filtered],
                             ["Booking before the delivery cutoff succeeds"])


class TestOutputs(unittest.TestCase):
    def test_yaml_output_structure(self):
        rc, out = run_main(str(FIXTURES))
        self.assertEqual(rc, 0)
        self.assertIn("schema: gherkin-inventory/v1", out)
        self.assertIn("  scenarios: 5", out)
        self.assertIn("  scenario_outlines: 1", out)
        self.assertIn("  example_rows: 3", out)
        # Names with special characters are quoted (valid YAML via JSON strings).
        self.assertIn('- name: "Booking before the delivery cutoff succeeds"', out)
        self.assertIn("tags: [booking, cutoff, smoke]", out)

    def test_csv_output_parses(self):
        rc, out = run_main(str(FIXTURES), "--format", "csv")
        self.assertEqual(rc, 0)
        rows = list(csv.DictReader(io.StringIO(out)))
        self.assertEqual(len(rows), 5)
        self.assertEqual(set(rows[0]), set(inventory_gherkin.CSV_COLUMNS))
        outline = next(r for r in rows if r["type"] == "Scenario Outline")
        self.assertEqual(outline["examples_rows"], "3")
        self.assertIn(" | ", outline["steps"])

    def test_missing_directory_exits_2(self):
        rc, _ = run_main(str(FIXTURES / "nope"))
        self.assertEqual(rc, 2)


if __name__ == "__main__":
    unittest.main()
