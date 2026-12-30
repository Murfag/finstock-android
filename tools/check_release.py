"""Verify the assembled release independently of JVM test compilation."""
import argparse
import hashlib
import re
from pathlib import Path
from zipfile import ZipFile

EXCLUDED = (".keystore", ".jks", ".p12", ".pem", ".data", ".fsb", ".sqlite", ".db", ".xls", ".xlsx")
PROBES = (b"org/robolectric/", b"org/dhatim/fastexcel/", b"org/apache/poi/",
          b"AcceptanceDbTest;", b"AcceptanceKt;", b"TransferInstrumentation;",
          b"com/patrykandpatrick/vico/", b"ChartInstrumentation;", b"io/finstock/pilot/ChartCheck;",
          b"OrderCheckKt;", b"io/finstock/pilot/VolumeKt;",
          b"QuotaRecoveryKt;", b"OfflineSessionKt;", b"StageExamplesKt;")
FEATURES = (b"MigrationForm;", b"DirectExpenseScreenKt;", b"MailPlan;", b"ReportScreenKt;",
            b"TaxReportKt;", b"StageAuditKt;", b"PmComparisonKt;")


def verify(path, revision=None):
    with ZipFile(path) as apk:
        names = apk.namelist()
        if len(set(names)) != len(names) or any(n.lower().endswith(EXCLUDED) for n in names):
            raise ValueError("Unexpected local data, key or duplicate APK member")
        if "AndroidManifest.xml" not in names or not apk.read("assets/ThirdParty.txt"):
            raise ValueError("Manifest or third-party notices missing")
        if revision:
            source = apk.read("META-INF/version-control-info.textproto").decode()
            if not re.fullmatch("[0-9a-f]{40}", revision) or f'revision: "{revision}"' not in source:
                raise ValueError("APK revision differs from the requested source")
        required = set(FEATURES)
        for name in names:
            if re.fullmatch(r"classes[0-9]*\.dex", name):
                dex = apk.read(name)
                if not dex.startswith(b"dex\n") or any(tag in dex for tag in PROBES):
                    raise ValueError("Unexpected bytecode or test dependency")
                required -= {tag for tag in FEATURES if b"Lio/finstock/pilot/" + tag in dex}
        if required:
            raise ValueError("Missing release features: " + str(sorted(required)))
        if apk.testzip():
            raise ValueError("Unreadable APK contents")
    return hashlib.sha256(path.read_bytes()).hexdigest()


if __name__ == "__main__":
    cli = argparse.ArgumentParser()
    cli.add_argument("apk", type=Path, nargs="?", default=Path("app/build/outputs/apk/release/app-release-unsigned.apk"))
    cli.add_argument("--revision")
    args = cli.parse_args()
    print(verify(args.apk, args.revision), args.apk.name)
