"""Test the notification permission precondition without touching an Android device."""
from importlib.util import module_from_spec, spec_from_file_location
from pathlib import Path
import unittest
from unittest.mock import patch

spec = spec_from_file_location("transfer_device", Path(__file__).with_name("transfer-device.py"))
device = module_from_spec(spec)
spec.loader.exec_module(device)


class NotificationPreconditionTest(unittest.TestCase):
    def observe(self, denied):
        now = [0]
        def read(*args):
            self.assertEqual(args, ("shell", "dumpsys", "package", device.package))
            return "android.permission.POST_NOTIFICATIONS: granted=" + ("false" if denied(now[0]) else "true")

        def pause(seconds):
            now[0] += seconds

        with patch("builtins.print"):
            device.verify_denied("in simulated test", 10, clock=lambda: now[0], pause=pause, shell=read)
        return now[0]

    def test_one_initial_negative_read_is_not_enough(self):
        with self.assertRaisesRegex(RuntimeError, "not stable"):
            self.observe(lambda t: t < 2)

    def test_waits_for_the_full_interval_after_first_confirmation(self):
        self.assertEqual(self.observe(lambda t: t >= 3), 13)

    def test_timeout_when_permission_is_still_granted(self):
        with self.assertRaisesRegex(RuntimeError, "not confirmed"):
            self.observe(lambda t: False)
