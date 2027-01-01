"""Hand off only a synthetic journal between two clean, ephemeral CI emulators."""
import base64
import hashlib
import json
from email import policy
from email.parser import BytesParser
import os
import re
from datetime import date
from mail_probe import Outbox, receive
import subprocess
import time
import uuid
from pathlib import Path
from importlib.util import module_from_spec, spec_from_file_location

spec = spec_from_file_location("device_ui", Path(__file__).with_name("device-ui.py"))
ui = module_from_spec(spec)
spec.loader.exec_module(ui)
adb, package = ui.adb, ui.PACKAGE


def full_attachment(envelope, expected, digest):
    """Independently parse the actual Android sender's Gmail body. No network or API tokens."""
    request = json.loads(envelope)
    if set(request) != {"raw"}:
        raise RuntimeError("Unexpected message fields")
    raw = request["raw"].encode("ascii")
    wire = base64.b64decode(raw + b"=" * (-len(raw) % 4), altchars=b"-_", validate=True)
    msg = BytesParser(policy=policy.default).parsebytes(wire)
    received = msg.get_payload(decode=True)
    if (msg.defects or msg.is_multipart() or msg["To"] != "qa@example.invalid"
            or msg["Subject"] != "FinStock 2026-03-02"
            or msg.get_content_disposition() != "attachment"
            or msg.get_content_type() != "application/octet-stream"
            or msg.get_filename() != "FinStock-2026-03-02.fsb"
            or msg["Content-Transfer-Encoding"] != "base64"
            or received != expected or hashlib.sha256(received).hexdigest().encode("ascii") != digest):
        raise RuntimeError("Unexpected full backup attachment")
    return received


def document_nodes():
    import xml.etree.ElementTree as ET
    raw = adb("exec-out", "uiautomator", "dump", "/dev/tty")
    if "<hierarchy" not in raw or "</hierarchy>" not in raw:
        return []
    try:
        root = ET.fromstring(raw[raw.index("<hierarchy"):raw.index("</hierarchy>")+12])
    except ET.ParseError:
        return []
    result = []

    def collect(node):
        # Text can still be enabled inside a disabled or hidden document row.
        if node.get("enabled") == "false" or node.get("visible-to-user") == "false":
            return
        if node.get("package") in ("com.android.documentsui", "com.google.android.documentsui"):
            result.append(node.attrib)
        for child in node:
            collect(child)

    collect(root)
    return result


def picker_focus():
    focus = [line for line in adb("shell", "dumpsys", "window").splitlines()
             if "mCurrentFocus" in line]
    ui.reject_dialog(focus, "during synthetic file selection")
    if len(focus) == 1:
        owners = re.findall(r"(?:^|[\s{])([\w.]+)/", focus[0])
        if owners == [package]:
            return "app"
        if owners in (["com.android.documentsui"], ["com.google.android.documentsui"]):
            return "picker"
    return "transition"


def pick_example(name):
    # Only interact with the system file picker. No coordinates or raw UI dumps.
    opened = False
    entered = False
    stable = None
    selected = False
    observations = []
    for _ in range(20):
        time.sleep(1)
        nodes = document_nodes()
        focus = picker_focus()
        if selected and focus == "app":
            # The caller still verifies the PIN prompt before entering anything.
            return
        if focus != "picker":
            if selected:
                observations.append("transition")
            stable = None
            continue
        matches = [n for n in nodes if n.get("text") in (name, Path(name).stem)]
        if selected:
            # Record only fixed state labels, never names, coordinates, paths or UI dumps.
            # A slow window transition must not result in a second input.
            if not nodes:
                observations.append("empty")
            elif not matches:
                observations.append("absent")
            elif len(matches) != 1:
                observations.append("ambiguous")
            elif any(matches[0].get(attr) == "true" for attr in ("selected", "checked")):
                observations.append("marked")
            elif stable != matches[0].get("bounds"):
                observations.append("moved")
            else:
                observations.append("stationary")
            continue
        if matches:
            match = matches[0]
            bounds = match.get("bounds")
            if len(matches) != 1 or match.get("enabled") != "true" or not bounds:
                stable = None
                continue
            # The initial Recents listing can be re-sorted as indexing finishes.
            # A single dump is not proof that a tap still targets the fixture.
            if stable == bounds:
                ui.tap(match)
                selected = True
            stable = bounds
            continue
        stable = None
        if not opened:
            drawer = next((n for n in nodes if n.get("content-desc") in
                           ("Show roots", "Show navigation drawer", "Open navigation drawer",
                            "Показать корневые папки", "Открыть панель навигации")), None)
            if drawer:
                ui.tap(drawer)
                opened = True
                continue
        if not entered:
            folder = next((n for n in nodes if n.get("text") in ("Downloads", "Загрузки")
                           and (opened or n.get("resource-id") == "android:id/title")), None)
            if folder:
                ui.tap(folder)
                entered = True
    if selected:
        trail = ",".join(observations) or "no-followup"
        raise RuntimeError(f"Synthetic picker did not return to the application (focus={focus}, after={trail})")
    raise RuntimeError(f"Example unavailable in DocumentsUI (drawer={opened}, downloads={entered})")


