"""Join the two Gradle inventories to declared licenses in the local POM cache."""
import argparse
import csv
from pathlib import Path
import xml.etree.ElementTree as ET


def entries(path):
    with path.open(encoding="utf-8") as file:
        return set(tuple(row) for row in csv.reader(file, delimiter="\t"))


def declaration(cache, group, name, version, depth=0):
    if depth > 8:
        return "CHECK PARENT", "", ""
    origin = ":".join((group, name, version))
    folder = cache / "caches" / "modules-2" / "files-2.1" / group / name / version
    metadata = list(folder.glob("*/*.pom"))
    if len(metadata) != 1:
        return "CHECK POM", "", origin
    root = ET.parse(metadata[0]).getroot()
    licenses = root.findall("{*}licenses/{*}license")
    parent = root.find("{*}parent")
    if not licenses and parent is not None:
        coords = [parent.findtext("{*}" + k) for k in ("groupId", "artifactId", "version")]
        if all(coords) and all("/" not in v and v not in (".", "..") for v in coords):
            return declaration(cache, *coords, depth+1)
    def collect(tag):
        return " | ".join(" ".join((x.findtext("{*}" + tag) or "").split()) for x in licenses)
    return collect("name") or "CHECK PARENT", collect("url"), origin


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    for arg in ("cache", "base", "excel", "output"):
        p.add_argument(arg, type=Path)
    args = p.parse_args()
    base, excel = entries(args.base), entries(args.excel)
    if not base or not excel:
        raise SystemExit("Empty dependency inventory")
    with args.output.open("w", encoding="utf-8", newline="") as file:
        out = csv.writer(file, lineterminator="\n")
        out.writerow(["Scope", "Module", "Version", "Artifact", "SHA-256", "License in POM", "License URL", "POM origin"])
        for row in sorted(base | excel):
            group, name, version, artifact, digest = row
            license_name, url, origin = declaration(args.cache, group, name, version)
            scope = "both" if row in base & excel else "base" if row in base else "excel"
            values = [scope, group + ":" + name, version, artifact, digest, license_name, url, origin]
            out.writerow(["'" + v if v.startswith(("=", "+", "-", "@")) else v for v in values])
    print("base", len(base), "excel", len(excel), "unique", len(base | excel))
