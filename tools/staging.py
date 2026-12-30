"""In-memory import rehearsal for JSON v2. Never writes source rows to disk."""
import argparse
import json
import sqlite3
from pathlib import Path
from financepm import audit, amount, read_v2
from decimal import Decimal
from collections import Counter


def classify(d):
    """Movement groups, not recognition rules. Each source row appears exactly once."""
    legs = {p[key] for p in d["transfers"] for key in ("transactionIdFrom", "transactionIdTo")}
    linked = {r["transactionId"] for r in d["arrear_transaction_relations"]}
    debts = {r["id"] for r in d["arrears"]}
    orphan = {r["transactionId"] for r in d["arrear_transaction_relations"] if r["arrearId"] not in debts}
    categories = {r["id"]: r["type"] for r in d["categories"]}
    precision = {r["id"]: r["point"] for r in d["currencies"]}
    points = {r["id"]: precision[r["currencyId"]] for r in d["accounts"]}
    relations = legs | linked
    review = set(orphan)
    for row in d["transactions"]:
        key, value = row["id"], amount(row["sum"])
        if (value <= 0 or value != value.quantize(Decimal(1).scaleb(-points[row["accountId"]]))
                or (key not in relations and
                    (row.get("source") != 0 or categories.get(row["categoryId"]) != row["type"]))):
            review.add(key)
    for pair in d["transfers"]:
        ids = {pair["transactionIdFrom"], pair["transactionIdTo"]}
        if review & ids:
            review.update(ids)
    for row in d["transactions"]:
        key = row["id"]
        group = ("inactive" if not row["available"] else "review" if key in review else
                 "transfer" if key in legs else "debt" if key in linked else "ordinary")
        yield key, group


def money_totals(rows):
    # Compare movements per wallet and direction. Never add amounts across currencies.
    totals = Counter()
    for wallet, direction, raw, active in rows:
        totals[wallet, direction, active] += amount(raw)
    return totals



def rehearse(d):
    stats = audit(d)
    if any(stats.get(key) for key in ("missing_transfer_leg", "reused_leg", "direction_mismatch",
                                      "state_mismatch", "missing_account", "missing_currency",
                                      "same_account", "different_amount_same_currency", "source1_mismatch",
                                      "transfer_date_mismatch", "debt_and_transfer", "unknown_date",
                                      "unresolved_ancestor", "dangling_debt_account", "plans_without_account")):
        raise ValueError("Invalid money graph")
    groups = list(classify(d))
    source_money = money_totals((r["accountId"], r["type"], r["sum"], r["available"])
                                for r in d["transactions"])
    db = sqlite3.connect(":memory:")
    db.executescript("""
        PRAGMA temp_store=MEMORY;
        PRAGMA foreign_keys=ON;
        CREATE TABLE wallet(id INTEGER PRIMARY KEY, currency INTEGER NOT NULL);
        CREATE TABLE operation(id TEXT PRIMARY KEY, account INTEGER REFERENCES wallet,
           direction INTEGER CHECK(direction IN (1,2)), amount TEXT NOT NULL, stamp TEXT NOT NULL,
           active INTEGER NOT NULL CHECK(active IN (0,1)));
        CREATE TABLE classification(tx TEXT PRIMARY KEY NOT NULL REFERENCES operation,
           bucket TEXT NOT NULL CHECK(bucket IN ('ordinary','transfer','debt','review','inactive')));
        CREATE TABLE transfer(id TEXT PRIMARY KEY, outgoing TEXT UNIQUE REFERENCES operation,
           incoming TEXT UNIQUE REFERENCES operation, CHECK(incoming <> outgoing));
        CREATE TABLE debt(id TEXT PRIMARY KEY);
        CREATE TABLE link(id TEXT PRIMARY KEY, debt_id TEXT REFERENCES debt, tx TEXT REFERENCES operation);
        CREATE TABLE pending(id TEXT PRIMARY KEY, missing_ref TEXT);
    """)
    def load():
        with db:
            queries = [
                ("accounts", "wallet", ("id","currencyId")),
                ("transactions", "operation", ("id","accountId","type","sum","date","available")),
                ("transfers", "transfer", ("id","transactionIdFrom","transactionIdTo")),
                ("arrears", "debt", ("id",)),
            ]
            for name, table, keys in queries:
                params = ",".join("?" for _ in keys)
                db.executemany(f"INSERT INTO {table} VALUES({params}) ON CONFLICT(id) DO NOTHING",
                               (tuple(row[k] for k in keys) for row in d[name]))
            db.executemany("INSERT INTO classification VALUES(?,?) ON CONFLICT(tx) DO NOTHING", groups)
            for r in d["arrear_transaction_relations"]:
                tid, debt = r["transactionId"], r["arrearId"]
                found = db.execute("SELECT 1 FROM operation, debt WHERE operation.id=? AND debt.id=?",
                                   (tid, debt)).fetchone()
                if found:
                    db.execute("INSERT INTO link VALUES(?,?,?) ON CONFLICT(id) DO NOTHING", (r["id"], debt, tid))
                else:
                    db.execute("INSERT INTO pending VALUES(?,?) ON CONFLICT(id) DO NOTHING",
                               (r["id"], json.dumps([tid, debt])))
    def totals():
        return {t: db.execute("SELECT COUNT(*) FROM " + t).fetchone()[0]
                for t in ("wallet","operation","transfer","debt","link","pending")}
    try:
        load()
        before = totals()
        load()
        if totals() != before or db.execute("PRAGMA foreign_key_check").fetchall():
            raise ValueError("Repeat mismatch")
        if before["operation"] != stats["transactions"] or before["transfer"] != stats["transfers"]:
            raise ValueError("Transaction count mismatch")
        if before["link"] + before["pending"] != stats["arrear_transaction_relations"]:
            raise ValueError("Link count mismatch")
        actual = money_totals(db.execute("SELECT account,direction,amount,active FROM operation"))
        if source_money != actual:
            raise ValueError("Per-wallet movement mismatch")
        buckets = dict(db.execute("SELECT bucket, count(*) FROM classification GROUP BY bucket"))
        if sum(buckets.values()) != before["operation"] or buckets != Counter(g for _, g in groups):
            raise ValueError("Movement classification mismatch")
        try:
            with db:
                db.execute("INSERT INTO wallet VALUES(-2147483648,1)")
                db.execute("INSERT INTO operation VALUES('forced-error',-2147483648,0,'0','0',1)")
        except sqlite3.IntegrityError:
            pass
        if totals() != before:
            raise ValueError("Rollback failed")
        return dict(before, groups=buckets, reconciled_wallets=len({i for i,_,_ in actual}),
                    unsupported_sections=stats["unknown_sections"], unsupported_rows=stats["unmapped_auxiliary_rows"])
    finally:
        db.close()


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("file",type=Path)
    path = p.parse_args().file
    if path.stat().st_size > 64 * 1024**2:
        raise SystemExit("Input exceeds the pilot limit")
    try:
        print(rehearse(read_v2(path)))
        print("PASS repeat, foreign keys, rollback")
    except (ValueError, KeyError, TypeError, ArithmeticError, AttributeError, sqlite3.Error) as e:
        raise SystemExit("Check failed: " + type(e).__name__) from None
