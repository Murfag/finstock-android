"""Fail on missing, changed or additional runtime artifacts in the standard debug APK."""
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
    print(compare(Path("docs/M00/Runtime.csv"), Path("app/build/inventory/runtime.tsv")), "runtime artifacts verified")
