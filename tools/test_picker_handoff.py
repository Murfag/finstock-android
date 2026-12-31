"""Synthetic picker handoff. Never rely on a real filesystem or an attached device."""
from importlib.util import module_from_spec, spec_from_file_location
from pathlib import Path
import unittest
from unittest.mock import patch

spec = spec_from_file_location("fixture_transfer", Path(__file__).with_name("transfer-device.py"))
transfer = module_from_spec(spec)
spec.loader.exec_module(transfer)


def fixture(position, enabled="true"):
    return {"bounds": position, "text": "qaexample.txt", "enabled": enabled}


class PickerTest(unittest.TestCase):
    def test_waits_for_an_enabled_unique_stationary_label_and_return(self):
        frames = [[fixture("a")], [fixture("a", "false")], [fixture("a")],
                  [fixture("b")]*2, [fixture("b")], [fixture("c")], [fixture("c")],
                  [fixture("c")], [], []]
        with (patch.object(transfer, "document_nodes", side_effect=frames),
              patch.object(transfer, "picker_focus", side_effect=["picker"]*8+["transition", "app"]),
              patch.object(transfer.ui, "tap") as tap, patch.object(transfer.time, "sleep")):
            transfer.pick_example("qaexample.txt")
            tap.assert_called_once_with(fixture("c"))

    def test_never_taps_when_another_window_has_focus(self):
        with (patch.object(transfer, "document_nodes", return_value=[fixture("a")]),
              patch.object(transfer, "picker_focus", return_value="transition"),
              patch.object(transfer.ui, "tap") as tap, patch.object(transfer.time, "sleep")):
            with self.assertRaisesRegex(RuntimeError, "Example unavailable"):
                transfer.pick_example("qaexample.txt")
            tap.assert_not_called()

    def test_stuck_picker_times_out_without_repeating_input_or_logging_a_path(self):
        with (patch.object(transfer, "document_nodes", return_value=[fixture("a")]),
              patch.object(transfer, "picker_focus", return_value="picker"),
              patch.object(transfer.ui, "tap") as tap, patch.object(transfer.time, "sleep")):
            with self.assertRaisesRegex(RuntimeError, "did not return") as caught:
                transfer.pick_example("qaexample.txt")
            self.assertNotIn("qaexample", str(caught.exception))
            tap.assert_called_once_with(fixture("a"))

    def test_only_known_foreground_packages_count(self):
        for owner, expected in [("com.android.documentsui", "picker"), ("com.google.android.documentsui", "picker"),
                                ("io.finstock.pilot", "app"), ("launcher", "transition")]:
            with patch.object(transfer, "adb", return_value="mCurrentFocus=Window{u0 "+owner+"/.Screen}"):
                self.assertEqual(transfer.picker_focus(), expected)
