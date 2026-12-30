"""Read-only, offline FinancePM v2 preflight. Output contains counters only."""
import argparse
import json
from collections import Counter
from decimal import Decimal
from pathlib import Path


def audit(data):
    if data["version"] != 2:
        raise ValueError("Unsupported FinancePM version")
    tables = {}
    stats = Counter()
    for name in ("accounts", "categories", "currencies", "arrears", "transactions",
                 "arrear_transaction_relations", "transfers", "plan_operations"):
        items = data[name]
        tables[name] = {r["id"]: r for r in items}
        if len(tables[name]) != len(items):
            raise ValueError("Duplicate IDs in " + name)
        stats[name] = len(items)
    accounts, categories = tables["accounts"], tables["categories"]
    tx, currencies = tables["transactions"], tables["currencies"]
    sums = {}
    for a in accounts.values():
        if a["currencyId"] not in currencies:
            stats["missing_currency"] += 1
        if not a["active"]:
            stats["inactive_accounts"] += 1
        Decimal(a["balance"])
    for key in categories:
        seen = set()
        parent = key
        while parent in categories:
            if parent in seen:
                raise ValueError("Category cycle")
            seen.add(parent)
            parent = categories[parent]["parentId"]
        stats["max_depth"] = max(len(seen), stats["max_depth"])
        if parent not in (0, -1, None):
            stats["unresolved_ancestor"] += 1
    for key, row in tx.items():
        value = Decimal(row["sum"])
        if not value.is_finite() or value < 0:
            raise ValueError("Invalid transaction amount")
        if not value:
            stats["zero_sum"] += 1
        if not row["date"].isdigit() or len(row["date"]) != 13:
            stats["unknown_date"] += 1
        a = row["accountId"]
        if a not in accounts:
            stats["missing_account"] += 1
        elif accounts[a]["currencyId"] in currencies:
            point = currencies[accounts[a]["currencyId"]]["point"]
            if value != value.quantize(Decimal(1).scaleb(-point)):
                stats["extra_precision"] += 1
        if row["type"] not in (1, 2):
            raise ValueError("Unknown transaction type")
        if row["available"]:
            sums[a] = sums.get(a, Decimal(0)) + (value if row["type"] == 1 else -value)
        if row["categoryId"] not in categories:
            stats["unassigned" if row["categoryId"] in (0, -1, None) else "missing_category"] += 1
        elif categories[row["categoryId"]]["type"] != row["type"]:
            stats["category_type_mismatch"] += 1
    stats["net_equals_balance"] = sum(
        sums.get(i, Decimal(0)) == Decimal(a["balance"]) for i, a in accounts.items()
    )
    legs = set()
    for tr in tables["transfers"].values():
        pair = tr["transactionIdFrom"], tr["transactionIdTo"]
        if any(k not in tx for k in pair):
            stats["missing_transfer_leg"] += 1
            continue
        if pair[0] == pair[1] or legs.intersection(pair):
            stats["reused_leg"] += 1
        legs.update(pair)
        frm, to = map(tx.get, pair)
        if (frm["type"], to["type"]) != (2, 1):
            stats["direction_mismatch"] += 1
        if frm["available"] != to["available"] or frm["available"] != tr["available"]:
            stats["state_mismatch"] += 1
        if frm["accountId"] == to["accountId"]:
            stats["same_account"] += 1
        a, b = [accounts.get(x["accountId"]) for x in (frm, to)]
        if a and b:
            if a["currencyId"] != b["currencyId"]:
                stats["cross_currency"] += 1
            elif Decimal(frm["sum"]) != Decimal(to["sum"]):
                stats["different_amount_same_currency"] += 1
    seen_debt = set()
    stats["source1_mismatch"] = sum(
        (row.get("source") == 1) != (k in legs) for k, row in tx.items()
    )
    for rel in tables["arrear_transaction_relations"].values():
        tid = rel["transactionId"]
        if tid not in tx:
            stats["debt_links_without_transaction"] += 1
        if rel["arrearId"] not in tables["arrears"]:
            stats["debt_links_without_debt"] += 1
        seen_debt.add(tid)
    stats["debt_and_transfer"] = len(seen_debt & legs)
    stats["distinct_transfer_legs"] = len(legs)
    stats["rows_outside_transfers"] = len(tx) - len(legs)
    stats["unclassified_outside_links"] = sum(
        row["categoryId"] not in categories and k not in legs and k not in seen_debt
        for k, row in tx.items()
    )
    stats["transfer_date_mismatch"] = sum(
        tx[r["transactionIdFrom"]]["date"] != tx[r["transactionIdTo"]]["date"]
        for r in tables["transfers"].values()
        if r["transactionIdFrom"] in tx and r["transactionIdTo"] in tx
    )
    stats["dangling_debt_account"] = sum(r["accountId"] not in accounts for r in tables["arrears"].values())
    stats["plans_without_account"] = sum(r["accountId"] not in accounts for r in tables["plan_operations"].values())
    return dict(stats)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("file", type=Path)
    path = parser.parse_args().file
    if path.stat().st_size > 64 * 1024**2:
        raise SystemExit("Input exceeds the pilot limit")
    try:
        print(json.dumps(audit(json.loads(path.read_text(encoding="utf-8-sig"))), indent=2))
    except (ValueError, KeyError, TypeError, ArithmeticError, AttributeError) as error:
        raise SystemExit("Check failed: " + type(error).__name__) from None
