"""Tests for pinned candidates. Only run inside a fresh, offline GitHub-hosted AVD."""
import os
from pathlib import Path
import sys
import re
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
    if project == "mmex" and label in ("deposit-reopened", "fx-start", "fx-home", "fx-reopen"):
        # Dismiss the optional Android permission dialog without granting it.
        focus=next((x for x in ui.shell("dumpsys","window").splitlines() if "mCurrentFocus" in x),"")
        if "permissioncontroller" in focus and "GrantPermissionsActivity" in focus:
            ui.shell("input","keyevent","KEYCODE_BACK")
            time.sleep(2)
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
    nodes = select(nodes, "Inventory", "inventory")
    nodes = ui.action(nodes, "Analytics", "analytics")
    nodes = ui.action(nodes, "Home", "home")
    if ui.find(nodes, "Actions"):
        nodes = ui.action(nodes, "Actions", "actions")
    nodes = ui.action(nodes, "Stock Out|Sell|Sale|New Sale|Record Sale|Add Sale", "stock-out")
    if ui.find(nodes,"No sales yet") and ui.find(nodes,"Add Sale"):
        icon = next((n for n in nodes if n["label"]=="Add Sale" and n["widget"]=="View"), None)
        if icon:
            nodes=ui.tap(icon, "sale-icon")
            print("Sale screen controls", [n["label"][:56] for n in nodes if n["label"]][:18],flush=True)
    if not ui.find(nodes,r"Product \*") or not ui.find(nodes,"Record Sale"):
        raise RuntimeError("Missing new sale form")
    nodes=ui.action(nodes,r"Product \*","choose-product")
    match=ui.find(nodes,r"Film(?:\s.*)?")
    if not match:
        raise RuntimeError("Missing product in selector")
    nodes=ui.tap(match,"film-out")
    for caption,value in [(r"Quantity \*","4"),(r"Selling Price per Unit \*","295")]:
        label=ui.find(nodes,caption)
        if not label:
            raise RuntimeError("Missing sale field "+caption)
        edit=min((x for x in nodes if x["widget"]=="EditText"),key=lambda x:abs(x["point"][1]-label["point"][1]))
        ui.fill(edit,value)
        nodes=ui.snapshot("sale-preview-"+value)
        if not ui.find(nodes,value):
            raise RuntimeError("Missing typed sale value")
    if not ui.find(nodes,"4") or not ui.find(nodes,"295"):
        raise RuntimeError("Review sale before confirmation")
    nodes=select(nodes,"Record Sale","posted-sale")
    print("Sale journal", [n["label"][:60] for n in nodes if n["label"]][:18],flush=True)
    nodes=select(launch("reopen-sale"),"Products","after-sale")
    if not (ui.find(nodes,"Film") and ui.find(nodes,r"16(\.0+)? .*") and ui.find(nodes,r".*195[.,]00.*")):
        raise RuntimeError("No confirmation of sale quantity and average on reopen")
    print("PASS Inventra: 20 less 4 leaves 16 at 195 after restart",flush=True)


def preview_input(field, value, step):
    # The hardware keyboard can leave mInputShown stale. Back then discards
    # the form, so inspect the actual form and keep the keyboard untouched.
    ui.shell("input", "tap", *field["point"])
    ui.type_slowly(value)
    nodes = ui.snapshot(step)
    if ui.find(nodes, r"Discard[?]"):
        nodes = ui.action(nodes, "No", step+"-resume")
    return nodes


def field(nodes, *ids):
    return next((n for n in nodes if n["enabled"] and n["id"] in ids), None)


def myexpenses_fx(form):
    choice = field(form, "Currency")
    if not choice or not ui.find(form, "US Dollar"):
        return form
    options = ui.tap(choice, "fx-options")
    target = ui.find(options, r"Euro|British Pound|Turkish Lira|Swiss Franc|Ukrainian Hryvnia|Japanese Yen")
    target = target or next((p for p in options if p["id"]=="text1" and p["label"]
                             and p["label"]!="US Dollar" and p["enabled"]), None)
    if not target:
        return ui.back("fx-no-target")
    chosen = ui.tap(target,"fx-chosen")
    print("My Expenses target currency", target["label"], flush=True)
    return chosen