def fresh_finance_check():
    if os.getenv("GITHUB_ACTIONS") != "true" or os.getenv("RUNNER_ENVIRONMENT") != "github-hosted":
        raise RuntimeError("Synthetic profiles require hosted CI")
    root = Path(__file__).resolve().parents[1] / "docs/M14/fixtures"
    examples = [("paired", 2, 0), ("unlinked", 1, 2)]
    paths = []
    try:
        for source, _, _ in examples:
            filename = "qa" + uuid.uuid4().hex[:8] + ".json"
            path = "/sdcard/Download/" + filename
            adb("push", str(root / (source + ".json")), path)
            paths.append(path)
            adb("shell", "am", "broadcast", "-a", "android.intent.action.MEDIA_SCANNER_SCAN_FILE",
                "-d", "file://" + path)
        ui.wait_for_home()
        ui.start(first_install=True)
        ui.credentials(True)
        ui.text("Начать учёт")
        ui.tap(ui.text("Загрузить полную копию или Excel"))
        for (_, count, issues), path in zip(examples, paths):
            ui.text("Обмен файлами")
            ui.tap(ui.reveal("Проверить переводы в файле FinancePM")[0])
            pick_example(path.split("/")[-1])
            ui.text("Введите PIN")
            if any("Активных пар" in n.get("text", "") for n in ui.screen()):
                raise RuntimeError("Transfer review visible while locked")
            ui.credentials(False)
            ui.text("Переводы в файле FinancePM")
            ui.text(f"Активных пар {count} · неактивных 0 · замечаний {issues}")
            ui.tap(ui.text("К обмену файлами"))
            print("PASS API 36: FinancePM DocumentsUI, PIN, pairs", count, "issues", issues)
        ui.text("Обмен файлами")
        ui.tap(ui.text("Назад"))
        ui.text("Начать учёт")
        print("PASS API 36: no profile created during transfer checks")
    finally:
        adb("shell", "am", "force-stop", package)
        for path in paths:
            adb("shell", "rm", "-f", path)


def notice_test():
    # The caller has verified the clean hosted API 36 emulator and restored the
    # synthetic journal. No screen tree, customer detail or PIN is persisted.
    import xml.etree.ElementTree as ET
    adb("shell", "pm", "grant", package, "android.permission.POST_NOTIFICATIONS")
    runner = package + ".test/" + package + ".TransferInstrumentation"
    result = adb("shell", "am", "instrument", "-w", "-e", "mode", "notice", runner, timeout=70)
    if "result=PASS-TRANSFER" not in result:
        print(adb("shell", "logcat", "-d", "-s", "FinStockTest:E")[-1100:])
        raise RuntimeError("Scheduled reminder did not arrive")
    adb("shell", "cmd", "statusbar", "expand-notifications")
    prompt = "Откройте приложение, чтобы проверить напоминание"
    for _ in range(6):
        time.sleep(1)
        raw = adb("exec-out", "uiautomator", "dump", "/dev/tty")
        if "<hierarchy" not in raw or "</hierarchy>" not in raw:
            continue
        tree = ET.fromstring(raw[raw.index("<hierarchy"):raw.index("</hierarchy>")+12])
        matches = [n.attrib for n in tree.iter("node") if n.get("package") == "com.android.systemui"
                   and n.get("text", "").startswith(prompt[:25])]
        if matches:
            ui.tap(matches[0])
            break
    else:
        raise RuntimeError("Could not locate notification in the shade")
    ui.text("Введите PIN")
    if any("Проверка уведомления" in n.get("text", "") for n in ui.screen()):
        raise RuntimeError("Deal was visible before authentication")
    ui.credentials(False)
    ui.text("Проверка уведомления")
    print("PASS API 36: scheduled private notification, PIN and destination deal")


