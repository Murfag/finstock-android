"""Fail on missing, changed or additional runtime artifacts in the debug and release APKs."""
import csv
from pathlib import Path


def compare(baseline, resolved):
    with baseline.open(encoding="utf-8") as file:
        expected = {(*item["Module"].split(":"), item["Version"], item["Artifact"], item["SHA-256"])
                    for item in csv.DictReader(file) if item["Scope"] in {"both", "base"}}
    with resolved.open(encoding="utf-8") as file:
        actual = set(map(tuple, csv.reader(file, delimiter="\t")))
    if not expected or actual != expected:
        raise ValueError(f"Unreviewed runtime changes: added {sorted(actual-expected)}, missing {sorted(expected-actual)}")
    return len(actual)


if __name__ == "__main__":
    for variant, name in [("debug", "runtime.tsv"), ("release", "release.tsv")]:
        count = compare(Path("docs/M00/Runtime.csv"), Path("app/build/inventory") / name)
        print(variant, count, "runtime artifacts verified")
    with Path("docs/M00/Runtime.csv").open(encoding="utf-8") as file:
        notices = [r for r in csv.DictReader(file) if r["Scope"] in {"both", "base"}]
    expected = sorted(r["Module"] + ":" + r["Version"] for r in notices)
    declared = Path("app/src/main/assets/ThirdParty.txt").read_text(encoding="utf-8").splitlines()
    if declared[-len(expected):] != expected or any("Apache" not in r["License in POM"] for r in notices):
        raise ValueError("Update third-party notices and verify license terms")
