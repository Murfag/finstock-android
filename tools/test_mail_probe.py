import datetime
import tempfile
import unittest
from unittest.mock import Mock
from mail_probe import Outbox, HEADER, LIMIT, receive

DAY = datetime.date(2026, 12, 30)
SAMPLE = HEADER + bytes(range(96))  # synthetic bytes, not a real journal


class MailProbe(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.path = self.temp.name + "/queue.db"
        self.q = Outbox(self.path)
        self.q.enqueue(DAY, SAMPLE)
        self.remote = Mock(return_value=(200, "test"))

    def tearDown(self):
        self.q.db.close()
        self.temp.cleanup()

    def restart(self):
        self.q.db.close()
        self.q = Outbox(self.path)

    def test_offline_restart_and_replay(self):
        self.assertEqual(self.q.tick(DAY, 0, False, self.remote), "pending")
        self.remote.assert_not_called()
        self.restart()
        self.assertEqual(self.q.tick(DAY, 5, True, self.remote), "sent")
        self.assertEqual(receive(self.remote.call_args.args[0]), SAMPLE)
        self.restart()
        same_week = datetime.date(2027, 1, 1)
        self.q.enqueue(same_week, SAMPLE)
        self.assertEqual(self.q.tick(same_week, 50, True, self.remote), "sent")
        self.remote.assert_called_once()
        self.assertIsNone(self.q.db.execute("SELECT data FROM queue").fetchone()[0])
        with self.assertRaises(ValueError):
            self.q.enqueue(same_week, SAMPLE + b"x")
        new_week = datetime.date(2027, 1, 4)
        self.q.enqueue(new_week, SAMPLE + b"x")
        self.assertEqual(self.q.tick(new_week, 60, True, self.remote), "sent")
        self.assertEqual(self.remote.call_count, 2)

    def test_rate_limit(self):
        self.remote.side_effect = [(429, None), (429, None), (200, "test")]
        for t in (0, 59, 60, 179):
            self.assertEqual(self.q.tick(DAY, t, True, self.remote), "pending")
            self.restart()
        self.assertEqual(self.q.tick(DAY, 180, True, self.remote), "sent")
        self.assertEqual(self.remote.call_count, 3)

    def test_auth(self):
        self.remote.side_effect = [(401, None), (200, "test")]
        for t in (0, 999):
            self.assertEqual(self.q.tick(DAY, t, True, self.remote), "auth")
        self.q.retry_after_consent(DAY)
        self.assertEqual(self.q.tick(DAY, 1000, True, self.remote), "sent")

    def test_ambiguous_network(self):
        self.remote.side_effect = TimeoutError()
        self.assertEqual(self.q.tick(DAY, 0, True, self.remote), "unknown")
        self.restart()
        self.assertEqual(self.q.tick(DAY, 100, True, self.remote), "unknown")
        self.remote.assert_called_once()

    def test_process_death(self):
        self.remote.side_effect = SystemExit()
        with self.assertRaises(SystemExit):
            self.q.tick(DAY, 0, True, self.remote)
        self.restart()
        self.assertEqual(self.q.tick(DAY, 1, True, self.remote), "unknown")
        self.remote.assert_called_once()

    def test_no_plaintext_or_oversize(self):
        for bad in (b"{}", HEADER, HEADER + bytes(LIMIT)):
            with self.assertRaises(ValueError):
                self.q.enqueue(DAY, bad)
        with self.q.db:
            self.q.db.execute("UPDATE queue SET data=?", (SAMPLE + b"x",))
        with self.assertRaises(ValueError):
            self.q.tick(DAY, 0, True, self.remote)
        self.remote.assert_not_called()

    def test_permanent_failure(self):
        self.remote.return_value = (413, None)
        for t in (1, 2):
            self.assertEqual(self.q.tick(DAY, t, True, self.remote), "review")
        self.remote.assert_called_once()