def verify_denied(stage, stable_seconds, *, clock=time.monotonic, pause=time.sleep, shell=adb):
    """Observe a continuous interval, never change permission in this check."""
    marker = "android.permission.POST_NOTIFICATIONS: granted=false"
    start = clock()
    since = None
    while clock() - start < stable_seconds + 15:
        state = shell("shell", "dumpsys", "package", package)
        now = clock()
        if marker in state:
            if since is None:
                since = now
            elif now - since >= stable_seconds:
                print(f"PASS API 36: notification permission denied {stage} for {stable_seconds}s")
                return
        elif since is not None:
            raise RuntimeError(f"Notification permission denial not stable {stage}")
        pause(1)
    raise RuntimeError(f"Notification permission denial not confirmed {stage}")


def reboot_test():
    # Run only on the already validated, ephemeral, offline API 36 runner.
    if (os.getenv("RUNNER_ENVIRONMENT") != "github-hosted" or os.getenv("GITHUB_ACTIONS") != "true"
            or adb("shell", "getprop", "ro.kernel.qemu") != "1"
            or adb("shell", "getprop", "ro.build.version.sdk") != "36"):
        raise RuntimeError("Requires hosted API 36 emulator")
    action = "io.finstock.pilot.DUE"
    if action not in adb("shell", "dumpsys", "alarm"):
        raise RuntimeError("Future reminder not registered before reboot")
    adb("shell", "pm", "revoke", package, "android.permission.POST_NOTIFICATIONS")
    # The first in-memory observation alone did not survive every reboot.
    # Allow time for persistence, then independently verify the new boot.
    verify_denied("before reboot", 10)
    adb("shell", "sync")
    boot_id = adb("shell", "cat", "/proc/sys/kernel/random/boot_id")
    adb("reboot")
    time.sleep(5)
    limit = time.monotonic() + 180
    while time.monotonic() < limit:
        try:
            adb("wait-for-device", timeout=12)
            if (adb("shell", "getprop", "sys.boot_completed") == "1"
                    and adb("shell", "cat", "/proc/sys/kernel/random/boot_id") != boot_id):
                adb("shell", "input", "keyevent", "82")
                if action in adb("shell", "dumpsys", "alarm"):
                    break
        except (subprocess.CalledProcessError, subprocess.TimeoutExpired):
            pass
        time.sleep(3)
    else:
        raise RuntimeError("Reminder was not registered after a new boot")
    if adb("shell", "settings", "get", "global", "airplane_mode_on") != "1":
        raise RuntimeError("Offline state changed on reboot")
    verify_denied("after reboot", 3)
    runner = package + ".test/" + package + ".TransferInstrumentation"
    result = adb("shell", "am", "instrument", "-w", "-e", "mode", "denied", runner, timeout=70)
    if "result=PASS-TRANSFER" not in result:
        phases = ("journal", "permission", "future", "past", "tray", "deals")
        phase = next((name for name in phases if "phase=" + name in result), "instrumentation")
        denied = "android.permission.POST_NOTIFICATIONS: granted=false" in adb("shell", "dumpsys", "package", package)
        raise RuntimeError(f"Post-boot check failed at {phase}, notification permission denied={denied}")
    print("PASS API 36: new boot, rescheduled alarm and in-app reminders with notifications disabled")


