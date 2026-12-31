"""Publish only the allowlisted names and outcomes from the synthetic JVM run."""
from pathlib import Path
import csv
import re
import subprocess
from xml.etree import ElementTree


def requirement_checks(proof):
    here = Path(__file__).parent
    with (here/"Checks.tsv").open(encoding="utf-8") as file:
        cases = list(csv.DictReader(file, delimiter="\t"))
    coverage=(here/"Coverage.md").read_text(encoding="utf-8")
    keys = set(re.findall(r"^\| ([A-Z]\d{2}) \|",coverage,re.MULTILINE))
    if len(cases)!=58 or {row["code"] for row in cases}!=keys or len(keys)!=58:
        raise ValueError("Check all 58 requirement IDs")
    output = ["## Контрольные примеры по требованиям", "",
              "Каждая строка указывает один проверенный пример для требования. "
              "Код теста по ссылке содержит точные входные данные и ожидаемые значения. "
              "«Совпало» означает, что все проверки этого примера выполнены. "
              "Прочие условия и ограничения приёмки перечислены в [матрице](Coverage.md). "
              "Данные вымышленные. Результаты относятся к версии и ревизии в начале протокола.", "",
              "| Код | Среда | Входные данные или действие | Ожидается | Получено | Проверка |",
              "|---|---|---|---|---|---|"]
    for row in cases:
        choices=proof.get(row["test"],[])
        if len(choices)!=1:
            raise ValueError(f"{row['code']} needs one passing test, got {len(choices)}")
        environment, link=choices[0]
        if not all(row.get(k) and "|" not in row[k] for k in ("fixture","expected")):
            raise ValueError(row["code"])
        output.append(f"| {row['code']} | {environment} | {row['fixture']} | {row['expected']} | Совпало | {link} |")
    return output+[""]


def plan_checks(proof):
    """Bind task references to executed tests, not just source declarations."""
    with Path(__file__).with_name("TaskChecks.tsv").open(encoding="utf-8") as stream:
        tasks = list(csv.DictReader(stream, delimiter="\t"))
    if len(tasks) != 98 or len({t["task"] for t in tasks}) != 98:
        raise ValueError("Expected 98 distinct plan tasks")
    documents = []
    for task in tasks:
        if task["test"] == "-":
            documents.append(task["task"])
        elif len(proof.get(task["test"], [])) != 1:
            raise ValueError("Missing or ambiguous executed test for " + task["task"])
    scenarios = {f"К{n:02}": "k01ThroughK08" for n in range(1, 9)}
    scenarios.update({
        "И01": "k01ThroughK08PaidInFullBeforeShipment",
        "И02": "splitOrderWithPausedBatchAndTwoReceipts",
        "И03": "delayedFreightAndUnknownOpeningValue",
        "И04": "correctionAndPrepaymentAreAtomic",
        "И05": "customTwoStageRunKeepsItsOwnNorms",
        "И06": "delayedFreightAndUnknownOpeningValue",
        "И07": "abortAfterFirstLegAndRetry",
        "И08": "offlineMonthBoundarySurvivesReopensAndRetroactiveCorrection",
        "И09": "stageExportExplainsEachOutputWithoutCountingTransfersAsProfit",
    })
    output = [
        "## Задачи и сценарии", "",
        f"У {len(tasks)-len(documents)} из {len(tasks)} задач в [реестре](TaskChecks.tsv) "
        "проверена ссылка на успешно выполненный тест. Отдельно проверяются документы и сборка для "
        + ", ".join(documents) + ".", "",
        "К01–К08 выполняются в одной цепочке. В таблице приведена автоматизированная часть сценариев. "
        "Для И08 дополнительно нужен протокол смены сети, для И09 — сверка печатных форм на Android. "
        "Успех примера не означает приёмку задачи целиком.", "",
        "| Сценарий | Среда | Проверка |", "|---|---|---|"
    ]
    for code, method in scenarios.items():
        if len(proof.get(method, [])) != 1:
            raise ValueError("Missing or ambiguous executed test for " + code)
        environment, link = proof[method][0]
        output.append(f"| {code} | {environment} | {link} |")
    return output + [""]


def validate_coverage(required, reported):
    if not required or not reported or set(required)!=set(reported):
        raise ValueError(f"Different test suites: {sorted(set(required)^set(reported))}")
    for name, count in required.items():
        if count<=0 or len(reported[name])!=count or len(set(reported[name]))!=count:
            raise ValueError(f"Missing or duplicated tests in {name}")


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
    suites = {}
    required = {}
    for folder in ("test", "uiProbe", "probeTest"):
        for path in (root/"app/src"/folder).rglob("*Test.*"):
            if path.suffix not in (".kt", ".java"):
                continue
            if path.stem in required:
                raise ValueError("Duplicate test class "+path.stem)
            required[path.stem]=len(re.findall(r"@Test\b", path.read_text(encoding="utf-8")))
    proof = {}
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
        source_path = source.relative_to(root).as_posix()
        url = f"https://github.com/Murfag/finstock-android/blob/{ref}/{source_path}"
        groups.append(f"| [{name}]({url}) | {len(tests)} | "+", ".join(f"`{t}`" for t in tests)+" |")
        body=source.read_text(encoding="utf-8")
        for method in tests:
            found=re.search(r"\b(?:fun|void)\s+"+re.escape(method)+r"\s*\(",body)
            if not found:
                raise ValueError("Stale method "+name+"."+method)
            else:
                line=body.count("\n",0,found.start())+1
                environment="Robolectric 34" if "RobolectricTestRunner" in body else "JVM 17"
                proof.setdefault(method,[]).append((environment, f"[{name}.{method}]({url}#L{line})"))
        count += len(tests)
        if name in suites:
            raise ValueError("Duplicated report "+name)
        suites[name]=tests
    validate_coverage(required, suites)
    output = [f"# Протокол {version}", "",
              f"[Исходная ревизия](https://github.com/Murfag/finstock-android/commit/{ref}). "
              f"Число успешных тестов — {count}. Тестовых классов — {len(groups)}. Пропусков нет.", "",
              "Каждая ссылка ведёт к входным данным и проверяемым значениям на момент прогона. "
              "JVM 17 и Robolectric API 34. Результаты эмуляторов Android и испытания на телефоне учитываются отдельно.", "",
              "| Группа | Прошли | Сценарии |", "|---|---:|---|", *groups, ""]
    output.extend(requirement_checks(proof))
    output.extend(plan_checks(proof))
    Path(__file__).with_name("Verification.md").write_text("\n".join(output), encoding="utf-8")
    print(count, "verified in", len(groups), "suites")


if __name__ == "__main__":
    main()
