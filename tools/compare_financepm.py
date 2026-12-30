"""Compare two controlled FinancePM v2 snapshots. Never emit row contents or identifiers."""
from argparse import ArgumentParser
from collections import Counter
from decimal import localcontext
import json
from pathlib import Path
from financepm import amount, read_v2
from staging import rehearse, classify


def compare(before, after):
    with localcontext() as ctx:
        ctx.prec = 48
        for data in (before, after):
            rehearse(data)
        wallets = [{r["id"]: r for r in d["accounts"]} for d in (before, after)]
        currencies = [{r["id"]: r["point"] for r in d["currencies"]} for d in (before, after)]
        transactions = [{r["id"]: r for r in d["transactions"]} for d in (before, after)]
        groups = [dict(classify(d)) for d in (before, after)]
        delta = Counter()
        uncertain = set()
        stats = Counter()
        a, b = transactions
        for key in a.keys() | b.keys():
            if a.get(key) == b.get(key) and groups[0].get(key) == groups[1].get(key):
                continue
            if key not in a:
                stats["inserted"] += 1
            elif key not in b:
                stats["removed"] += 1
            elif a[key]["available"] and not b[key]["available"]:
                stats["deactivated"] += 1
            else:
                stats["edited"] += 1
            for i, sign in enumerate((-1, 1)):
                row = transactions[i].get(key)
                if not row or not row["available"]:
                    continue
                wallet = row["accountId"]
                if groups[i][key] not in ("ordinary", "transfer"):
                    uncertain.add(wallet)
                delta[wallet] += sign * (1 if row["type"] == 1 else -1) * amount(row["sum"])
        left, right = wallets
        for key in left.keys() | right.keys():
            if key not in left or key not in right:
                stats["wallet_set_changed"] += 1
                continue
            old, new = left[key], right[key]
            currency = old["currencyId"]
            if (currency != new["currencyId"] or currencies[0][currency] != currencies[1][currency]
                    or old["active"] != new["active"] or key in uncertain):
                stats["wallet_needs_review"] += 1
                continue
            diff = amount(new["balance"]) - amount(old["balance"])
            if diff == delta[key]:
                stats["matches_movement" if diff else "no_evidence"] += 1
            elif not diff:
                stats["unchanged_balance"] += 1
            else:
                stats["mismatch"] += 1
        return dict(stats)


if __name__ == "__main__":
    parser = ArgumentParser(description=__doc__)
    parser.add_argument("before", type=Path)
    parser.add_argument("after", type=Path)
    args = parser.parse_args()
    try:
        print(json.dumps(compare(read_v2(args.before), read_v2(args.after)), sort_keys=True))
    except (ValueError, KeyError, TypeError, ArithmeticError, AttributeError, OSError) as exc:
        raise SystemExit("Check failed: " + type(exc).__name__) from None
