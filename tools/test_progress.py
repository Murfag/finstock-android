"""Verify the public plan, acceptance links and cached spreadsheet counters."""
from collections import Counter
from pathlib import Path
import re
import unittest
from xml.etree import ElementTree as ET
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[1]
PLAN = ROOT / "docs/M00/FinStock-M00-progress.xlsx"
COVERAGE = ROOT / "docs/M15/Coverage.md"


class ProgressTest(unittest.TestCase):
    def test_progress(self):
        with ZipFile(PLAN) as book:
            self.assertIsNone(book.testzip())
            for path in book.namelist():
                if path.endswith((".xml", ".rels")):
                    ET.fromstring(book.read(path))
            for sheet, size in enumerate((98, 58, 17), 1):
                xml = ET.fromstring(book.read(f"xl/worksheets/sheet{sheet}.xml"))
                cells = {c.attrib["r"]: c for c in xml.findall(".//{*}c")}

                def value(address):
                    cell = cells[address]
                    return cell.findtext("{*}v") or cell.findtext("{*}is/{*}t") or ""

                def count(address):
                    self.assertIn("COUNTIFS", cells[address].findtext("{*}f"))
                    return int(value(address))

                lines = range(8, 8 + size)
                codes = {value(f"B{n}") for n in lines}
                self.assertEqual(len(codes), size)
                self.assertNotIn("", codes)
                self.assertEqual(count("B6"), size)
                totals = Counter(value(f"E{n}") for n in lines)
                for col in "EFGH":
                    self.assertEqual(count(col+"6"), totals[value(col+"5")])
                self.assertEqual(sum(count(col+"6") for col in "EFGH"), size)
                if sheet == 2:
                    doc = COVERAGE.read_text(encoding="utf-8")
                    self.assertEqual(codes, set(re.findall(r"^\| ([A-Z]\d\d) \|", doc, re.M)))
                    for link in re.findall(r"\]\(([^)]+\.kt)\)", doc):
                        self.assertTrue((COVERAGE.parent / link).is_file(), link)