def order_path():
    # The transfer files have already been collected. Populate only the
    # disposable emulator's synthetic journal, then verify using a new process.
    def run(mode):
        result = adb("shell", "am", "instrument", "-w", "-e", "mode", mode,
                     package + ".test/" + package + ".TransferInstrumentation", timeout=80)
        if "result=PASS-TRANSFER" not in result:
            raise RuntimeError("Order fixture failed at " + mode)
        return result

    day = re.search(r"routeDay=(\d{2}\.\d{2}\.\d{4})", run("prepareOrder"))
    if not day:
        raise RuntimeError("Missing date for test order")
    adb("shell", "am", "force-stop", package)
    ui.start()
    ui.credentials(False)
    ui.tap(ui.text("Настройки"))
    ui.text("Склад")
    ui.tap(ui.reveal("Продажи и услуги")[0])
    ui.tap(ui.text("Покупатель · Город"))
    ui.text("Новый заказ")
    ui.tap(ui.reveal("Заказ ORD001 · " + day.group(1) + " · Комплекты")[0])
    ui.tap(ui.text("Запланировать 16 шт"))
    ui.text("Подобран процесс по позиции заказа")
    ui.tap(ui.reveal("Создать копию")[0])
    ui.text("Шаблон")
    ui.tap(ui.reveal("Сохранить черновик")[0])
    ui.text("Выпускают позицию заказа")
    ui.tap(ui.text("Сборка набора · версия 1"))
    ui.text("Версия 1")
    ui.tap(ui.reveal("Проверить потребность")[0])
    ui.text("План без списания со склада")
    ui.text("32 шт")
    ui.tap(ui.text("Запустить производство"))
    ui.tap(ui.text("Пауза"))
    ui.text("Продолжить")
    adb("shell", "am", "force-stop", package)
    run("verifyOrder")
    print("PASS API 34: order 20, need 16, copy as draft, plan 32, start, pause, reopen, no stock issue before completion")
    print("PASS API 34: two-line order, resume production, two sales, split receipts, XLSX round trip")
    adb("shell", "am", "force-stop", package)
    ui.start()
    ui.credentials(False)
    ui.tap(ui.text("Настройки"))
    ui.text("Склад")
    ui.tap(ui.reveal("Отчёты")[0])
    ui.text("Раздел · Бизнес")
    month = day.group(1)[6:] + "-" + day.group(1)[3:5]
    ui.reveal(month + " · 1948,00 ₽")
    # Bars exposes the selected metric and year to accessibility services.
    # Match this month's series, not the adjacent totals or another metric.
    description = f"Результат сделок за {month[:4]}. Суммы по месяцам ниже."
    chart = ui.find("Monthly deal result chart", lambda n: n.get("content-desc") == description)
    ui.tap(chart)
    ui.text("Расшифровка · 1948,00 ₽")
    ui.text(day.group(1) + " · Покупатель · Продажа · one · 396,00 ₽")
    ui.text(day.group(1) + " · Покупатель · Продажа · two · 1552,00 ₽")
    ui.tap(ui.text("Назад"))
    ui.reveal(month + " · 1948,00 ₽")
    print("PASS API 34: tap chart, two sales recognized, 1948 RUB and return to same month")
    adb("shell", "am", "force-stop", package)
    run("prepareWorkshop")
    workshop_path()
    adb("shell", "am", "force-stop", package)
    run("verifyWorkshop")
    print("PASS API 34: workshop input, loss toggle, back, preview twice, restart, one output worth 17.50")
    if "inventory=beforeNotebook" not in run("beforeNotebook"):
        raise RuntimeError("Missing pre-import snapshot")
    notebook_path()
    if "inventory=afterNotebook" not in run("afterNotebook"):
        raise RuntimeError("Missing post-cancellation snapshot")
    print("PASS API 34: TXT via DocumentsUI, PIN, stock mismatch and match, resume, cancel, all sheets unchanged on reopen")


