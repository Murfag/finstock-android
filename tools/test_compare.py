from copy import deepcopy
import unittest
from compare_financepm import compare
from test_financepm import sample


class CompareTest(unittest.TestCase):
    def setUp(self):
        self.b = sample()
        self.a = dict(deepcopy(self.b), transactions=[], transfers=[])

    def test_self(self):
        self.assertEqual(compare(self.b, self.b), {"no_evidence": 2})

    def test_fx(self):
        self.assertEqual(compare(self.a, self.b), {"inserted": 2, "unchanged_balance": 2})
        self.b["accounts"][0]["balance"] = "-8300.00"
        self.b["accounts"][1]["balance"] = "100"
        self.assertEqual(compare(self.a, self.b), {"inserted": 2, "matches_movement": 2})
        self.assertEqual(compare(self.b, self.a), {"removed": 2, "matches_movement": 2})

    def test_soft_delete(self):
        old = deepcopy(self.b)
        for r in self.b["transactions"] + self.b["transfers"]:
            r["available"] = 0
        self.assertEqual(compare(old, self.b), {"deactivated": 2, "unchanged_balance": 2})

    def test_edit_moves_between_wallets(self):
        income = dict(self.b["transactions"][1], categoryId=1, source=0, sum="0.03")
        self.a["transactions"].append(income)
        self.b["transfers"].clear()
        self.b["transactions"] = [dict(income, accountId=1, sum="0.07")]
        self.b["accounts"][0]["balance"] = "0.07"
        self.b["accounts"][1]["balance"] = "-0.03"
        self.assertEqual(compare(self.a, self.b), {"edited": 1, "matches_movement": 2})
        self.b["accounts"][1]["balance"] = "-0.04"
        self.assertEqual(compare(self.a, self.b)["mismatch"], 1)

    def test_unknown_and_new_wallet(self):
        self.b["accounts"].append(dict(id=3, currencyId=2, active=1, balance="0"))
        self.b["transactions"][0]["sum"] = "0.001"
        self.assertEqual(compare(self.a, self.b), {"inserted": 2, "wallet_needs_review": 2, "wallet_set_changed": 1})
