"""Compare the working register against the original Russian project documents."""
import csv
import unittest
from zipfile import ZipFile
from pathlib import Path
from xml.etree import ElementTree as ET
import re
docs = Path(__file__).resolve().parents[1] / "docs"
book = docs / "M00/FinStock-M00-progress.xlsx"


def paragraphs(file):
    with ZipFile(docs / file) as f:
        doc = ET.fromstring(f.read("word/document.xml"))
    return ["".join(n.text or "" for n in p.iterfind(".//{*}t")).strip()
            for p in doc.iterfind(".//{*}p")]


plan = paragraphs("План_реализации_1.1.docx")
spec = paragraphs("Функциональная_спецификация_1.0.docx")

def rows(n):
    with ZipFile(book) as f:
        table = ET.fromstring(f.read(f"xl/worksheets/sheet{n}.xml"))
    for row in table.findall(".//{*}row"):
        if int(row.get("r")) >= 8:
            cells = {c.get("r")[0]: c.findtext("{*}is/{*}t") for c in row}
            yield cells["B"], cells["D"]


def descriptions(lines):
    module = ""
    for i, line in enumerate(lines):
        header = re.match(r"^\d{2}\s+(M\d{2})\.", line)
        if header:
            module = header.group(1)
        if re.match(r"^19\s+", line):
            module = ""
        task = re.fullmatch(r"(\d{2})\. (.+)", line)
        if module and task:
            yield module + "." + task[1], task[2] + ". " + lines[i+1]
        case = re.fullmatch(r"([ИК]\d{2})\. (.+)", line)
        if case:
            yield case[1], case[2] + ". " + lines[i+1]
        if re.fullmatch(r"[A-Z]\d{2}", line):
            yield line, lines[i+1]


class SpecificationTest(unittest.TestCase):
    def test_each_open_task_has_evidence_owner_input_and_next_step(self):
        with ZipFile(book) as f:
            table = ET.fromstring(f.read("xl/worksheets/sheet1.xml"))
        pending = []
        for row in table.findall(".//{*}row"):
            if int(row.get("r")) < 8:
                continue
            cells = {c.get("r")[0]: c.findtext("{*}is/{*}t") for c in row}
            if cells["E"] != "Готово":
                pending.append(cells["B"])
        page = docs / "M15/Readiness.md"
        listed = []
        for line in page.read_text(encoding="utf-8").splitlines():
            if not line.startswith("| M"):
                continue
            key, state, evidence, owner, followup = map(str.strip, line.strip("|").split("|"))
            self.assertIn(state, {"Код готов", "Частично", "На месте"})
            self.assertTrue(owner and followup, key)
            link = re.search(r"\]\(([^)#]+)\)", evidence)
            self.assertIsNotNone(link, key)
            self.assertTrue((page.parent / link[1]).is_file(), key)
            listed.append(key)
        self.assertCountEqual(listed, pending)

    def test_sections_and_decisions(self):
        self.assertEqual("Функциональная спецификация приложения", spec[1])
        self.assertEqual([int(s[:2]) for s in spec if re.match(r"^\d\d\s{2,}", s)], list(range(2, 28)))
        self.assertEqual([s[:2] for s in spec if re.match(r"^Q\d\.", s)], [f"Q{i}" for i in range(1, 9)])

    def test_register_against_original_texts(self):
        sources = list(descriptions(plan)) + list(descriptions(spec))
        self.assertEqual(len(sources), len(dict(sources)), "Duplicated source identifier")
        entries = []
        for i, size in enumerate([98, 58, 17], 1):
            sheet = list(rows(i))
            self.assertEqual(size, len(sheet))
            entries.extend(sheet)
        self.assertCountEqual(sources, entries)

    def test_requirement_checks(self):
        coverage = (docs / "M15/Coverage.md").read_text(encoding="utf-8")
        texts = re.findall(r"^\| ([A-Z]\d{2}) \| (.*?) \| ", coverage, re.M)
        self.assertCountEqual(texts, rows(2))
        with (docs / "M15/Checks.tsv").open(encoding="utf-8") as f:
            cases = list(csv.DictReader(f, delimiter="\t"))
        self.assertCountEqual([row["code"] for row in cases], [key for key, _ in texts])
        for row in cases:
            self.assertTrue(all(row.get(k) for k in ("test", "fixture", "expected")), row["code"])

    def test_task_evidence_including_completed_work(self):
        with (docs / "M15/TaskChecks.tsv").open(encoding="utf-8") as f:
            tasks = list(csv.DictReader(f, delimiter="\t"))
        self.assertEqual([r["task"] for r in tasks], [key for key, _ in rows(1)])
        sections = {s[:2] for s in spec if re.match(r"^\d\d\s{2,}", s)}
        methods = []
        for name in ("test", "uiProbe", "probeTest"):
            for path in (docs.parent / "app/src" / name).rglob("*Test.*"):
                if path.suffix in (".kt", ".java"):
                    methods.extend(re.findall(r"\b(?:fun|void)\s+(\w+)\s*\(", path.read_text(encoding="utf-8")))
        documentary = {"M00.00", "M00.01", "M00.02", "M01.00", "M01.01", "M15.00", "M15.04"}
        for row in tasks:
            with self.subTest(task=row["task"]):
                self.assertIn(row["section"], sections)
                self.assertTrue(row["review"].strip())
                for source in row["sources"].split(","):
                    path = (docs.parent / source).resolve()
                    self.assertTrue(path.is_relative_to(docs.parent) and path.is_file(), source)
                if row["task"] in documentary:
                    self.assertEqual(row["test"], "-")
                else:
                    self.assertEqual(methods.count(row["test"]), 1, row["test"])
