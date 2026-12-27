#!/usr/bin/env python3
"""Tests the budget check of tools/performance-lab/lab.py. Starts no server."""

import contextlib
import copy
import importlib.util
import io
import json
import tempfile
import unittest
from argparse import Namespace
from pathlib import Path

HERE = Path(__file__).resolve().parent
SPEC = importlib.util.spec_from_file_location("lab", HERE / "performance-lab" / "lab.py")
lab = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(lab)

WORKER = {"ItemGraph worker": {"cpu_ms_per_s": 1.0, "allocated_mb_per_s": 0.1}}
PHASE = {"tick_ms_average": 1.0, "tick_ms_p95_median_window": 1.5, "live_heap_mb": 200.0, "threads": WORKER}
GOOD = {
    "loader": "neoforge", "backend": "sqlite",
    "phases": {"idle": PHASE, "load": PHASE, "third_party": PHASE,
               "load_and_moderators": PHASE | {"lookups": {"ms_p95": 5.0, "answered": 400, "unanswered": 0}}},
    "counters": {"commitP95": "5ms", "correlationP95": "5ms", "queueRejectedItems": "0", "enqueueFailed": "0",
                 "persistFailedBatches": "0", "queryFailed": "0", "correlationFailed": "0"},
    "third_party_records": {"HOPPER minecraft:hopper": 1_000_000},
    "stall": {"tick_ms_p99": 1.0, "records_stored_afterwards": True},
    "stalled_stop": {"seconds": 1.0, "records_stored_after_restart": True},
    "normal_stop_seconds": 1.0,
}
CONTROL = {"loader": "neoforge", "backend": "none", "phases": {"idle": PHASE, "load": PHASE, "third_party": PHASE}}


class BudgetCheck(unittest.TestCase):
    def check(self, *reports) -> tuple[int, str]:
        with tempfile.TemporaryDirectory() as folder:
            for i, report in enumerate(reports):
                (Path(folder) / f"{i}.json").write_text(json.dumps(report))
            said = io.StringIO()
            with contextlib.redirect_stdout(io.StringIO()), contextlib.redirect_stderr(said):
                return lab.check(Namespace(reports=folder)), said.getvalue()

    def test_a_good_run_passes(self):
        self.assertEqual((0, ""), self.check(GOOD, CONTROL))

    def test_every_budget_can_fail(self):
        for change, name in [
            (lambda r: r["phases"]["load"].update(tick_ms_average=900.0), "load_tick_ms_added"),
            (lambda r: r["phases"]["load_and_moderators"]["lookups"].update(ms_p95=99_999.0), "lookup_p95_ms"),
            (lambda r: r["phases"]["load_and_moderators"]["lookups"].update(unanswered=1), "lookups_unanswered"),
            (lambda r: r["counters"].update(commitP95=">10000ms"), "commit_p95_ms"),
            (lambda r: r["counters"].update(queueRejectedItems="1"), "rejected_records"),
            (lambda r: r["counters"].update(persistFailedBatches="1"), "failed_operations"),
            (lambda r: r["stalled_stop"].update(seconds=900.0), "stalled_stop_seconds"),
            (lambda r: r["stalled_stop"].update(records_stored_after_restart=False), "stalled_records_stored"),
        ]:
            report = copy.deepcopy(GOOD)
            change(report)
            code, said = self.check(report, CONTROL)
            self.assertEqual(1, code, name)
            self.assertIn(f"{name} is", said)

    def test_a_run_without_its_control_fails(self):
        code, said = self.check(GOOD)
        self.assertEqual(1, code)
        self.assertIn("the run without ItemGraph is missing", said)

    def test_no_reports_fail(self):
        self.assertEqual(1, self.check()[0])


if __name__ == "__main__":
    unittest.main()