def notebook_path():
    if (os.getenv("GITHUB_ACTIONS") != "true" or os.getenv("RUNNER_ENVIRONMENT") != "github-hosted"
            or adb("shell", "getprop", "ro.kernel.qemu") != "1"
            or adb("shell", "getprop", "ro.build.version.sdk") != "34"):
        raise RuntimeError("Only disposable hosted API 34")
    source = Path(__file__).resolve().parents[1] / "docs/M14/fixtures/notebook.txt"
    name = "qa" + uuid.uuid4().hex[:8] + ".txt"
    path = "/sdcard/Download/" + name
    adb("push", str(source), path)
    try:
        adb("shell", "am", "broadcast", "-a", "android.intent.action.MEDIA_SCANNER_SCAN_FILE",
            "-d", "file://" + path)
        adb("shell", "am", "force-stop", package)
        ui.start()
        ui.credentials(False)
        ui.tap(ui.text("Настройки"))
        ui.text("Склад")
        ui.tap(ui.reveal("Excel, PDF и полная копия")[0])
        ui.text("Обмен файлами")
        ui.tap(ui.reveal("Проверить блокнот TXT (UTF-8)")[0])
        pick_example(name)
        ui.credentials(False)
        ui.tap(ui.text("Проверить повтор и возврат"))
        ui.find("rehearsal result", lambda n: n.get("text", "").startswith("Повтор и возврат проверены"))
        print("PASS API 34: staged TXT replay without duplicates and encrypted rollback before manual count")
        ui.tap(ui.reveal("Сверить наличие по строкам")[0])
        ui.text("Строка № 2 · 1 из 3")
        ui.text("Цена продажи · 280,00 ₽/кг")
        ui.fill(0, "5")
        ui.hide_keyboard()
        ui.text("Без проверки · 2 · расхождений · 1")
        ui.tap(ui.reveal("Следующая позиция")[0])
        ui.text("Строка № 3 · 2 из 3")
        ui.fill(0, "6")
        ui.hide_keyboard()
        ui.text("Совпало")
        ui.tap(ui.reveal("К непроверенной позиции")[0])
        ui.text("Строка № 5 · 3 из 3")
        ui.text("Цена продажи · 3,74 ₽/шт")
        ui.fill(0, "145")
        ui.hide_keyboard()
        ui.text("Совпало")
        ui.tap(ui.reveal("К расхождению")[0])
        ui.text("Строка № 2 · 1 из 3")
        ui.text("Без проверки · 0 · расхождений · 1")
        ui.text("5")
        adb("shell", "input", "keyevent", "BACK")
        ui.tap(ui.text("Отменить загрузку"))
        ui.tap(ui.text("Продолжить сверку"))
        ui.text("Отменить загрузку")
        ui.tap(ui.reveal("Сверить наличие по строкам")[0])
        ui.text("Без проверки · 0 · расхождений · 1")
        ui.tap(ui.text("К ведомости"))
        print("PASS API 34: notebook prices per kg and piece, same discrepancies after reopening")
        adb("shell", "input", "keyevent", "BACK")
        ui.tap(ui.text("Закрыть без загрузки"))
        ui.text("Сверка отменена. Журнал не изменён.")
    finally:
        adb("shell", "am", "force-stop", package)
        adb("shell", "rm", "-f", path)


