import unittest
from financepm import audit
from staging import rehearse


def sample():
    return dict(version=2,
        accounts=[dict(id=i, balance="0.00", active=1, currencyId=i) for i in [1, 2]],
        currencies=[dict(id=i, point=2) for i in [1, 2]],
        categories=[dict(id=i, parentId=i-1, type=1) for i in range(1,5)],
        transactions=[dict(id="a", accountId=1, sum="8300.00", type=2, date="1704067200000",
                           categoryId=0, source=1, available=1),
                      dict(id="b", accountId=2, sum="100.00", type=1, date="1704067200000",
                           categoryId=0, source=1, available=1)],
        transfers=[dict(id="t", transactionIdFrom="a", transactionIdTo="b", available=1)],
        arrears=[], arrear_transaction_relations=[], plan_operations=[])


class Preflight(unittest.TestCase):
    def test_staging(self):
        d = sample()
        d["arrears"] = [dict(id="d",accountId=1)]
        d["arrear_transaction_relations"] = [dict(id="missing",arrearId="d",transactionId="gone")]
        totals = rehearse(d)
        self.assertEqual((totals["wallet"],totals["operation"],totals["transfer"],totals["pending"]),(2,2,1,1))
        d["transactions"].pop()
        with self.assertRaises(ValueError):
            rehearse(d)
    def test_pair(self):
        r = audit(sample())
        self.assertEqual((r["max_depth"], r["cross_currency"], r["distinct_transfer_legs"],
                          r["rows_outside_transfers"]), (4,1,2,0))
    def test_orphans(self):
        d = sample()
        d["transactions"].pop()
        d["arrear_transaction_relations"].append(dict(id="rel", arrearId="d", transactionId="missing"))
        r = audit(d)
        self.assertEqual(r["missing_transfer_leg"], 1)
        self.assertEqual(r["debt_links_without_transaction"], 1)
        self.assertEqual(r["debt_links_without_debt"], 1)
    def test_reuse(self):
        d = sample()
        d["transfers"].append(dict(d["transfers"][0], id="u"))
        self.assertEqual(audit(d)["reused_leg"],1)
    def test_cycles_and_versions(self):
        d = sample()
        d["categories"][0]["parentId"] = 4
        with self.assertRaises(ValueError):
            audit(d)
        with self.assertRaises(ValueError):
            audit(dict(version=3))
    def test_duplicate(self):
        d = sample()
        d["transactions"] *= 2
        with self.assertRaises(ValueError):
            audit(d)


if __name__ == "__main__":
    unittest.main()
