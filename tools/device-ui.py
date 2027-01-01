"""Smoke test of debug or locally signed release APKs on a newly provisioned GitHub Actions emulator."""
import os
import re
import subprocess
import time
import xml.etree.ElementTree as ET

PACKAGE = "io.finstock.pilot"


def adb(*args, binary=False, timeout=35):
    data = subprocess.check_output(["adb", *args], timeout=timeout)
    return data if binary else data.decode("utf8").strip()


def screen():
    # Keep polling: Room may still be opening the database at the first frame.
    result = adb("exec-out", "uiautomator", "dump", "/dev/tty")
    if "<hierarchy" not in result or "</hierarchy>" not in result:
        return []
    root = ET.fromstring(result[result.index("<hierarchy"):result.index("</hierarchy>")+12])
    nodes = [n for n in root.iter("node") if n.get("package") == PACKAGE]
    # Compose can expose the label as an enabled TextView even while the
    # surrounding Button cannot be pressed. Use the action's bounds and state.
    for node in nodes:
        if node.get("text") in ("Сохранить PIN", "Войти"):
            parent = {child: owner for owner in nodes for child in owner}
            action = node
            while action is not None and action.get("clickable") != "true" and action.get("class") != "android.widget.Button":
                action = parent.get(action)
            if action is not None:
                if action.get("enabled") != "true" or action.get("clickable") != "true":
                    node.set("enabled", "false")
                elif action.get("bounds"):
                    node.set("bounds", action.get("bounds"))
    return [node.attrib for node in nodes]


def find(description, match, index=0, ready=None):
    end = time.monotonic() + 55
    while time.monotonic() < end:
        nodes = [n for n in screen() if match(n)]
        if len(nodes) > index and (ready is None or ready(nodes[index])):
            return nodes[index]
        time.sleep(0.7)
    window = adb("shell", "dumpsys", "window")
    print("Application focused:", any("mCurrentFocus" in row and PACKAGE in row for row in window.splitlines()))
    print("Application node count:", len(screen()))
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


def hide_keyboard():
    if "mInputShown=true" in adb("shell", "dumpsys", "input_method"):
        adb("shell", "input", "keyevent", "BACK")
        time.sleep(0.45)


def confirm_recovery_saved():
    # Test profile only. A closing IME can still be moving the form after
    # input text returns. Require two matching, keyboard-free observations.
    bounds = None
    attempts = 0
    retry_at = 0.0
    end = time.monotonic() + 55
    while time.monotonic() < end:
        if "mInputShown=true" in adb("shell", "dumpsys", "input_method"):
            hide_keyboard()
            bounds = None
            continue
        toggles = [n for n in screen() if n.get("checkable") == "true"]
        if len(toggles) != 1 or toggles[0].get("enabled") != "true":
            bounds = None
        else:
            node = toggles[0]
            if node.get("checked") == "true":
                return
            current = node.get("bounds")
            if (current and current == bounds and node.get("checked") == "false"
                    and attempts < 3 and time.monotonic() >= retry_at):
                tap(node)
                attempts += 1
                retry_at = time.monotonic() + 3
                bounds = None
            else:
                bounds = current
        time.sleep(0.45)
    raise RuntimeError("Recovery confirmation remained unavailable")


def setup_state(nodes):
    """Reduce a transient UI tree to a fixed label and a public control's bounds."""
    def contains(label):
        return any(n.get("text") == label for n in nodes)

    if contains("Коды не совпадают") or contains("Не удалось проверить доступ. Откройте приложение заново."):
        raise RuntimeError("Initial PIN was rejected")
    if contains("Введите PIN"):
        raise RuntimeError("Unexpected lock before starting the sample")
    if contains("Пример M00"):
        return "sample", None
    if contains("Начать учёт"):
        return "welcome", None
    if not contains("Создайте PIN") and not contains("Сохранить PIN"):
        return "transition", None
    if not any(n.get("checkable") == "true" and n.get("checked") == "true" for n in nodes):
        return "unchecked", None
    save = next((n for n in nodes if n.get("text") == "Сохранить PIN" and
                 n.get("enabled") == "true" and n.get("bounds")), None)
    return ("ready", save["bounds"]) if save else ("not ready", None)


