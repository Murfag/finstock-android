"""Check the binding from the approved requirement set to passing JVM methods."""
import csv
import importlib.util
from pathlib import Path
import unittest

PROTOCOL = Path(__file__).resolve().parents[1] / "docs" / "M15"
spec = importlib.util.spec_from_file_location("finstock_protocol", PROTOCOL / "verification.py")
report = importlib.util.module_from_spec(spec)
spec.loader.exec_module(report)


class TraceTests(unittest.TestCase):
    def test_require_complete_unambiguous_proof(self):
        with (PROTOCOL / "Checks.tsv").open(encoding="utf-8") as file:
            cases = list(csv.DictReader(file, delimiter="\t"))
        proof = {item["test"]: [("mock", "example")] for item in cases}
        output = report.requirement_checks(proof)
        self.assertEqual(sum("Совпало |" in r for r in output), 58)
        key = cases[0]["test"]
        proof[key].append(("mock", "another suite"))
        with self.assertRaises(ValueError):
            report.requirement_checks(proof)
        del proof[key]
        with self.assertRaises(ValueError):
            report.requirement_checks(proof)

    def test_incomplete_or_repeated_results_do_not_count(self):
        required = {"One": 2, "Two": 1}
        report.validate_coverage(required, {"One": ["a", "b"], "Two": ["c"]})
        for result in ({"One": ["a", "b"]}, {"One": ["a"], "Two": ["c"]},
                       {"One": ["a", "a"], "Two": ["c"]}, {}):
            with self.assertRaises(ValueError):
                report.validate_coverage(required, result)
