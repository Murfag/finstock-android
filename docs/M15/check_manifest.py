"""Inspect a compiled release with Android Build Tools 35 aapt. No device or account access."""
import argparse
from pathlib import Path
import re
import subprocess

APP = "io.finstock.pilot"
POLICY = {
    ("activity", APP+".MainActivity"): (True, None),
    ("service", APP+".BackupJob"): (False, "android.permission.BIND_JOB_SERVICE"),
    ("receiver", APP+".DueReceiver"): (False, None),
    ("service", "androidx.room.MultiInstanceInvalidationService"): (False, None),
    ("provider", "androidx.startup.InitializationProvider"): (False, None),
    ("receiver", "androidx.profileinstaller.ProfileInstallReceiver"): (True, "android.permission.DUMP"),
}
USES = {"android.permission." + perm for perm in
        ["INTERNET", "ACCESS_NETWORK_STATE", "POST_NOTIFICATIONS", "RECEIVE_BOOT_COMPLETED"]}
USES.add(APP+".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")


def sections(tree):
    current = None
    for line in tree.splitlines():
        element = re.match(r"^\s*E: (\S+)", line)
        if element:
            if current:
                yield current
            current = (element[1], {})
            continue
        attr = re.match(r'^\s*A: android:(\w+)\(0x[\da-f]+\)=(.+)$', line)
        if attr and current:
            value = attr[2]
            text = re.match(r'^"([^"]*)"', value)
            flag = re.fullmatch(r'\(type 0x12\)0x(0|ffffffff)', value)
            current[1][attr[1]] = text[1] if text else (flag[1] != "0" if flag else value)
    if current:
        yield current


def review(tree):
    elements = list(sections(tree))
    apps = [attrs for name, attrs in elements if name == "application"]
    if len(apps) != 1 or apps[0].get("name") != APP+".PilotApplication":
        raise ValueError("Unexpected application")
    app = apps[0]
    if (app.get("allowBackup") is not False or app.get("usesCleartextTraffic") is not False
            or app.get("debuggable", False) is not False or app.get("testOnly", False) is not False):
        raise ValueError("Review backup, HTTP or debug flags")
    permissions = {a.get("name") for t, a in elements if t.startswith("uses-permission")}
    if permissions != USES:
        raise ValueError("Permission set changed")
    components = {}
    for kind, attrs in elements:
        if kind in {"instrumentation", "activity-alias"}:
            raise ValueError("Unexpected entry point")
        if kind not in {"activity", "service", "receiver", "provider"}:
            continue
        key = (kind, attrs.get("name"))
        if key in components:
            raise ValueError("Repeated component")
        components[key] = (attrs.get("exported"), attrs.get("permission"))
    if components != POLICY:
        raise ValueError("Component or required permission changed")


def check(path):
    def dump(*args):
        return subprocess.check_output(["aapt", "dump", *args], text=True, encoding="utf-8", timeout=60)
    if not dump("badging", path).startswith("package: name='"+APP+"' "):
        raise ValueError("Unexpected package")
    tree = dump("xmltree", path, "AndroidManifest.xml")
    review(tree)
    # Negative controls modify in-memory text only. Never edit or install the APK.
    mutations = [
        tree.replace("android.permission.DUMP", "other.permission"),
        tree.replace("android.permission.INTERNET", "android.permission.CAMERA"),
        tree.replace("android:allowBackup", "missing"),
        tree.replace("android:usesCleartextTraffic", "missing"),
        tree.replace("android:exported", "missing"),
        tree + "\n E: instrumentation (line=1)",
        tree + "\n E: provider (line=1)",
    ]
    for sample in mutations:
        try:
            review(sample)
        except ValueError:
            continue
        raise AssertionError("Manifest negative control was not detected")
    print(f"{len(POLICY)} components, {len(USES)} permissions, {len(mutations)} negative controls verified")


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("apk", type=Path)
    check(cli.parse_args().apk)
