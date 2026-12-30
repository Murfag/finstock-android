"""In-memory import rehearsal for JSON v2. Never writes source rows to disk."""
import argparse
import json
import sqlite3
from pathlib import Path
from financepm import audit


def rehearse(d):
    stats = audit(d)
    if any(stats.get(key) for key in ("missing_transfer_leg", "reused_leg", "direction_mismatch",
                                      "state_mismatch", "missing_account", "missing_currency")):
        raise ValueError("Invalid money graph")
    db = sqlite3.connect(":memory:")
    db.executescript("""
        PRAGMA temp_store=MEMORY;
        PRAGMA foreign_keys=ON;
        CREATE TABLE wallet(id INTEGER PRIMARY KEY, currency INTEGER NOT NULL);
        CREATE TABLE operation(id TEXT PRIMARY KEY, account INTEGER REFERENCES wallet,
           direction INTEGER CHECK(direction IN (1,2)), amount TEXT NOT NULL, stamp TEXT NOT NULL);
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
                ("transactions", "operation", ("id","accountId","type","sum","date")),
                ("transfers", "transfer", ("id","transactionIdFrom","transactionIdTo")),
                ("arrears", "debt", ("id",)),
            ]
            for name, table, keys in queries:
                params = ",".join("?" for _ in keys)
                db.executemany(f"INSERT INTO {table} VALUES({params}) ON CONFLICT(id) DO NOTHING",
                               (tuple(row[k] for k in keys) for row in d[name]))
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
        try:
            with db:
                db.execute("INSERT INTO wallet VALUES(-2147483648,1)")
                db.execute("INSERT INTO operation VALUES('forced-error',-2147483648,0,'0','0')")
        except sqlite3.IntegrityError:
            pass
        if totals() != before:
            raise ValueError("Rollback failed")
        return before
    finally:
        db.close()


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("file",type=Path)
    path = p.parse_args().file
    if path.stat().st_size > 64 * 1024**2:
        raise SystemExit("Input exceeds the pilot limit")
    try:
        print(rehearse(json.loads(path.read_text(encoding="utf-8-sig"))))
        print("PASS repeat, foreign keys, rollback")
    except (ValueError, KeyError, TypeError, ArithmeticError, AttributeError, sqlite3.Error) as e:
        raise SystemExit("Check failed: " + type(e).__name__) from None