def setup_focused():
    focus = [line for line in adb("shell", "dumpsys", "window").splitlines()
             if "mCurrentFocus" in line]
    reject_dialog(focus, "before initial save")
    return bool(focus) and all(PACKAGE + "/" in line for line in focus)


def press_setup(bounds):
    # Give the cold, scrollable Compose form a frame between down and up.
    # Use one stationary touch, well below the long-press threshold.
    x, y, right, bottom = map(int, re.findall(r"-?\d+", bounds))
    if right <= x or bottom <= y:
        raise RuntimeError("Invalid setup button area")
    point = (str((x+right)//2), str((y+bottom)//2))
    adb("shell", "input", "swipe", *point, *point, "120")


def wait_for_first_profile():
    # Only the disposable, newly installed baseline reaches this step. Never
    # retry a PIN submission, reset storage, or log a node from this screen.
    deadline = time.monotonic() + 70
    submitted = False
    previous = None
    state = "initial"
    while time.monotonic() < deadline:
        state, bounds = setup_state(screen())
        if state in ("sample", "welcome"):
            if not submitted:
                raise RuntimeError("Setup skipped the PIN action")
            # Leave the choice to the caller. Transfer tests require empty storage.
            hide_keyboard()
            return
        if not submitted and state == "ready":
            if "mInputShown=true" in adb("shell", "dumpsys", "input_method"):
                hide_keyboard()
                previous = None
            elif not setup_focused():
                # A cold launcher or transient system window can intercept
                # a tap even when accessibility still exposes the form.
                previous = None
            elif bounds == previous:
                press_setup(bounds)
                submitted = True
            else:
                previous = bounds
        else:
            previous = None
        time.sleep(.5)
    raise RuntimeError("First launch did not reach welcome screen (submitted=%s, state=%s)" % (submitted, state))


def focus_initial_editor(index):
    """Wait for the first-run editor to settle before entering anything."""
    deadline = time.monotonic() + 55
    previous = None
    attempts = 0
    retry_at = 0.0
    while time.monotonic() < deadline:
        nodes = screen()
        editors = [n for n in nodes if n.get("class") == "android.widget.EditText"]
        # Never carry coordinates across an IME resize or a window change.
        if not setup_focused() or not any(n.get("text") in ("Создайте PIN", "Сохранить PIN")
                                          for n in nodes) or len(editors) != 2:
            previous = None
        else:
            target = editors[index]
            bounds = target.get("bounds", "")
            coords = list(map(int, re.findall(r"-?\d+", bounds)))
            usable = (target.get("enabled") == "true" and len(coords) == 4
                      and coords[2] > coords[0] and coords[3] > coords[1])
            current = (bounds, target.get("focused") == "true") if usable else None
            if current and current == previous:
                if current[1]:
                    return
                if attempts < 3 and time.monotonic() >= retry_at:
                    # Only refocus. Never retry text input or the submit action.
                    tap({"bounds": bounds})
                    attempts += 1
                    retry_at = time.monotonic() + 2
                    current = None
            previous = current
        time.sleep(.35)
    raise RuntimeError("Initial editor never settled")


def credentials(first):
    # Synthetic test only. Never save the screen tree, recovery code or login screen.
    text("Создайте PIN" if first else "Введите PIN")
    for index in range(2 if first else 1):
        if first:
            focus_initial_editor(index)
        else:
            tap(find("secret field", lambda n: n["class"] == "android.widget.EditText", index))
            find("focused secret field", lambda n: n["class"] == "android.widget.EditText",
                 index, ready=lambda n: n.get("focused") == "true")
        adb("shell", "input", "text", "184203")
        hide_keyboard()
    if first:
        confirm_recovery_saved()
        wait_for_first_profile()
    else:
        tap(find("enabled PIN action", lambda n: n["text"] == "Войти" and n.get("enabled") == "true"))


class ColdLauncherAnr(RuntimeError):
    """The test package was absent when the disposable launcher stopped responding."""


def reject_dialog(focus, phase):
    """Log only fixed categories. Never print raw titles or other package names."""
    for line in focus:
        title = line.lower()
        if "application not responding" in title or "anrdialog" in title:
            kind = "ANR"
        elif any(tag in title for tag in ("application error", "has stopped", "crashdialog")):
            kind = "crash"
        elif "permissioncontroller" in title or "grantpermissionsactivity" in title:
            kind = "permission"
        else:
            continue
        owner = next((label for token, label in (
            (PACKAGE.lower(), "FinStock"), ("launcher", "launcher"),
            ("systemui", "System UI"), ("permissioncontroller", "permissions")
        ) if token in title), "unknown")
        message = f"Unexpected window {phase} (dialog, {kind}, {owner})"
        if phase == "before installation" and kind == "ANR" and owner == "launcher" and len(focus) == 1:
            raise ColdLauncherAnr(message)
        raise RuntimeError(message)


def wait_for_home(phase="before baseline launch"):
    """Only on the dedicated emulator, before the first activity launch."""
    adb("shell", "input", "keyevent", "KEYCODE_WAKEUP")
    adb("shell", "wm", "dismiss-keyguard")
    # The home screen can regain focus after BOOT_COMPLETED.
    settled = 0
    interruptions = 0
    for _ in range(45):
        focus = [line for line in adb("shell", "dumpsys", "window").splitlines()
                 if "mCurrentFocus" in line]
        # A transient boot window can overlap the first launcher frames.
        # Observe only. Do not tap, dismiss or launch anything until the home
        # screen alone has held focus for three consecutive samples.
        reject_dialog(focus, phase)
        visible = [line.lower() for line in focus if not line.strip().lower().endswith("=null")]
        if visible and all("launcher" in line for line in visible):
            settled += 1
            if settled == 3:
                if interruptions:
                    print("Cold boot settled after transient focus samples:", interruptions)
                return
        else:
            settled = 0
            if visible:
                interruptions += 1
                if interruptions >= 15:
                    raise RuntimeError(f"Unexpected window {phase} (persistent)")
        time.sleep(1)
    raise RuntimeError("Cold emulator never settled on its home screen")


def check_empty_launcher():
    """Run after verifying package absence, before any install or test inputs."""
    if os.getenv("RUNNER_ENVIRONMENT") == "github-hosted":
        try:
            wait_for_home("before installation")
        except ColdLauncherAnr as error:
            # Reserved for the outer CI supervisor. No installation or UI test
            # has started yet. Never use this code after adb install.
            print(error, flush=True)
            marker = os.environ.get("FINSTOCK_COLD_LAUNCHER_MARKER")
            if not marker:
                raise
            with open(marker, "x", encoding="ascii") as out:
                out.write("before-install")
            raise SystemExit(75) from None


def check_launch_events():
    # Failure diagnostics for the disposable emulator. Do not dump logcat or
    # task contents, which may contain personal data on other devices.
    events = adb("shell", "logcat", "-d", "-b", "events", "-s",
                 "am_crash", "am_anr", "am_kill", "wm_finish_activity")
    own = [line for line in events.splitlines() if PACKAGE in line]
    if any("am_crash" in line or "am_anr" in line for line in own):
        raise RuntimeError("Crash or ANR during cold startup")
    print("Launcher still focused. Package kills:", sum("am_kill" in line for line in own),
          "activity finishes:", sum("wm_finish_activity" in line for line in own))


def start(first_install=False):
    adb("shell", "input", "keyevent", "KEYCODE_WAKEUP")
    adb("shell", "wm", "dismiss-keyguard")
    for attempt in range(4):
        # On a verified unused profile only, replace a stale launcher task
        # after two failed foreground attempts. Never reset application data.
        retry_flags = ["-f", "0x10008000"] if first_install and attempt >= 2 else []
        result = adb("shell", "am", "start", "-W", *retry_flags, "-a", "android.intent.action.MAIN",
                     "-c", "android.intent.category.LAUNCHER", "-n", PACKAGE + "/.MainActivity")
        if "Error:" in result or "Status: timeout" in result:
            raise RuntimeError("Activity did not start")
        # A launcher may return after the first frame during a cold emulator boot.
        # Only retry a confirmed launcher. Never dismiss a dialog or retry a crash.
        time.sleep(2 + attempt)
        for poll in range(5):
            focus = [line for line in adb("shell", "dumpsys", "window").splitlines()
                     if "mCurrentFocus" in line]
            if PACKAGE in adb("shell", "logcat", "-d", "-b", "crash"):
                raise RuntimeError("Application crash at launch")
            reject_dialog(focus, "during startup")
            if any(PACKAGE in line for line in focus):
                return
            if any("launcher" in line.lower() for line in focus):
                if first_install and poll<4:
                    time.sleep(1)
                    continue
                break
            if any("null" not in line for line in focus):
                raise RuntimeError("System dialog or unexpected window during startup")
            time.sleep(1)
        else:
            raise RuntimeError("No focused application window")
        if first_install:
            check_launch_events()
        if attempt < 3:
            if first_install and attempt == 1:
                # The pre-upgrade APK has never displayed its setup screen. Restart
                # only this disposable task, without resetting any stored data.
                print("Fresh emulator kept the launcher in front. Restarting the baseline task.")
                adb("shell", "am", "force-stop", PACKAGE)
                adb("shell", "input", "keyevent", "KEYCODE_WAKEUP")
                adb("shell", "wm", "dismiss-keyguard")
            else:
                print("System launcher retained focus. Bringing the same task to the front.")
            time.sleep(2 * (attempt + 1))
    raise RuntimeError("Launcher retained focus after four starts")


def reveal(label):
    """Use a real finger gesture within the currently visible scroll viewport."""
    for attempt in range(10):
        nodes = screen()
        panels = [list(map(int, re.findall(r"-?\d+", n["bounds"]))) for n in nodes
                  if n.get("scrollable") == "true"]
        if not panels:
            match = next((n for n in nodes if n["text"] == label), None)
            if match:
                return match, attempt
            time.sleep(.5)
            continue
        x, y, right, bottom = max(panels, key=lambda a: (a[2]-a[0])*(a[3]-a[1]))
        match = next((n for n in nodes if n["text"] == label), None)
        if match:
            a, b, c, d = map(int, re.findall(r"-?\d+", match["bounds"]))
            if c > a and d > b and y <= b < d <= bottom-8:
                return match, attempt
        center = str((x+right)//2)
        height = bottom-y
        adb("shell", "input", "swipe", center, str(y+height*7//10),
            center, str(y+height*4//10), "650")
        time.sleep(.45)
    raise RuntimeError("Scrolling did not expose " + label)


def report_gesture():
    tap(text("Настройки"))
    text("Склад")
    tap(reveal("Отчёты")[0])
    tap(text("Раздел · Бизнес"))
    tap(text("Деньги"))
    text("Раздел · Деньги")
    # A runner can save the expense on 31 December and reopen it on 1 January.
    # Include both dates, then check the movement itself as well as the balance.
    tap(reveal("Период")[0])
    tap(text("Последние 7 дней"))
    text("Период")
    closing = "На конец · 9874,50 RUB"
    tap(reveal(closing)[0])
    text("Расшифровка · 9874,50 ₽")
    text("Порядок · Как в отчёте")
    tap(find("report timing", lambda n: n["text"] == "Время отклика" and n.get("enabled") == "true"))
    text("Замеры отчётов")
    for label in ("Открытие отчётов", "Переход к расшифровке"):
        find("measured report action", lambda n: re.fullmatch(
            re.escape(label) + r" · (?:менее 1|[0-9]+) мс", n.get("text", "")))
    tap(text("Назад"))
    text("Расшифровка · 9874,50 ₽")
    print("PASS API 34: report opening and detail frame timings, back to the same balance")
    tap(text("Назад"))
    text(closing)
    print("PASS API 34: cash balance including opening amount and separate expense")
    label = "Движения · Карта · -125,50 ₽"
    movement, count = reveal(label)
    tap(movement)
    text("Расшифровка · -125,50 ₽")
    tap(text("Назад"))
    text(label)
    adb("shell", "input", "keyevent", "BACK")
    text("9874,50 ₽")
    print("PASS API 34: cash report, drill-down, restored position, journal balance, scroll steps", count)
    print("PASS API 34: seven-day preset includes test expense and closing balance")


def large_text():
    if os.getenv("RUNNER_ENVIRONMENT") != "github-hosted":
        raise RuntimeError("Only a disposable hosted emulator can change its font scale")
    old = adb("shell", "settings", "get", "system", "font_scale")
    adb("shell", "am", "force-stop", PACKAGE)
    try:
        adb("shell", "settings", "put", "system", "font_scale", "1.5")
        time.sleep(1)
        if float(adb("shell", "settings", "get", "system", "font_scale")) != 1.5:
            raise RuntimeError("Text scale did not change")
        start()
        credentials(False)
        text("10000,00 ₽")
        for label in ("Расход", "Доход", "Обмен"):
            text(label)
        tap(text("Настройки"))
        text("Склад")
        item, steps = reveal("Отчёты")
        tap(item)
        tap(text("Раздел · Бизнес"))
        tap(text("Деньги"))
        text("Раздел · Деньги")
        _, scrolls = reveal("Всего 10000,00 RUB")
        _, more = reveal("Всего 0,00 USD")
        if steps+scrolls+more < 1:
            raise RuntimeError("No gesture was exercised")
        print("PASS API 34: font scale 1.5, PIN, journal shortcuts, report totals after scrolling")
    finally:
        adb("shell", "am", "force-stop", PACKAGE)
        if old in ("", "null"):
            adb("shell", "settings", "delete", "system", "font_scale")
        else:
            adb("shell", "settings", "put", "system", "font_scale", old)


def compact_journal():
    """Enter an operation on a narrow release device using taps and the system IME."""
    if (os.getenv("RUNNER_ENVIRONMENT") != "github-hosted" or not os.getenv("FINSTOCK_RELEASE_TEST")
            or adb("shell", "getprop", "ro.kernel.qemu") != "1"
            or adb("shell", "getprop", "ro.build.version.sdk") != "34"):
        raise RuntimeError("Compact test requires the disposable release emulator")
    size = adb("shell", "wm", "size")
    if "Override" in size:
        raise RuntimeError("Unexpected existing size override")
    density = int(re.findall(r"density:\s*(\d+)", adb("shell", "wm", "density"))[-1])
    override = f"{2*density}x{4*density}"
    ime = adb("shell", "settings", "get", "secure", "show_ime_with_hard_keyboard")
    scale = adb("shell", "settings", "get", "system", "font_scale")
    adb("shell", "am", "force-stop", PACKAGE)
    try:
        adb("shell", "wm", "size", override)
        adb("shell", "settings", "put", "system", "font_scale", "1.5")
        time.sleep(2)
        if ("Override size: " + override not in adb("shell", "wm", "size")
                or float(adb("shell", "settings", "get", "system", "font_scale")) != 1.5):
            raise RuntimeError("Compact display configuration did not take effect")
        adb("shell", "settings", "put", "secure", "show_ime_with_hard_keyboard", "1")
        start()
        credentials(False)
        text("10000,00 ₽")
        tap(reveal("Расход")[0])
        fill(0, "123.45")
        if "mInputShown=true" not in adb("shell", "dumpsys", "input_method"):
            raise RuntimeError("Keyboard missing on amount entry")
        hide_keyboard()
        fill(1, "Compact")
        hide_keyboard()
        tap(reveal("Сохранить")[0])
        text("9876,55 ₽")
        _, steps = reveal("Отменить")
        amount, more = reveal("-123,45 ₽")
        tap(amount)
        text("История операции")
        tap(text("К журналу"))
        text("-123,45 ₽")
        text("Compact")
        print("PASS API 34: release 320x640 dp, font 1.5, IME expense 123.45, balance 9876.55, history and back, swipes", steps+more)
    finally:
        adb("shell", "am", "force-stop", PACKAGE)
        adb("shell", "wm", "size", "reset")
        if ime in ("", "null"):
            adb("shell", "settings", "delete", "secure", "show_ime_with_hard_keyboard")
        else:
            adb("shell", "settings", "put", "secure", "show_ime_with_hard_keyboard", ime)
        if scale in ("", "null"):
            adb("shell", "settings", "delete", "system", "font_scale")
        else:
            adb("shell", "settings", "put", "system", "font_scale", scale)


def main():
    if (os.getenv("GITHUB_ACTIONS") != "true" or adb("shell", "getprop", "ro.kernel.qemu") != "1"
            or adb("shell", "getprop", "ro.build.version.sdk") != "34"):
        raise RuntimeError("Requires a disposable API 34 CI emulator")
    if PACKAGE in adb("shell", "pm", "list", "packages", PACKAGE):
        raise RuntimeError("Refusing to use a pre-existing profile")
    trial = os.getenv("FINSTOCK_RELEASE_TEST")
    latest = os.path.join(trial, "candidate.apk") if trial else "app/build/outputs/apk/debug/app-debug.apk"
    upgrade = os.getenv("FINSTOCK_UPGRADE") == "1"
    if upgrade and os.getenv("RUNNER_ENVIRONMENT") != "github-hosted":
        raise RuntimeError("Only a disposable hosted runner can exercise package replacement")
    apk = os.path.join(trial or os.environ["RUNNER_TEMP"], "finstock-room12.apk") if upgrade else latest
    flags = [] if trial else ["-t"]
    check_empty_launcher()
    adb("install", "--no-streaming", *flags, apk, timeout=90)
    try:
        if os.getenv("RUNNER_ENVIRONMENT") == "github-hosted":
            wait_for_home()
        start(first_install=True)
        credentials(True)
        tap(reveal("Пример M00")[0])
        text("10000,00 ₽")
        tap(text("Расход"))
        fill(0, "125.50")
        fill(1, "Test")
        hide_keyboard()
        tap(text("Сохранить"))
        text("9874,50 ₽")
        text("-125,50 ₽")
        text("Test")
        adb("shell", "am", "force-stop", PACKAGE)
        if upgrade:
            if "versionCode=18 " not in adb("shell", "dumpsys", "package", PACKAGE):
                raise RuntimeError("Missing version 18 before replacement")
            status = adb("install", "-r", *flags, latest, timeout=90)
            if "Success" not in status or "versionCode=18 " in adb("shell", "dumpsys", "package", PACKAGE):
                raise RuntimeError("Expected an upgrade without resetting application storage")
        start()
        text("Введите PIN")
        if any("9874" in item["text"] or item["text"] == "Test" for item in screen()):
            raise RuntimeError("Locked profile leaked its journal")
        credentials(False)
        text("9874,50 ₽")
        text("Test")
        text("-125,50 ₽")
        report_gesture()
        tap(text("Отменить"))
        tap(text("Удалить"))
        text("10000,00 ₽")
        text("Пока записей нет.")
        large_text()
        if trial:
            compact_journal()
        if upgrade:
            print("PASS API 34: update from 0.13.1 (Room 12), same PIN, expense, balance, reversal")
        else:
            print("PASS API 34: expense -> force-stop -> re-open -> remove")
    except Exception:
        print("UI test failed. Screen details withheld.")
        raise


if __name__ == "__main__":
    main()
