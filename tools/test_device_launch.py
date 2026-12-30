"""Simulate window transitions without collecting a UI hierarchy or credentials."""
import importlib.util
from pathlib import Path
import unittest
from unittest.mock import patch

spec = importlib.util.spec_from_file_location("device_ui", Path(__file__).with_name("device-ui.py"))
ui = importlib.util.module_from_spec(spec)
spec.loader.exec_module(ui)


class LaunchTest(unittest.TestCase):
    def simulate(self, windows, failure=None, crash=False, first=False):
        windows = iter(windows)
        starts = []

        def fake(*args):
            if args[1] == "am":
                starts.append(args)
            if args[1] == "dumpsys":
                return "mCurrentFocus=" + next(windows)
            if args[1] == "logcat" and crash:
                return ui.PACKAGE
            return ""

        with patch.object(ui, "adb", fake), patch.object(ui.time, "sleep"), patch("builtins.print"):
            if failure:
                with self.assertRaisesRegex(RuntimeError, failure):
                    ui.start(first_install=first)
            else:
                ui.start(first_install=first)
        return len(starts)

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
