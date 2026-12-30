from dataclasses import replace
import unittest

from verify_update import Package, compare


class UpdateChecks(unittest.TestCase):
    def test_require_increasing_version_and_the_same_signer(self):
        old = Package(63, "trial", "a" * 64, "b" * 64, False)
        new = replace(old, code=65, digest="c" * 64)
        compare(old, new)
        for bad in (old, replace(new, code=62), replace(new, cert="d" * 64),
                    replace(new, debuggable=True)):
            with self.assertRaises(ValueError):
                compare(old, bad)
