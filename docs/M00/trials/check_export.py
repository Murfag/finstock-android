"""Reproduce the observed FinancePM 3.5.27 export edge with invented IDs and date."""
from copy import deepcopy
from decimal import Decimal
from pathlib import Path
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[3] / 'tools'))
from compare_financepm import compare
from financepm import amount, audit
from staging import classify, rehearse


def pair():
    before = dict(version=2,
                  accounts=[dict(id=101, active=1, currencyId=201, balance="10000.0")],
                  currencies=[dict(id=201, point=0)],
                  categories=[dict(id=301, parentId=0, type=2)],
                  transactions=[], transfers=[], arrears=[],
                  arrear_transaction_relations=[], plan_operations=[])
    after = deepcopy(before)
    after["transactions"].append(dict(id="demo", type=2, source=0, categoryId=301,
                                      accountId=101, date="1704067200000",
                                      available=1, sum="125.5"))
    return before, after


class SyntheticReference(unittest.TestCase):
    def test_exact_value_survives_review(self):
        before, after = pair()
        original = deepcopy(after)
        self.assertEqual(audit(after)["extra_precision"], 1)
        self.assertEqual(dict(classify(after)), {"demo": "review"})
        self.assertEqual(rehearse(after)["reconciled_wallets"], 1)
        self.assertEqual(compare(before, after), {"inserted": 1, "wallet_needs_review": 1})
        self.assertEqual(after, original)

    def test_json_and_spreadsheet_signs(self):
        before, after = pair()
        opening = amount(before["accounts"][0]["balance"])
        row = after["transactions"][0]
        self.assertEqual(row["type"], 2)
        delta = -amount(row["sum"])
        self.assertEqual(delta, Decimal("-125.50"))  # signed numeric cell F2 in the XLS
        self.assertEqual(opening + delta, Decimal("9874.50"))
        self.assertEqual(amount(after["accounts"][0]["balance"]), opening)

    def test_control_changing_only_point(self):
        before, after = pair()
        for d in (before, after):
            d["currencies"][0]["point"] = 2
        self.assertEqual(dict(classify(after)), {"demo": "ordinary"})
        self.assertEqual(compare(before, after), {"inserted": 1, "unchanged_balance": 1})

    def test_one_exchange_two_legs_not_income(self):
        _, data = pair()
        data["accounts"].append(dict(id=102, active=1, currencyId=202, balance="0.0"))
        data["currencies"].append(dict(id=202, point=2))
        data["categories"].append(dict(id=302, parentId=0, type=1))
        row = data["transactions"][0]
        data["transactions"].extend([
            dict(row, id="out", sum="8300.0", categoryId=0, source=1),
            dict(row, id="in", sum="100.0", type=1, categoryId=0, source=1, accountId=102),
            dict(row, id="salary", sum="800.0", type=1, categoryId=302),
        ])
        data["transfers"] = [dict(id="fx", transactionIdFrom="out",
                                  transactionIdTo="in", available=1)]
        stats = rehearse(data)
        self.assertEqual((stats["operation"], stats["transfer"], stats["reconciled_wallets"]),
                         (4, 1, 2))
        self.assertEqual(stats["groups"], {"review": 1, "transfer": 2, "ordinary": 1})
        # Observed XLS column F by wallet, independent of JSON order.
        signed = sorted((t["accountId"], amount(t["sum"]) * (1 if t["type"] == 1 else -1))
                        for t in data["transactions"])
        self.assertEqual(signed, [(101, -8300), (101, Decimal("-125.50")), (101, 800), (102, 100)])
        balances = {a["id"]: amount(a["balance"]) for a in data["accounts"]}
        for t in data["transactions"]:
            balances[t["accountId"]] += amount(t["sum"]) * (1 if t["type"] == 1 else -1)
        self.assertEqual(balances, {101: Decimal("2374.50"), 102: Decimal("100.00")})

    def test_loan_links_exclude_both_movements_from_ordinary(self):
        _, data = pair()
        row = data["transactions"][0]
        data["transactions"] = [dict(row, id="give", sum="500.0", source=2, categoryId=0),
                                dict(row, id="return", sum="200.0", type=1, source=3, categoryId=0)]
        data["arrears"] = [dict(id="loan", accountId=101)]
        data["arrear_transaction_relations"] = [
            dict(id="L1", arrearId="loan", transactionId="give"),
            dict(id="L2", arrearId="loan", transactionId="return"),
        ]
        stats = rehearse(data)
        self.assertEqual((stats["debt"], stats["link"], stats["pending"]), (1, 2, 0))
        self.assertEqual(stats["groups"], {"debt": 2})
        debt = sum(amount(t["sum"]) * (1 if t["type"] == 2 else -1)
                   for t in data["transactions"])
        self.assertEqual(debt, 300)
        self.assertEqual(amount(data["accounts"][0]["balance"]) - debt, 9700)


if __name__ == '__main__':
    unittest.main()
