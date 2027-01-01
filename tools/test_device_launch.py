"""Simulate window transitions without collecting a UI hierarchy or credentials."""
import importlib.util
from pathlib import Path
import unittest
import tempfile
from unittest.mock import patch

spec = importlib.util.spec_from_file_location("device_ui", Path(__file__).with_name("device-ui.py"))
ui = importlib.util.module_from_spec(spec)
spec.loader.exec_module(ui)


class LaunchTest(unittest.TestCase):
    def simulate(self, windows, failure=None, crash=False, first=False, events=""):
        windows = iter(windows)
        starts = []

        def fake(*args):
            if args[1:3] == ("am", "start"):
                starts.append(args)
            if args[1] == "dumpsys":
                return "mCurrentFocus=" + next(windows)
            if "events" in args:
                return events
            if args[1] == "logcat" and crash:
                return ui.PACKAGE
            return ""

        with patch.object(ui, "adb", fake), patch.object(ui.time, "sleep"), patch("builtins.print"):
            if failure:
                with self.assertRaisesRegex(RuntimeError, failure):
                    ui.start(first_install=first)
            else:
                ui.start(first_install=first)
        self.starts = starts
        return len(starts)

    def test_only_unused_profile_can_replace_the_task(self):
        self.simulate(["launcher"]*10 + [ui.PACKAGE], first=True)
        self.assertEqual(["0x10008000" in s for s in self.starts], [False, False, True])
        self.simulate(["launcher"]*3 + [ui.PACKAGE])
        self.assertFalse(any("0x10008000" in s for s in self.starts))

    def test_anr_and_error_dialog_do_not_count_as_success(self):
        self.assertEqual(self.simulate(["Application Error: " + ui.PACKAGE], "dialog"), 1)
        self.assertEqual(self.simulate(["launcher"]*5, "ANR", first=True,
                                       events="am_anr: " + ui.PACKAGE), 1)
        self.assertEqual(self.simulate(["launcher"]*5 + [ui.PACKAGE], first=True,
                                       events="am_anr: other"), 2)

    def test_wait_and_recover_only_from_launcher(self):
        self.assertEqual(self.simulate(["null", "launcher", "Launcher", ui.PACKAGE]), 3)
        self.assertEqual(self.simulate(["launcher"]*4, "four starts"), 4)
        self.assertEqual(self.simulate(["null"]*5, "No focused"), 1)

    def test_crashes_and_dialogs_are_not_hidden(self):
        self.assertEqual(self.simulate(["launcher"], "crash", crash=True), 1)
        self.assertEqual(self.simulate(["permissioncontroller"], "dialog"), 1)

    def test_slow_boot_waits_for_the_activity_before_restarting(self):
        self.assertEqual(self.simulate(["launcher"]*4 + [ui.PACKAGE], first=True), 1)
        self.assertEqual(self.simulate(["launcher", "permissioncontroller"], "dialog", first=True), 1)

    def test_wait_for_home_is_separate_from_activity_start(self):
        with patch.object(ui, "adb") as adb, patch.object(ui.time, "sleep") as sleep:
            adb.side_effect = ["", ""] + ["mCurrentFocus=" + w for w in
                                          ("Launcher", "null", "launcher", "launcher", "Launcher")]
            ui.wait_for_home()
            self.assertEqual(sleep.call_count, 4)
            self.assertFalse(any(call.args[1] == "am" for call in adb.call_args_list))

    def test_home_timeout_and_system_dialog_are_not_bypassed(self):
        with patch.object(ui, "adb", return_value="mCurrentFocus=null"), patch.object(ui.time, "sleep"):
            with self.assertRaisesRegex(RuntimeError, "never settled"):
                ui.wait_for_home()
        with patch.object(ui, "adb", return_value="mCurrentFocus=permissioncontroller"):
            with self.assertRaisesRegex(RuntimeError, "Unexpected window"):
                ui.wait_for_home()

    def test_transient_focus_must_clear_without_a_tap(self):
        windows = ["launcher", "launcher", "NotificationShade",
                   "launcher\nmCurrentFocus=other", "Launcher", "launcher", "Launcher"]
        with patch.object(ui, "adb") as adb, patch.object(ui.time, "sleep") as sleep, patch("builtins.print"):
            adb.side_effect = ["", ""] + ["mCurrentFocus=" + w for w in windows]
            ui.wait_for_home()
            self.assertEqual(sleep.call_count, len(windows)-1)
            self.assertTrue(all(c.args == ("shell", "dumpsys", "window") for c in adb.call_args_list[2:]))

    def test_persistent_window_or_crash_stops_before_start(self):
        for window, reason, polls in (("other", "persistent", 15), ("Application Error: Launcher", "dialog", 1),
                                      ("Application Not Responding", "dialog", 1), ("PermissionController", "dialog", 1)):
            with patch.object(ui, "adb", return_value="mCurrentFocus=" + window) as adb, patch.object(ui.time, "sleep"):
                with self.assertRaisesRegex(RuntimeError, reason):
                    ui.wait_for_home()
                self.assertEqual(adb.call_count, polls+2)

    def test_dialog_is_checked_before_matching_package_or_launcher(self):
        for window, pattern in (
            ("Application Not Responding: " + ui.PACKAGE, "dialog, ANR, FinStock"),
            ("Application Error: Launcher", "dialog, crash, launcher"),
            ("ANRDialog com.android.systemui", "dialog, ANR, System UI"),
            ("GrantPermissionsActivity " + ui.PACKAGE, "dialog, permission, FinStock"),
            (ui.PACKAGE + "\nmCurrentFocus=CrashDialog", "dialog, crash, unknown"),
        ):
            self.assertEqual(self.simulate([window], pattern, first=True), 1)

    def test_pre_install_error_does_not_include_window_title(self):
        with patch.object(ui, "adb", return_value="mCurrentFocus=Application Error: private-title"):
            with self.assertRaises(RuntimeError) as error:
                ui.wait_for_home("before installation")
            self.assertEqual(str(error.exception),
                             "Unexpected window before installation (dialog, crash, unknown)")

    def test_only_an_isolated_launcher_anr_before_install_can_request_a_new_avd(self):
        launcher = "mCurrentFocus=Application Not Responding: com.android.launcher3"
        with self.assertRaises(ui.ColdLauncherAnr):
            ui.reject_dialog([launcher], "before installation")
        for focus, phase in (
            ([launcher], "before baseline launch"),
            ([launcher], "during startup"),
            ([launcher, "mCurrentFocus=permissioncontroller"], "before installation"),
            (["Application Error: Launcher"], "before installation"),
            (["Application Not Responding: " + ui.PACKAGE], "before installation"),
        ):
            with self.assertRaises(RuntimeError) as error:
                ui.reject_dialog(focus, phase)
            self.assertNotIsInstance(error.exception, ui.ColdLauncherAnr)

    def test_new_avd_signal_requires_preinstall_launcher_and_a_marker(self):
        with tempfile.TemporaryDirectory() as tmp:
            marker = Path(tmp) / "anr"
            environment = {"RUNNER_ENVIRONMENT": "github-hosted",
                           "FINSTOCK_COLD_LAUNCHER_MARKER": str(marker)}
            with patch.dict(ui.os.environ, environment, clear=True):
                with patch.object(ui, "wait_for_home", side_effect=RuntimeError("dialog")):
                    with self.assertRaisesRegex(RuntimeError, "dialog"):
                        ui.check_empty_launcher()
                self.assertFalse(marker.exists())
                with patch.object(ui, "wait_for_home", side_effect=ui.ColdLauncherAnr("launcher")) as wait:
                    with self.assertRaises(SystemExit) as error:
                        ui.check_empty_launcher()
                    wait.assert_called_once_with("before installation")
                self.assertEqual(error.exception.code, 75)
                self.assertEqual(marker.read_text(encoding="ascii"), "before-install")
            marker.unlink()
            with patch.dict(ui.os.environ, {"RUNNER_ENVIRONMENT": "github-hosted"}, clear=True), \
                    patch.object(ui, "wait_for_home", side_effect=ui.ColdLauncherAnr("launcher")):
                with self.assertRaises(ui.ColdLauncherAnr):
                    ui.check_empty_launcher()
            self.assertFalse(marker.exists())

    def test_editor_loses_focus_during_resize_and_is_selected_again_before_input(self):
        def form(bounds, focused):
            return [{"text": "Создайте PIN"},
                    {"class": "android.widget.EditText", "enabled": "true", "bounds": "[1,2][3,4]"},
                    {"class": "android.widget.EditText", "enabled": "true", "bounds": bounds,
                     "focused": "true" if focused else "false"}]

        original, resized = "[3,4][5,6]", "[2,3][4,5]"
        states = [form(original, False)] * 2 + [form(original, True), form(resized, False),
                                              form(resized, False)] + [form(resized, True)] * 2
        with patch.object(ui, "screen", side_effect=states), patch.object(ui, "tap") as taps, \
                patch.object(ui, "setup_focused", return_value=True), patch.object(ui, "adb") as device, \
                patch.object(ui.time, "sleep"), patch.object(ui.time, "monotonic", side_effect=range(50)):
            ui.focus_initial_editor(1)
            self.assertEqual([c.args[0] for c in taps.call_args_list],
                             [{"bounds": original}, {"bounds": resized}])
            device.assert_not_called()

    def test_editor_wait_rejects_unfocused_window_and_never_submits(self):
        row = {"class": "android.widget.EditText", "enabled": "true", "bounds": "[1,2][3,4]"}
        with patch.object(ui, "screen", return_value=[{"text": "Создайте PIN"}, row, row]), \
                patch.object(ui, "setup_focused", return_value=False), patch.object(ui, "tap") as taps, \
                patch.object(ui, "adb") as device, patch.object(ui.time, "sleep"), \
                patch.object(ui.time, "monotonic", side_effect=range(100)):
            with self.assertRaisesRegex(RuntimeError, "Initial editor never settled"):
                ui.focus_initial_editor(0)
            taps.assert_not_called()
            device.assert_not_called()
