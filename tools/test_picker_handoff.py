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

    def test_hidden_or_disabled_parent_cannot_make_a_file_selectable(self):
        label = '<node package="com.android.documentsui" enabled="true" text="qaexample.txt" />'
        for status in ('enabled="false"', 'visible-to-user="false"'):
            page = f'<hierarchy><node {status}>{label}</node>{label}</hierarchy>'
            with patch.object(transfer, "adb", return_value=page):
                self.assertEqual(len(transfer.document_nodes()), 1)
        with patch.object(transfer, "adb", return_value="<hierarchy><node></hierarchy>"):
            self.assertEqual(transfer.document_nodes(), [])

    def test_timeout_only_reports_window_and_row_state(self):
        frames = [[fixture("one")], [fixture("one")], [fixture("two")],
                  [{**fixture("one"), "selected": "true"}], [], [fixture("one")]*2,
                  [{"text": "unrelated"}]] + [[]]*13
        with (patch.object(transfer, "document_nodes", side_effect=frames),
              patch.object(transfer, "picker_focus", side_effect=["picker"]*7 + ["transition"]*13),
              patch.object(transfer.ui, "tap") as tap, patch.object(transfer.time, "sleep")):
            with self.assertRaises(RuntimeError) as caught:
                transfer.pick_example("qaexample.txt")
            message = str(caught.exception)
            self.assertIn("after=moved,marked,empty,ambiguous,absent,transition", message)
            for value in ("qaexample", "one", "two", "unrelated"):
                self.assertNotIn(value, message)
            tap.assert_called_once_with(fixture("one"))

    def test_only_known_foreground_packages_count(self):
        for owner, expected in [("com.android.documentsui", "picker"), ("com.google.android.documentsui", "picker"),
                                ("io.finstock.pilot", "app"), ("launcher", "transition"), ("test.com.android.documentsui", "transition"),
                                ("other.io.finstock.pilot", "transition")]:
            with patch.object(transfer, "adb", return_value="mCurrentFocus=Window{u0 "+owner+"/.Screen}"):
                self.assertEqual(transfer.picker_focus(), expected)
