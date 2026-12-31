"""First launch on a disposable emulator. No installation or private data needed."""
import importlib.util
from pathlib import Path
import unittest
from unittest.mock import call, patch

spec = importlib.util.spec_from_file_location("finstock_first_launch", Path(__file__).with_name("device-ui.py"))
ui = importlib.util.module_from_spec(spec)
spec.loader.exec_module(ui)


def setup(bounds):
    return [{"text": "Создайте PIN"}, {"checkable": "true", "checked": "true"},
            {"text": "Сохранить PIN", "enabled": "true", "bounds": bounds}]


class FirstLaunchTest(unittest.TestCase):
    def test_save_only_after_two_focused_samples(self):
        frames = [setup("a"), setup("a"), setup("b"), setup("b"), [{"text": "Начать учёт"}]]
        focus = iter(["mCurrentFocus=Window{0 io.finstock.pilot/.MainActivity}",
                      "mCurrentFocus=Window{0 launcher/.Home}",
                      "mCurrentFocus=Window{0 io.finstock.pilot/.MainActivity}",
                      "mCurrentFocus=Window{0 io.finstock.pilot/.MainActivity}"])
        with (patch.object(ui, "screen", side_effect=frames),
              patch.object(ui, "adb", side_effect=lambda *args: next(focus) if args[-1]=="window" else ""),
              patch.object(ui, "tap") as tap, patch.object(ui.time, "sleep")):
            ui.wait_for_first_profile()
            tap.assert_called_once_with({"bounds": "b"})

    def test_wait_for_stable_save_and_leave_empty_profile_for_import(self):
        frames = [setup("a"), setup("b"), setup("b"), setup("c"), setup("c"),
                  [], [{"text": "Начать учёт"}]]
        ime = ["", "mInputShown=true", "", "", ""]
        with (patch.object(ui, "screen", side_effect=frames),
              patch.object(ui, "adb", side_effect=ime),
              patch.object(ui, "setup_focused", return_value=True),
              patch.object(ui, "hide_keyboard") as hide,
              patch.object(ui, "tap") as tap,
              patch.object(ui, "reveal", return_value=({"bounds": "example"}, 1)) as reveal,
              patch.object(ui.time, "sleep")):
            ui.wait_for_first_profile()
            self.assertEqual(hide.call_count, 2)
            self.assertEqual(tap.call_args_list, [call({"bounds": "c"})])
            reveal.assert_not_called()

    def test_no_duplicate_save_while_transition_is_delayed(self):
        frames = [setup("a")]*5 + [[{"text": "Пример M00"}]]
        with (patch.object(ui, "screen", side_effect=frames),
              patch.object(ui, "adb", return_value=""),
              patch.object(ui, "setup_focused", return_value=True),
              patch.object(ui, "hide_keyboard"),
              patch.object(ui, "tap") as tap,
              patch.object(ui, "reveal", side_effect=AssertionError("Unrequested sample")),
              patch.object(ui.time, "sleep")):
            ui.wait_for_first_profile()
            self.assertEqual(tap.call_args_list, [call({"bounds": "a"})])

    def test_never_print_raw_values_or_bypass_setup(self):
        for screen in ("Коды не совпадают", "Введите PIN", "Пример M00",
                       "Не удалось проверить доступ. Откройте приложение заново."):
            with (patch.object(ui, "screen", return_value=[{"text": screen}, {"text": "private field"}]),
                  patch.object(ui, "tap") as tap, self.assertRaises(RuntimeError) as error):
                ui.wait_for_first_profile()
            tap.assert_not_called()
            self.assertNotIn("private field", str(error.exception))

    def test_unconfirmed_checkbox_and_disabled_button(self):
        nodes = setup("a")
        nodes[1]["checked"] = "false"
        self.assertEqual(ui.setup_state(nodes), ("unchecked", None))
        nodes[1]["checked"] = "true"
        nodes[2]["enabled"] = "false"
        self.assertEqual(ui.setup_state(nodes), ("not ready", None))
