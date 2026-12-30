"""Tests for pinned candidates. Only run inside a fresh, offline GitHub-hosted AVD."""
import os
from pathlib import Path
import sys
import time

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "lab"))
import observe as ui

project = os.environ["PROJECT"]
ui.PKG, activity = {
    "inventra": ("com.inventra.app", "com.inventra.app.MainActivity"),
    "mmex": ("com.money.manager.ex", "com.money.manager.ex.home.MainActivity"),
    "myexpenses": ("org.totschnig.myexpenses.debug", "org.totschnig.myexpenses.activity.SplashActivity"),
}[project]


def launch(label):
    if (os.getenv("RUNNER_ENVIRONMENT") != "github-hosted" or
            ui.shell("getprop", "ro.kernel.qemu") != "1" or
            ui.shell("settings", "get", "global", "airplane_mode_on") != "1"):
        raise RuntimeError("Only a clean offline test emulator is allowed")
    ui.shell("am", "force-stop", ui.PKG)
    # On MMEX the launcher hands off to the tutorial. Waiting on the launcher
    # itself can time out even after its replacement has appeared.
    ui.shell("am", "start", "-n", ui.PKG+"/"+activity)
    time.sleep(6)
    print("Foreground", [line[:180] for line in ui.shell("dumpsys", "window").splitlines()
                         if "mCurrentFocus" in line], flush=True)
    return ui.snapshot(label)


def select(nodes, title, step):
    n = ui.find(nodes, title)
    if not n and any(v["scroll"] for v in nodes):
        ui.shell("input", "swipe", 550, 1700, 550, 580, 400)
        nodes = ui.snapshot(step+"-scroll")
        n = ui.find(nodes, title)
    if not n:
        raise RuntimeError("Missing "+step)
    return ui.tap(n, step)


def inventory(nodes):
    nodes = select(nodes, "Products", "items")
    nodes = select(nodes, "Add Product", "product-form")
    field = next(n for n in nodes if n["widget"] == "EditText")
    ui.fill(field, "Film")
    nodes = ui.snapshot("name")
    if not ui.find(nodes, "Film"):
        raise RuntimeError("Check product name")
    nodes = select(nodes, "Add Product", "saved")
    for price in ["180", "210"]:
        nodes = select(nodes, "Stock In", "receipt-"+price)
        edits = [n for n in nodes if n["widget"] == "EditText"]
        if not ui.find(nodes, "Film"):
            raise RuntimeError("No matching item")
        # Prefer the edit box closest to each field caption. Product is read only.
        for caption, value in [(r"Quantity \*", "10"), (r"Cost per Unit \*", price)]:
            label = ui.find(nodes, caption)
            if not label:
                raise RuntimeError("No "+caption)
            edit = min(edits, key=lambda n: abs(n["point"][1]-label["point"][1]))
            ui.fill(edit, value)
        nodes = ui.snapshot("preview-"+price)
        if not ui.find(nodes, price) or not ui.find(nodes, "10"):
            raise RuntimeError("Review quantity and cost")
        nodes = select(nodes, "Confirm Stock In", "posted-"+price)
    nodes = select(launch("reopen"), "Products", "stock-after-restart")
    if not (ui.find(nodes, "Film") and ui.find(nodes, r".*195[.,]00.*") and
            ui.find(nodes, r"20(\.0+)? .*")):
        raise RuntimeError("No proof of the average cost after restart")
    select(nodes, "Inventory", "inventory")


def finance(nodes):
    # Stop on anything requiring consent, storage permissions or remote accounts.
    for i in range(8):
        if project == "mmex":
            intro = next((p for p in nodes if p["id"] == "skipTextView"), None)
            if intro:
                nodes = ui.tap(intro, "tutorial-close")
                if ui.find(nodes,"General|General settings|Language"):
                    # Keep language defaults on this empty emulator.
                    nodes = ui.back("after-general")
                    time.sleep(2)
                    nodes = ui.snapshot("storage-options")
                continue
            create = next((p for p in nodes if p["id"] == "createDatabaseButton"), None)
            if create:
                nodes = ui.tap(create, "create-database")
                if (ui.find(nodes,"Downloads") and ui.find(nodes,"Save")
                        and ui.find(nodes,r"your_data_\d{8}_\d{6}[.]mmb")
                        and not ui.find(nodes,".*replace.*")):
                    nodes = ui.action(nodes, "Save", "create-local-file")
                    time.sleep(3)
                    nodes = ui.snapshot("database-landing")
                    if ui.find(nodes, r"Enter password [(]optional[)]") and ui.find(nodes, "Just for .emb file"):
                        # Empty, synthetic .mmb on the disposable device. No encrypted file.
                        nodes = ui.action(nodes, "OK", "empty-mmb")
                        time.sleep(4)
                        nodes = ui.snapshot("after-empty-mmb")
                        new = ui.find(nodes, "Create new account|Create account|Add Account")
                        if new:
                            nodes = ui.tap(new, "new-account")
                            name = next((n for n in nodes if n["id"] == "editTextAccountName"), None)
                            if name:
                                ui.fill(name, "Pilot")
                                nodes = ui.snapshot("account-preview")
                                if ui.find(nodes, "Pilot") and ui.find(nodes, "Save"):
                                    nodes = ui.action(nodes, "Save", "first-account")
                                    time.sleep(3)
                                    nodes = ui.snapshot("account-ready")
                                    if ui.find(nodes, "Pilot"):
                                        nodes = ui.action(nodes, "Pilot", "first-account-ledger")
                                        add = ui.find(nodes, "Add transaction|New transaction|Add")
                                        add = add or next((n for n in nodes if n["id"] == "fab" and n["tap"]), None)
                                        if add:
                                            nodes = ui.tap(add, "first-transaction")
                                            if ui.find(nodes,"Deposit|Income"):
                                                nodes = ui.action(nodes,"Deposit|Income","deposit-entry")
                                            if ui.find(nodes,"Transfer"):
                                                ui.action(nodes,"Transfer","transfer-entry")
                            return
                break
        button = ui.find(nodes, "Skip|Get started|Start fresh|Start from scratch|Next|Continue|"
                               "Create new database|New database|Create a new database|Done|Finish|"
                               "Start with an empty database|Create my first account|Create account")
        if not button or not button["enabled"]:
            break
        previous = [p["label"] for p in nodes]
        nodes = ui.tap(button, "intro-"+str(i))
        if previous == [p["label"] for p in nodes]:
            break
    nodes = launch("reopen")
    if project == "myexpenses":
        expense = ui.find(nodes, r"New Transaction [(]Expense[)]")
        if expense:
            nodes = ui.tap(expense, "expense-entry")
            if ui.find(nodes, "Expense") and ui.find(nodes, "Income"):
                nodes = select(nodes, "Income", "income-entry")
                if ui.find(nodes, "Transfer"):
                    select(nodes, "Transfer", "transfer-entry")
            nodes = launch("return-home")
            if ui.find(nodes, "More options"):
                options = select(nodes, "More options", "transaction-types")
                if ui.find(options,"Income"):
                    select(options,"Income","income-form")
                    nodes = launch("return-to-ledger")
                    if ui.find(nodes,"More options"):
                        options = select(nodes,"More options","transfer-options")
                        if ui.find(options,"Transfer"):
                            select(options,"Transfer","transfer-form")


if __name__ == "__main__":
    initial = launch("first-launch")
    (inventory if project == "inventra" else finance)(initial)
