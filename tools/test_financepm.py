import unittest
from pathlib import Path
from tempfile import TemporaryDirectory
from financepm import audit, read_v2
from staging import rehearse, money_totals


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
    def test_special_records_do_not_enter_ordinary_flow(self):
        d = sample()
        d["transactions"].extend(dict(d["transactions"][1], id=str(i), source=src, categoryId=cat,
                                      sum=value, available=active)
            for i,(src,cat,value,active) in enumerate([
                (0, 1, "7", 1), (2, 0, "4", 1), (0, 1, "0.001", 1), (0, 1, "0", 1),
                (4, 0, "10", 1), (0, 1, "5", 0), (0, 0, "9", 1)]))
        d["arrears"] = [dict(id="d",accountId=1)]
        d["arrear_transaction_relations"] = [dict(id="r",arrearId="d",transactionId="4")]
        self.assertEqual(rehearse(d)["groups"],
            dict(transfer=2, ordinary=1, review=4, debt=1, inactive=1))

    def test_transfer_quarantine_is_paired(self):
        d = sample()
        d["transactions"][0]["sum"] = "0.001"
        self.assertEqual(rehearse(d)["groups"], {"review":2})

    def test_inconsistent_transfers_stop_staging(self):
        for change in (dict(accountId=1), dict(date="1704067200001"), dict(source=0),
                       dict(available=0), dict(type=2), dict(date="not-a-date")):
            d = sample()
            d["transactions"][1].update(change)
            with self.assertRaises(ValueError):
                rehearse(d)
        d = sample()
        d["accounts"][1]["currencyId"] = 1
        with self.assertRaises(ValueError):
            rehearse(d)

    def test_wallet_and_direction_are_independent(self):
        values = money_totals([(1,1,"0.1",1),(1,1,"0.20",1),(2,1,"0.4",1),(1,2,"0.30",1)])
        self.assertEqual(len(values),3)
        self.assertEqual(str(values[1,1,1]), "0.30")
        self.assertEqual(values[1,1,1], values[1,2,1])

    def test_reject_ambiguous_json_and_bad_money(self):
        with TemporaryDirectory() as folder:
            f = Path(folder) / "fixture.data"
            f.write_text('{"k":1,"k":2}', encoding="utf-8")
            with self.assertRaises(ValueError):
                read_v2(f)
        for val in ("NaN","-1","1e+60","",0.125):
            d = sample()
            d["transactions"][0]["sum"] = val
            with self.assertRaises(ValueError):
                rehearse(d)

    def test_new_sections_are_flagged(self):
        d = sample()
        d.update(limits=[{},{}], future=[{}])
        stats = rehearse(d)
        self.assertEqual((stats["unsupported_sections"],stats["unsupported_rows"]),(1,2))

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