def enter_currency_amounts(form):
    amounts = [p for p in form if p["widget"]=="EditText" and p["id"]=="AmountEditText"]
    if len(amounts)<2:
        return form
    # Match the second amount editor rather than editing rate controls or a note.
    other = sorted(amounts,key=lambda n:n["point"][1])[1]
    if other["label"] not in ("","0","0.00"):
        return form
    values = preview_input(other,"91","fx-amounts")
    debit = next((p for p in values if p["id"]=="AmountEditText" and re.fullmatch(r"0*100([.,]00)?",p["label"])), None)
    credit = next((p for p in values if p["id"]=="AmountEditText" and re.fullmatch(r"0*91([.,]00)?",p["label"])), None)
    rate = next((p for p in values if p["id"]=="ExchangeRateEdit1"), None)
    if not (debit and credit and rate and re.fullmatch(r"0[.,]910*",rate["label"])):
        print("Destination amount not confirmed",flush=True)
        return []
    print("My Expenses two amounts, rate 0.91 confirmed",flush=True)
    return values


def mmex_fx():
    nodes=launch("fx-start")
    if not ui.find(nodes,"Money Manager Ex") or not ui.find(nodes,"Pilot"):
        return
    drawer=ui.find(nodes,"Open")
    if not drawer:
        return
    actions=ui.tap(drawer,"fx-drawer")
    manage=ui.find(actions,"Accounts|Account List|Manage Accounts")
    if not manage and ui.find(actions,"Entities"):
        actions=ui.action(actions,"Entities","fx-entities")
        manage=ui.find(actions,"Accounts|Account List|Manage Accounts")
    if not manage:
        return
    actions=ui.tap(manage,"fx-accounts")
    add=field(actions,"fab") or ui.find(actions,"New account|Add account|Create new account")
    if not add:
        return
    form=ui.tap(add,"fx-new-account")
    name=field(form,"editTextAccountName")
    if not name or not field(form,"textViewSelectCurrency"):
        return
    ui.fill(name,"Other")
    form=ui.snapshot("fx-named")
    currency=field(form,"textViewSelectCurrency")
    if not currency or not ui.find(form,"Other"):
        return
    opts=ui.tap(currency,"fx-choices")
    # Same synthetic counter-currency as My Expenses. Do not fetch a market rate.
    foreign=ui.find(opts,r"Afghan afghani|Australian dollar|Euro|EUR")
    if not foreign:
        return
    form=ui.tap(foreign,"fx-selected")
    if not (ui.find(form,"Other") and ui.find(form,"Save") and ui.find(form,re.escape(foreign["label"]))):
        return
    ui.action(form,"Save","fx-created")
    home=launch("fx-home")
    if not (ui.find(home,"Other") and ui.find(home,"Pilot")):
        return
    ledger=ui.action(home,"Pilot","fx-ledger")
    if not field(ledger,"fab"):
        return
    form=ui.tap(field(ledger,"fab"),"fx-transaction")
    if not field(form,"transferButton"):
        return
    form=ui.tap(field(form,"transferButton"),"fx-transfer")
    if not ui.find(form,"Other"):
        target=field(form,"spinnerAccountTo","spinnerToAccount","textViewAccountTo","textViewToAccount")
        if target:
            options=ui.tap(target,"fx-targets")
            if ui.find(options,"Other"):
                form=ui.action(options,"Other","fx-target")
    if not (ui.find(form,"Other") and ui.find(form,"Pilot")):
        return
    for keys,amount in [(("textViewAmount",),"100"),(("textViewAmountTo","textViewToAmount","textViewDestinationAmount","textViewTransferAmount"),"91")]:
        box=field(form,*keys)
        if not box:
            return
        pad=ui.tap(box,"fx-keypad-"+amount)
        if not all(ui.find(pad,digit) for digit in [*amount,"OK|="]):
            return
        for i,digit in enumerate(amount):
            pad=ui.action(pad,digit,"fx-digit-"+amount+"-"+str(i))
        form=ui.action(pad,"OK|=","fx-preview-"+amount)
    if ui.find(form,r"[$] ?100[.,]00") and ui.find(form,r"[^0-9]*91([.,]00)?[^0-9]*") and ui.find(form,"Save"):
        posted=ui.action(form,"Save","fx-post")
        amounts=[node["label"] for node in posted if node["id"]=="textViewAmount"]
        if sorted(amounts)!=["$ -100.00","$ 500.00"]:
            raise RuntimeError("Unexpected transfer or deposit entries")
        again=launch("fx-reopen")
        totals=[node["label"] for node in again if node["id"]=="textViewItemAccountTotal"]
        if not ("$ 400.00" in totals and any(re.fullmatch(r"[^0-9]+91[.,]00",v) for v in totals)):
            raise RuntimeError("Two closing balances not found")
        print("PASS MMEX: 500 in, single 100 out, 400 USD and 91 foreign units on restart",flush=True)


