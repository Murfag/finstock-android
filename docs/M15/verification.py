"""Publish only the allowlisted names and outcomes from the synthetic JVM run."""
from pathlib import Path
import re
import subprocess
from xml.etree import ElementTree


def main():
    root = Path(__file__).resolve().parents[2]
    base = root / "app/build/test-results/testDebugUnitTest"
    git = lambda *args: subprocess.check_output(["git", *args], cwd=root, text=True).strip()
    if git("status", "--porcelain", "--", "app"):
        raise ValueError("Commit or remove pending app changes first")
    ref = git("rev-parse", "HEAD")
    version = re.search("versionName '([^']+)'", (root/"app/build.gradle").read_text()).group(1)
    groups = []
    count = 0
    suites = set()
    for path in sorted(base.glob("TEST-io.finstock.pilot.*.xml")):
        xml = ElementTree.parse(path).getroot()
        name = xml.attrib["name"].removeprefix("io.finstock.pilot.")
        if not re.fullmatch(r"[a-zA-Z0-9_]+Test", name):
            raise ValueError("Unexpected suite name")
        tests = sorted(x.attrib["name"] for x in xml.findall("testcase"))
        if (not tests or len(tests) != int(xml.attrib["tests"]) or
                any(xml.attrib[k] != "0" for k in ("failures", "errors", "skipped")) or
                any(not re.fullmatch("[a-zA-Z0-9_]+", n) for n in tests)):
            raise ValueError(name)
        source, = (root/"app/src").glob("*/java/io/finstock/pilot/"+name+".*")
        source_path = source.relative_to(root)
        url = f"https://github.com/Murfag/finstock-android/blob/{ref}/{source_path}"
        groups.append(f"| [{name}]({url}) | {len(tests)} | "+", ".join(f"`{t}`" for t in tests)+" |")
        count += len(tests)
        suites.add(name)
    if not {"AcceptanceDbTest", "JournalScreenTest", "ExcelTest", "DirectExpenseDbTest",
            "MigrationDbTest", "ReportDbTest", "TransferDbTest"}.issubset(suites):
        raise ValueError("Run both uiProbe and excelProbe")
    output = [f"# Протокол {version}", "",
              f"[Исходная ревизия](https://github.com/Murfag/finstock-android/commit/{ref}). "
              f"Число успешных тестов — {count}. Тестовых классов — {len(groups)}. Пропусков нет.", "",
              "Каждая ссылка ведёт к входным данным и проверяемым значениям на момент прогона. "
              "JVM 17 и Robolectric API 34. Результаты эмуляторов Android и испытания на телефоне учитываются отдельно.", "",
              "| Группа | Прошли | Сценарии |", "|---|---:|---|", *groups, ""]
    Path(__file__).with_name("Verification.md").write_text("\n".join(output), encoding="utf-8")
    print(count, "verified in", len(groups), "suites")


if __name__ == "__main__":
    main()
