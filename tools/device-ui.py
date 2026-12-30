"""Smoke test of the debug APK on a newly provisioned GitHub Actions emulator."""
import os
import re
import subprocess
import time
import xml.etree.ElementTree as ET
from pathlib import Path

PACKAGE = "io.finstock.pilot"


def adb(*args, binary=False):
    data = subprocess.check_output(["adb", *args], timeout=35)
    return data if binary else data.decode("utf8").strip()


def screen():
    # Keep polling: Room may still be opening the database at the first frame.
    result = adb("exec-out", "uiautomator", "dump", "/dev/tty")
    if "<hierarchy" not in result or "</hierarchy>" not in result:
        return []
    root = ET.fromstring(result[result.index("<hierarchy"):result.index("</hierarchy>")+12])
    return [n.attrib for n in root.iter("node") if n.get("package") == PACKAGE]


def find(description, match, index=0):
    end = time.monotonic() + 55
    while time.monotonic() < end:
        nodes = [n for n in screen() if match(n)]
        if len(nodes) > index:
            return nodes[index]
        time.sleep(0.7)
    raise RuntimeError("Not found: " + description)


def text(value):
    return find(value, lambda n: n["text"] == value)


def tap(n):
    x, y, x1, y1 = map(int, re.findall(r"-?\d+", n["bounds"]))
    adb("shell", "input", "tap", str((x+x1)//2), str((y+y1)//2))


def fill(index, value):
    tap(find("field " + str(index), lambda n: n["class"] == "android.widget.EditText", index))
    adb("shell", "input", "text", value)
    text(value)


def snapshot(name):
    Path("evidence").mkdir(exist_ok=True)
    Path("evidence", name + ".png").write_bytes(adb("exec-out", "screencap", "-p", binary=True))


def start():
    adb("shell", "am", "start", "-W", "-n", PACKAGE + "/.MainActivity")


def main():
    if (os.getenv("GITHUB_ACTIONS") != "true" or adb("shell", "getprop", "ro.kernel.qemu") != "1"
            or adb("shell", "getprop", "ro.build.version.sdk") != "34"):
        raise RuntimeError("Requires a disposable API 34 CI emulator")
    if PACKAGE in adb("shell", "pm", "list", "packages", PACKAGE):
        raise RuntimeError("Refusing to use a pre-existing profile")
    adb("install", "-t", "app/build/outputs/apk/debug/app-debug.apk")
    try:
        start()
        text("10000,00 ₽")
        snapshot("01-start")
        tap(text("Расход"))
        fill(0, "125.50")
        fill(1, "Test")
        snapshot("02-entry")
        tap(text("Сохранить"))
        text("9874,50 ₽")
        text("-125,50 ₽")
        text("Test")
        snapshot("03-saved")
        adb("shell", "am", "force-stop", PACKAGE)
        start()
        text("9874,50 ₽")
        text("Test")
        text("-125,50 ₽")
        snapshot("04-reopened")
        tap(text("Отменить"))
        tap(text("Удалить"))
        text("10000,00 ₽")
        text("Начальный остаток карты 10 000 ₽. Пока записей нет.")
        snapshot("05-removed")
        print("PASS API 34: expense -> force-stop -> re-open -> remove")
    except Exception:
        snapshot("failure")
        print([(n.get("class"), n.get("text")) for n in screen()][:30])
        raise


if __name__ == "__main__":
    main()