def create_payee(nodes):
    form = select(nodes, "Payee", "payee-list")
    add = next((p for p in form if p["id"] == "fab" and p["tap"]), None)
    if not add or not ui.find(form, "No payee has been found.*"):
        return
    form = ui.tap(add, "new-payee")
    name = next((p for p in form if p["widget"] == "EditText"), None)
    if not name:
        return
    form = preview_input(name, "PilotShop", "payee-preview")
    save = ui.find(form, "OK|Save|Create")
    if save and ui.find(form, "PilotShop"):
        form = ui.tap(save, "payee-created")
        if not ui.find(form, "New transaction") and ui.find(form, "PilotShop"):
            form = ui.action(form, "PilotShop", "select-new-payee")
        if ui.find(form, "New transaction") and ui.find(form, "PilotShop") and ui.find(form, r"[$] ?500[.,]00"):
            form = ui.action(form, "Save", "deposit-retry")
            if ui.find(form,"Category is required"):
                form = ui.action(form,"OK","category-required")
                form = ui.action(form,"Category","category-list")
                if ui.find(form,"Income|Salary|Other Income"):
                    form = ui.action(form,"Income|Salary|Other Income","category-choice")
                    if ui.find(form,"Salary") and not ui.find(form,"New transaction"):
                        form = ui.action(form,"Salary","income-category")
                    if (ui.find(form, "New transaction") and ui.find(form, "PilotShop")
                            and ui.find(form, r"[$] ?500[.,]00") and not ui.find(form,"Category")):
                        form = ui.action(form,"Save","deposit-posted")
            if not ui.find(form, "New transaction|Attention") and not ui.find(form,"Select Category|Categories"):
                if ui.find(form,"PilotShop") and ui.find(form,"Income:Salary") and ui.find(form,r"[$] ?500[.,]00"):
                    print("MMEX deposit 500 posted with payee and category",flush=True)
                    reopened=launch("deposit-reopened")
                    if ui.find(reopened,"Pilot") and not ui.find(reopened,"PilotShop"):
                        reopened=ui.action(reopened,"Pilot","deposit-account")
                    print("MMEX payee after restart",bool(ui.find(reopened,"PilotShop")),flush=True)
                    print("MMEX 500 after restart",bool(ui.find(reopened,r"[$] ?500[.,]00")),flush=True)
                    mmex_fx()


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
                                            deposit = next((p for p in nodes if p["id"] == "depositButton"), None)
                                            if deposit:
                                                nodes = ui.tap(deposit, "deposit-entry")
                                                amount = next((p for p in nodes if p["id"] == "textViewAmount"), None)
                                                if amount:
                                                    nodes = ui.tap(amount, "deposit-keypad")
                                                    if all(ui.find(nodes, x) for x in ["5", "0", "OK|="]):
                                                        for i, digit in enumerate("500"):
                                                            nodes = ui.action(nodes, digit, "amount-"+str(i))
                                                        nodes = ui.action(nodes, "OK|=", "deposit-preview")
                                                        if ui.find(nodes, r"[$] ?500[.,]00") and ui.find(nodes,"Pilot"):
                                                            nodes = ui.action(nodes, "Save", "deposit-saved")
                                                            if ui.find(nodes, "Payee is required"):
                                                                form = ui.action(nodes, "OK", "payee-required")
                                                                if ui.find(form, "Payee"):
                                                                    create_payee(form)
                                                                return
                                                            if ui.find(nodes, "New transaction|Attention"):
                                                                raise RuntimeError("Deposit not confirmed")
                                                            launch("after-deposit")
                                                            return
                                                    if not ui.find(nodes, "New transaction"):
                                                        nodes = ui.back("return-to-transaction")
                                            transfer = next((p for p in nodes if p["id"] == "transferButton"), None)
                                            if transfer:
                                                ui.tap(transfer, "transfer-entry")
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
                    form = select(options,"Income","income-form")
                    amount = next((p for p in form if p["id"] == "AmountEditText"), None)
                    if amount and ui.find(form, ".*Income"):
                        form = preview_input(amount, "500", "income-preview")
                        if ui.find(form, "500([.,]00)?"):
                            save = next((p for p in form if p["id"] == "fab" and "Save" in p["label"]), None)
                            if save:
                                ui.tap(save, "income-result")
                    nodes = launch("return-to-ledger")
                    if ui.find(nodes,"More options"):
                        quick = max((n for n in nodes if n["label"] == "More options"), key=lambda n: n["point"][1])
                        options = ui.tap(quick,"transfer-options")
                        if ui.find(options,"Transfer"):
                            form = select(options,"Transfer","transfer-form")
                            if ui.find(form, "Transfer transactions require a second.*"):
                                form = ui.action(form, "New account", "add-second")
                                form = myexpenses_fx(form)
                                name = next((p for p in form if p["id"] in ("Label", "AccountName", "Name")
                                             and p["widget"] == "EditText"), None)
                                if name:
                                    form = preview_input(name, "Pilot", "second-preview")
                                    if ui.find(form, "Pilot"):
                                        save = next((p for p in form if p["id"] == "fab" and "Save" in p["label"]), None)
                                        if save:
                                            second = ui.tap(save, "second-ready")
                                            if ui.find(second, "New Transfer|Transfer|New Transaction"):
                                                amount = next((n for n in second if n["id"] == "AmountEditText"), None)
                                                if amount:
                                                    preview = enter_currency_amounts(preview_input(amount, "100", "transfer-preview"))
                                                    save = next((p for p in preview if p["id"]=="fab" and "Save" in p["label"]), None)
                                                    if (save and ui.find(preview,"Budget Book") and ui.find(preview,"Pilot")
                                                            and ui.find(preview,r"100([.,]00)?")):
                                                        ui.tap(save,"transfer-saved")
                                                        reopened=launch("transfer-reopen")
                                                        for value in (500,100,400,91):
                                                            hits=sum(bool(re.search(r"(?<![0-9])"+str(value)+r"(?:[.,]00)?(?![0-9])",n["label"])) for n in reopened)
                                                            print("My Expenses visible amount after restart",value,"matches",hits,flush=True)
                                                        print("Transfer destination visible",bool(ui.find(reopened,".*Pilot.*")),flush=True)
                                                        receiver=ui.action(reopened,"Pilot","transfer-receiver")
                                                        if ui.find(receiver,"Pilot") and ui.find(receiver,".*91[.,]00.*"):
                                                            print("My Expenses receiver 91 after restart",flush=True)


if __name__ == "__main__":
    initial = launch("first-launch")
    (inventory if project == "inventra" else finance)(initial)
