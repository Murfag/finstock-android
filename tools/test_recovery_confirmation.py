"""Exercise only synthetic control state, without an emulator or any field values."""
import importlib.util
from pathlib import Path
import unittest
from unittest.mock import patch


spec = importlib.util.spec_from_file_location("finstock_device_controls", Path(__file__).with_name("device-ui.py"))
ui = importlib.util.module_from_spec(spec)
spec.loader.exec_module(ui)


def box(bounds="first", checked=False):
    return dict(checkable="true", checked="true" if checked else "false", enabled="true", bounds=bounds)


class RecoveryConfirmationTest(unittest.TestCase):
    def exercise(self, frames, keyboard=False):
        now = [0.0]
        ready = iter(frames)
        def sleep(seconds):
            now[0] += seconds
        with patch.object(ui, "time") as clock, patch.object(ui, "screen", side_effect=lambda: next(ready, [])), \
             patch.object(ui, "adb", side_effect=["mInputShown=true"] + [""] * 200 if keyboard else [""] * 200), \
             patch.object(ui, "hide_keyboard") as dismiss, patch.object(ui, "tap") as touch:
            clock.monotonic.side_effect = lambda: now[0]
            clock.sleep.side_effect = sleep
            ui.confirm_recovery_saved()
            self.assertEqual(dismiss.call_count, int(keyboard))
            return [call.args[0]["bounds"] for call in touch.call_args_list]

    def test_wait_for_stable_bounds_and_acknowledgement(self):
        self.assertEqual(self.exercise([[box()], [box("next")], [box("next")],
                                        [box("next")], [box("next", True)]], True), ["next"])

    def test_never_clear_a_checked_box_or_tap_ambiguous_controls(self):
        self.assertEqual(self.exercise([[box(), box()], [box(), box()], [box(checked=True)]]), [])

    def test_retry_only_after_unconfirmed_tap(self):
        self.assertEqual(self.exercise([[box()]] * 10 + [[box(checked=True)]]), ["first", "first"])

    def test_failure_is_bounded(self):
        with self.assertRaisesRegex(RuntimeError, "Recovery confirmation remained unavailable"):
            self.exercise([[box()]] * 150)