def workshop_path():
    # Use a synthetic batch on a separate site. Keep all screen trees in memory.
    def bounds(node):
        return tuple(map(int, re.findall(r"-?\d+", node["bounds"])))

    def reveal(label, up=False):
        for _ in range(12):
            nodes = ui.screen()
            panels = [bounds(n) for n in nodes if n.get("scrollable") == "true"]
            match = next((n for n in nodes if label in (n.get("text"), n.get("hint"),
                                                         n.get("content-desc"))), None)
            # Android versions expose an empty text field's label as text,
            # hint, or a child. Use the known quantity and field order when
            # the label isn't present in this synthetic one-output form.
            if not match and label == "Прямые затраты выхода, ₽":
                fields = [n for n in nodes if n.get("class") == "android.widget.EditText"]
                for i, n in enumerate(fields):
                    if n.get("text") == "1" and i + 2 < len(fields):
                        match = fields[i + 2]
                        break
            if not panels:
                if match:
                    return match
                time.sleep(.35)
                continue
            x, top, end, bottom = max(panels, key=lambda a: (a[2]-a[0])*(a[3]-a[1]))
            if match:
                left, y, right, lower = bounds(match)
                if right > left and top <= y < lower <= bottom-5:
                    return match
            center = str((x+end)//2)
            height = bottom-top
            start, finish = (35, 68) if up else (68, 35)
            adb("shell", "input", "swipe", center, str(top+height*start//100),
                center, str(top+height*finish//100), "520")
            time.sleep(.45)
        raise RuntimeError("Workshop scroll did not expose " + label)

    def toggle(label, up=False):
        row = reveal(label, up)
        _, top, _, bottom = bounds(row)
        near = [n for n in ui.screen() if n.get("checkable") == "true"
                and bounds(n)[1] <= (top+bottom)//2 <= bounds(n)[3]]
        ui.tap(near[0] if len(near) == 1 else row)
        time.sleep(.45)

    ui.start()
    ui.credentials(False)
    ui.tap(ui.text("Настройки"))
    ui.text("Склад")
    ui.tap(reveal("Производство"))
    ui.tap(reveal("Работы и выпуск"))
    ui.tap(reveal("Проверка доплаты · 1 · extra1 · В работе"))
    ui.tap(reveal("Завершить этап"))
    ui.text("Фактический расход")
    toggle("Использовать")
    reveal("Расход 2 · остаток 0 шт")
    ui.tap(reveal("Прямые затраты выхода, ₽"))
    time.sleep(.5)
    adb("shell", "input", "text", "7.50")
    ui.text("7.50")
    ui.hide_keyboard()
    loss = "Списать всё в потери без выпуска"
    toggle(loss, up=True)
    ui.find("supplement warning", lambda n: "Доплаты за отдельные изделия" in n["text"])
    toggle(loss)
    reveal("7.50")
    adb("shell", "input", "keyevent", "BACK")
    ui.tap(ui.text("Продолжить ввод"))
    for button in ("Вернуться", "Провести"):
        ui.tap(reveal("Проверить и провести"))
        reveal("Себестоимость выпуска · 17,50 ₽")
        ui.tap(ui.text(button))
    reveal("Исправить последний проведённый этап")


def resume_on_network(runner):
    """Allow only the clean API 36 emulator to regain connectivity.
    The instrumentation process installs its in-memory Gmail replacement
    before signalling readiness. Do not force a job or send any email.
    """
    if (os.getenv("RUNNER_ENVIRONMENT") != "github-hosted"
            or adb("shell", "getprop", "ro.kernel.qemu") != "1"
            or adb("shell", "getprop", "ro.build.version.sdk") != "36"
            or adb("shell", "settings", "get", "global", "airplane_mode_on") != "1"):
        raise RuntimeError("Requires the clean offline API 36 CI emulator")
    proc = subprocess.Popen(["adb", "shell", "am", "instrument", "-w", runner],
                            stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    try:
        until = time.monotonic() + 100
        while proc.poll() is None and time.monotonic() < until:
            ready = subprocess.run(["adb", "shell", "run-as", package, "cat",
                                    "cache/waiting-for-network"], timeout=8,
                                   stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)
            if ready.returncode == 0 and ready.stdout.strip() == b"network-ready":
                print("Queue ready with fake mail transport. Restoring emulator connectivity.", flush=True)
                adb("shell", "cmd", "connectivity", "airplane-mode", "disable")
                adb("shell", "svc", "wifi", "enable")
                adb("shell", "svc", "data", "enable")
                break
            time.sleep(.6)
        result = proc.communicate(timeout=110)[0]
        if "result=PASS-TRANSFER" in result and "dispatch=network-restored" not in result:
            raise RuntimeError("Missing scheduler confirmation")
        return result
    finally:
        if proc.poll() is None:
            proc.terminate()
            proc.wait(timeout=10)
        adb("shell", "cmd", "connectivity", "airplane-mode", "enable")
        adb("shell", "svc", "wifi", "disable")
        adb("shell", "svc", "data", "disable")
        time.sleep(2)


def main():
    if os.getenv("RUNNER_ENVIRONMENT") != "github-hosted" or adb("shell", "getprop", "ro.kernel.qemu") != "1":
        raise RuntimeError("Only disposable CI emulators")
    sdk = int(adb("shell", "getprop", "ro.build.version.sdk"))
    if sdk not in (34, 36):
        raise RuntimeError("Unexpected device")
    area = Path(os.environ["RUNNER_TEMP"]) / "synthetic-handoff"
    files = ("transfer.fsb", "test-recovery.txt", "control.sha256", "control.fsb", "qa-recovery.txt", "control.xlsx")
    adb("shell", "cmd", "connectivity", "airplane-mode", "enable")
    adb("shell", "svc", "wifi", "disable")
    adb("shell", "svc", "data", "disable")
    time.sleep(2)
    routes = adb("shell", "ip", "route").splitlines() + adb("shell", "ip", "-6", "route").splitlines()
    if adb("shell", "settings", "get", "global", "airplane_mode_on").strip() != "1" or any(
        route.startswith("default") for route in routes
    ):
        raise RuntimeError("Emulator is still online")
    if sdk == 36:
        if package in adb("shell", "pm", "list", "packages", package):
            raise RuntimeError("Not a clean target")
        # Neither the APK nor any handoff file has reached this AVD yet.
        ui.check_empty_launcher()
        adb("install", "-t", "app/build/outputs/apk/debug/app-debug.apk")
        fresh_finance_check()
        adb("shell", "run-as", package, "mkdir", "-p", "files")
        for name in files:
            path = area / name
            subprocess.run(["adb", "shell", "-T", f"run-as {package} sh -c 'cat > files/{name}'"],
                           input=path.read_bytes(), check=True, timeout=30)
            path.unlink()
    adb("install", "-t", "app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk")
    day_token = uuid.uuid4().hex
    for step in ("dayStart", "dayClose", "dayCorrect", "dayCheck"):
        trial = adb("shell", "am", "instrument", "-w", "-e", "mode", step,
                    "-e", "dayToken", day_token, package + ".test/" + package + ".TransferInstrumentation",
                    timeout=65)
        if "result=PASS-TRANSFER" not in trial or "offline=" + step not in trial:
            print(adb("shell", "logcat", "-d", "-s", "FinStockTest:E")[-1400:])
            raise RuntimeError("Offline accounting failed at " + step)
        adb("shell", "am", "force-stop", package)
    print("PASS API", sdk, "offline accounting, four processes, month boundary, correction, draft and Excel")
    timing = adb("shell", "am", "instrument", "-w", "-e", "mode", "volume",
                 package + ".test/" + package + ".TransferInstrumentation", timeout=250)
    series = re.search(r"volume=([0-9]+(?:,[0-9]+){4})", timing)
    extended = re.search(r"extended=([0-9]+(?:,[0-9]+){4})", timing)
    if not series or not extended or "result=PASS-TRANSFER" not in timing:
        print(adb("shell", "logcat", "-d", "-s", "FinStockTest:E")[-1400:])
        raise RuntimeError("Synthetic volume check failed")
    matches = re.search(r"dealWindows=([0-9]+(?:,[0-9]+){11})", timing)
    if not matches:
        raise RuntimeError("Missing deal selector comparison")
    print("PASS API", sdk, "12600 deals medians us (scan,tree,compact x build,first,queries,total)", matches.group(1))
    for rows, key in ((4200, "shortWindows"), (12600, "longWindows")):
        bounds = re.search(key + r"=([0-9]+,[0-9]+)", timing)
        if not bounds:
            raise RuntimeError("Missing repeated period balance timings")
        print("PASS API", sdk, rows, "movements 12 weekly windows us (full,indexed)", bounds.group(1))
    print("PASS API", sdk, "4200 movements ms (open, full, period, drill, XLSX)", series.group(1))
    print("PASS API", sdk, "12600 movements ms (open, full, period, drill, XLSX)", extended.group(1))
    if sdk == 34:
        runner = package + ".test/" + package + ".TransferInstrumentation"
        proc = subprocess.Popen(["adb", "shell", "am", "instrument", "-w", "-e", "mode", "interrupt", runner],
                                stdout=subprocess.DEVNULL)
        try:
            for _ in range(75):
                if proc.poll() is not None:
                    raise RuntimeError("Instrumentation exited before the uncommitted checkpoint")
                marker = subprocess.run(["adb", "shell", "run-as", package, "cat", "files/uncommitted"],
                                        capture_output=True, timeout=5)
                if marker.stdout.strip() == b"ready":
                    adb("shell", "am", "force-stop", package)
                    break
                time.sleep(0.4)
            else:
                raise RuntimeError("Uncommitted checkpoint not reached")
        finally:
            if proc.poll() is None:
                proc.terminate()
            proc.wait(timeout=10)
        print("Interrupted test process after both legs, before transaction commit")
    runner = package + ".test/" + package + ".TransferInstrumentation"
    result = (resume_on_network(runner) if sdk == 36 else
              adb("shell", "am", "instrument", "-w", runner, timeout=100))
    if "result=PASS-TRANSFER" not in result:
        print(result[:800])
        # Keep the assertion and its first application frames, not just coroutine internals.
        errors = adb("shell", "logcat", "-d", "-s", "FinStockTest:E")
        print("\n".join(line for line in errors.splitlines()
                         if "Exception" in line or "Error" in line or "io.finstock.pilot." in line)[-2500:])
        raise RuntimeError("Transfer failed")
    if "trialBooks=verified" not in result:
        raise RuntimeError("Missing trial workbook round trip")
    print("PASS API", sdk, "trial accounts and roll workbooks re-read in memory")
    if "quota=reopened-once" not in result:
        raise RuntimeError("Missing SQLite capacity test")
    print("PASS API", sdk, "SQLITE_FULL, rollback, draft retained, retry once, 3 movements after reopen")
    if sdk == 34:
        area.mkdir(mode=0o700)
        # Exact filename only. The generated QA document uses a separate database
        # and contains neither the transfer archive nor any recovery material.
        report = adb("exec-out", "run-as", package, "cat", "cache/qa-layout.pdf", binary=True)
        if not (report.startswith(b"%PDF-") and report.rstrip().endswith(b"%%EOF") and len(report)<3_000_000):
            raise RuntimeError("Missing or invalid synthetic layout sample")
        (area / "qa-layout.pdf").write_bytes(report)
        examples = area / "stage-reports"
        examples.mkdir(mode=0o700)
        for stem in ("stage-0", "stage-1", "stage-2", "balances", "cards", "materials-march", "materials-april", "revenue", "profit", "stock"):
            for suffix, signature in (("pdf", b"%PDF-"), ("xlsx", b"PK")):
                name = f"{stem}.{suffix}"
                data = adb("exec-out", "run-as", package, "cat", "cache/" + name, binary=True)
                if not data.startswith(signature) or len(data)>3_000_000:
                    raise RuntimeError("Missing or invalid synthetic report: " + name)
                (examples / name).write_bytes(data)
        for name in ("trial-accounts.xlsx", "trial-rolls.xlsx"):
            data = adb("exec-out", "run-as", package, "cat", "cache/" + name, binary=True)
            if not data.startswith(b"PK") or len(data) > 500_000:
                raise RuntimeError("Missing or invalid trial workbook: " + name)
            (examples / name).write_bytes(data)
        for name in files:
            blob = adb("exec-out", "run-as", package, "cat", "files/" + name, binary=True)
            signatures = {"transfer.fsb": b"FinStock:pilot:1", "control.fsb": b"FinStock:full:1", "control.xlsx": b"PK"}
            if name == "control.sha256":
                if not re.fullmatch(rb"[0-9a-f]{64}", blob):
                    raise RuntimeError("Missing checksum from API 34")
            elif not (blob.startswith(signatures[name]) if name in signatures else len(blob) == 43):
                raise RuntimeError("Missing or invalid transfer file")
            if name == "control.fsb":
                envelope = adb("exec-out", "run-as", package, "cat", "cache/control-mail.json", binary=True)
                blob = full_attachment(envelope, blob, (area / "control.sha256").read_bytes())
                adb("shell", "run-as", package, "rm", "cache/control-mail.json")
                print("PASS API 34: Android full FSB attachment decoded offline and SHA-256 matched")
            if name == "transfer.fsb":
                # Simulate the Gmail API locally. Never include the key in MIME.
                sent = []
                def fake(request):
                    sent.append(receive(request))
                    return 200, "simulation"
                queue = Outbox(":memory:")
                day = date(2026, 12, 30)
                queue.enqueue(day, blob)
                if (queue.tick(day, 0, False, fake) != "pending" or sent or
                        queue.tick(day, 1, True, fake) != "sent" or sent != [blob]):
                    raise RuntimeError("MIME simulation failed")
                queue.db.close()
                blob = sent[0]
                print("PASS offline MIME simulation: encrypted attachment unchanged")
            (area / name).write_bytes(blob)
        print("PASS API 34: K01-K08, Excel and full snapshot exported offline")
        order_path()
    else:
        # Instrumentation closes and reopens Room. Start a new process after
        # test teardown, without clearing the database or authentication state.
        print("PASS API 36: full FSB review without history, substitution refused, reopened on disk")
        print("PASS API 36: K01-K08 restored from API 34, Excel equality and on-disk verification")
        adb("shell", "am", "force-stop", package)
        print("PASS API 36: restored network triggered Android JobScheduler, fake Gmail accepted once, money and stock unchanged")
        print("PASS API 36: denied token, 401, interrupted upload, no duplicate, stale consent, replaced and missing archives, broken queue slot")
        print("PASS API 36: 401 pauses two other weeks, isolated retry and 403, held copies persist after recovery")
        ui.start()
        ui.credentials(False)
        ui.text("9544,50 ₽")
        ui.text("Наличные   10,00 USD")
        # Small screens can show only two rows below the wallet summary.
        for _ in range(3):
            if any(row.get("text") == "Пример" for row in ui.screen()):
                break
            adb("shell", "input", "swipe", "420", "900", "420", "350", "400")
        ui.text("Пример")
        print("PASS API 36: wrong key, truncation, recovery, replay, conflict, reopen and balances")
        notice_test()
        reboot_test()


if __name__ == "__main__":
    main()
