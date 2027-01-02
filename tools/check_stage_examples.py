"""Independently verify the fixed synthetic reports pulled from API 34."""
from decimal import Decimal, ROUND_HALF_UP
from pathlib import Path
import subprocess
import tempfile

import openpyxl


def require(condition, label):
    if not condition:
        raise ValueError(label)


def verify(path, price):
    book = openpyxl.load_workbook(path)
    try:
        journal = book["Журнал работ"]
        cells = list(journal.rows)
        require(tuple(c.value for c in cells[0]) == ("Дата", "Вид работы", "Минуты", "Основание", "Комментарий", "Код записи"), "Time columns")
        require(len(cells) == 3, "Time cutoff")
        times = {row[5].value: row for row in cells[1:]}
        require(set(times) == {"time", "call"}, "Time IDs")
        require(all(row[0].value == "2026-03-05" for row in times.values()), "Work day")
        logged = times["time"]
        require(logged[2].data_type == "n" and logged[2].value == 30, "Minutes must be numeric")
        require(logged[1].value == "Производство" and logged[3].value == "work/b/1", "Work reference")
        call = times["call"]
        require(call[2].value is None and call[3].value == "Заказ 7" and call[4].value == "Время уточнить", "Missing duration")
        sections = {}
        for name in ("Этапы производства", "Состав затрат этапа", "Выпуск", "В том числе потери сырья"):
            ws = book[name]
            require(list(ws.values)[0] == ("Дата", "Статья", "Сумма, ₽", "Документ"), name)
            rows = []
            for cells in list(ws.rows)[1:]:
                day, title, cost, key = cells
                require(day.value == "2026-03-05" and key.value == "mix", "Stage reference")
                require(cost.data_type == "n" and cost.value is not None, "Numeric amount")
                require(title.data_type == "s", "Description is text")
                rows.append((title.value, Decimal(str(cost.value))))
            sections[name] = rows
        require(not any(c.data_type == "f" for ws in book for row in ws for c in row), "Unexpected formula")
        summary = sections["Этапы производства"]
        costs = sections["Состав затрат этапа"]
        items = sections["Выпуск"]
        losses = sections["В том числе потери сырья"]
        included = (price / 3).quantize(Decimal("0.01"), rounding=ROUND_HALF_UP)
        require(len(losses) == 1 and losses[0][1] == included, "Included waste amount")
        require("1 м из 3 м" in losses[0][0] and "уже включено" in losses[0][0], "Loss basis")
        total = price + Decimal("3.50")
        require(len(summary)==1 and "30 мин" in summary[0][0] and summary[0][1]==total, "Time or total")
        require(len(costs)==4 and sum(v for _, v in costs)==total, "Components")
        require(any("Только для выпуска № 2" in k and v==2 for k, v in costs), "Direct material")
        require(len(items)==2 and sum(v for _, v in items)==total, "Output value")
        for marker, amount in (("№ 1", price/2+1), ("№ 2", price/2+Decimal("2.50"))):
            require([v for k, v in items if marker in k]==[amount], "Distribution")
        if price == 60:
            require("Изменение запасов" not in book, "Baseline should not compare itself")
        else:
            changes = list(book["Изменение запасов"].values)[1:]
            gap = Decimal(60) - price
            expected = {"material": gap, "label": 0, "short": -gap/2, "long": -gap/2}
            require(len(changes) == len(expected), "Inventory comparison rows")
            for key, value in expected.items():
                matches = [(title, amount) for day, title, amount, ref in changes
                           if ref == f"Товар {key} · склад s" and day == "2026-03-05"]
                require(len(matches) == 1 and "По экземпляру" in matches[0][0], "Source of inventory delta")
                require(Decimal(str(matches[0][1])) == value, "Incorrect stock change")
            require(sum(Decimal(str(row[2])) for row in changes) == 0, "Net stock change")
            sections["Изменение запасов"] = changes
        return sections
    finally:
        book.close()


def verify_balances(path):
    # Independently derive open amounts from the fixture's original payments.
    agreed = Decimal("95.20")
    buyer_due = Decimal("806.05") + agreed - Decimal("200")
    carrier = Decimal("415.75")
    carrier_paid = Decimal("105.30")
    later_prepaid = Decimal("123.40")
    buyer_advance = Decimal("313.50") - Decimal("200")
    freight_due = Decimal("84.75")
    supplier_advance = Decimal("705.40") - Decimal("500")
    book = openpyxl.load_workbook(path)
    try:
        checked = {}
        def section(name, expected):
            ws = book[name]
            cells = list(ws.rows)
            require(tuple(c.value for c in cells[0]) == ("Дата", "Статья", "Сумма, ₽", "Документ"), name)
            require(len(cells) == len(expected) + 1, "Wrong row count " + name)
            checked[name] = []
            for (day, title, amount, key), (date, value, ref) in zip(cells[1:], expected):
                require(day.value == date and title.data_type == "s" and title.value, name + " date or title")
                require(amount.data_type == "n" and Decimal(str(amount.value)) == value, name + " amount")
                if ref is not None:
                    require(key.data_type == "s" and key.value, name + " missing document")
                    if ref:
                        require(key.value == ref, name + " document")
                checked[name].append((date, title.value, value, key.value or ""))
        end = "2026-03-31"
        # The March 3 payment of 330 is split. An April payment is outside
        # this snapshot. Never offset the excess or the advance against debt.
        debt = Decimal("300") - Decimal("100")
        excess = (Decimal("330") - Decimal("100")) - Decimal("200")
        early = Decimal("45.70")
        private = Decimal("90") - Decimal("12.50")
        zero = Decimal(0)
        totals = [debt, debt, zero, zero, excess, early, private, zero, private, zero, zero, zero]
        section("Налоги на дату", [(end, value, None) for value in totals])
        labels = ("К оплате", "В том числе просрочено", "В том числе срок в этот день",
                  "В том числе срок позже", "Переплата", "Уплачено до конца периода и срока")
        require([r[1] for r in checked["Налоги на дату"]] ==
                [p + " · " + label for p in ("ИП", "Личные") for label in labels], "Tax profiles and status")
        section("Остатки по налогам", [(end, debt, "tax-a"), (end, excess, "tax-b"),
                                      (end, early, "tax-c"), (end, private, "tax-l")])
        require(checked["Остатки по налогам"][-1][1].startswith("Личные · "), "Private tax")
        section("Покупатели на дату", [(end, buyer_due, None), (end, buyer_advance, None)])
        section("Закупки на дату", [(end, freight_due, None), (end, supplier_advance, None)])
        section("Доставка до склада на дату", [(end, n, None) for n in (freight_due, zero, freight_due, zero)])
        section("Доставка по накладным", [("2026-03-03", freight_due, "stock")])
        section("Доставка по строкам", [("2026-03-03", freight_due, "stock")])
        require("84,75 ₽/кг" in checked["Доставка по накладным"][0][1], "Inbound rate per kilogram")
        landed = (Decimal("500") + freight_due) / Decimal("1")
        require(str(landed).replace(".", ",") + " ₽/кг" in checked["Доставка по строкам"][0][1], "Landed cost")
        require("Зачтено до склада" not in book.sheetnames, "April freight payment leaked into March")
        section("Долги покупателей на дату", [("2026-03-03", buyer_due, "visit")])
        section("Авансы покупателей на дату", [("2026-02-10", buyer_advance, "")])
        section("Долги по закупкам на дату", [("2026-03-03", freight_due, "stock")])
        section("Предоплаты по закупкам на дату", [("2026-02-10", supplier_advance, "")])
        # The selected day contains no deliveries or receipts. The three summaries
        # must still include the earlier customer balances, without netting.
        for group, label in (("Клиент", "Клиент"), ("Город", "Без города"), ("Канал", "Без канала")):
            name = "Сводка · " + group
            section(name, [(end, Decimal(0), None)] * 3 + [(end, buyer_due, None), (end, buyer_advance, None)])
            captions = ("Передано за период", "Поступило с авансами", "Признанная выручка",
                        "Осталось по сделкам на дату", "Свободные авансы на дату")
            require([r[1] for r in checked[name]] == [label + " · " + title for title in captions], name + " titles")
        outgoing = [
            ("Стоимость отправок ИП", carrier, "2026-03-03", "visit"),
            ("Зачтено перевозчикам", carrier_paid, "2026-03-06", ""),
            ("Осталось перевозчикам", carrier - carrier_paid, "2026-03-03", "visit"),
            ("Предоплата будущих отправок", later_prepaid, "2026-02-10", ""),
            ("Возмещение по договорённости", agreed, "2026-03-03", "visit"),
            ("Затраты ИП на отправки", carrier - agreed, "2026-03-03", "visit"),
        ]
        section("Отправки на дату", [(end, amount, None) for _, amount, _, _ in outgoing])
        for i, (title, amount, day, key) in enumerate(outgoing):
            require(checked["Отправки на дату"][i][1] == title, "Freight label")
            section(title, [(day, amount, key)])
        require(checked["Зачтено перевозчикам"][0][3] != checked["Предоплата будущих отправок"][0][3],
                "Carrier payment must not be counted twice")
        require("Доставка" in checked["Долги по закупкам на дату"][0][1], "Wrong payable role")
        require(checked["Авансы покупателей на дату"][0][3] != checked["Предоплаты по закупкам на дату"][0][3],
                "Two different advance documents required")
        require(not any(c.data_type == "f" for ws in book for row in ws for c in row), "Unexpected formula")
        return checked
    finally:
        book.close()


def verify_cards(path, allow_legacy=False):
    book = openpyxl.load_workbook(path)
    try:
        rows = list(book["Кредитные карты на дату"].rows)
        require(tuple(c.value for c in rows[0]) == ("Дата", "Показатель", "Сумма", "Валюта",
                "Карта", "Конец периода", "Срок", "Код счёта"), "Card columns")
        require(len(rows) == 13, "Expected seven RUB and five USD metrics")
        expected = {
            "c": ("RUB", "Карта", ["900", "350", "0", "250", "900", "0", "0"],
                  [None] + ["2024-02-01"] * 3 + ["2024-02-20"] * 3),
            "usd": ("USD", "Долларовая", ["0", "12.25", "12.25", None, None], [None] * 5),
        }
        checked = {}
        for account, (currency, name, amounts, deadlines) in expected.items():
            lines = [r for r in rows[1:] if r[7].value == account]
            require(len(lines) == len(amounts), "Wrong account or row count")
            labels = ["Зачислено"]
            for title in ("Обязательный платёж", "Для льготы"):
                labels.extend([title + " · по выписке", title + " · осталось на дату"])
                if account == "c":
                    labels.append(title + " · недоставало в срок")
            for line, value, due, label in zip(lines, amounts, deadlines, labels):
                d, metric, amount, cur, card, end, date, key = line
                require((d.value, metric.value, cur.value, card.value, end.value, date.value) ==
                        ("2024-02-20", label, currency, name, "2024-01-31", due), "Wrong card metric")
                if value is None:
                    require(amount.value is None, "Unknown amount turned into a number")
                else:
                    require(amount.data_type == "n" and Decimal(str(amount.value)) == Decimal(value),
                            "Wrong credit or gap")
                checked[(account, label)] = amount.value
        days = "Зачисления по выпискам"
        if days not in book.sheetnames and allow_legacy:
            print("SKIP daily card credits absent in legacy desktop sample")
            return checked
        daily = list(book[days].rows)
        require(len(daily) == 3 and tuple(c.value for c in daily[0]) ==
                ("Дата", "Показатель", "Сумма", "Валюта", "Карта", "Конец периода", "С начала выписки",
                 "Код счёта", "Обязательный платёж", "Сумма для льготы"), "Daily credits layout")
        for row, date, amount, total, mandatory, grace in (
                (daily[1], "2024-02-01", 100, 100, None, None),
                (daily[2], "2024-02-20", 800, 900, "Сумма набрана 20.02.2024 · позже срока на 19 дн.",
                 "Сумма набрана 20.02.2024 · в день срока")):
            values = tuple(c.value for c in row)
            require(values == (date, "Зачислено за день", amount, "RUB", "Карта", "2024-01-31",
                               total, "c", mandatory, grace), "Daily credit timing or total")
            require(row[2].data_type == row[6].data_type == "n", "Daily credits must remain numeric")
            checked[("day", date)] = values
        pending = "Переводы без выписки"
        if allow_legacy and pending not in book.sheetnames:
            print("SKIP unassigned card credits absent in legacy desktop sample")
        else:
            credits = list(book[pending].rows)
            require(len(credits) == 2 and len(credits[0]) == 14, "Wrong count of unassigned credits")
            row = credits[1]
            values = tuple(cell.value for cell in row)
            require(values[:8] == ("2024-02-18", "Вне выписок", 46.25, "RUB", "Карта", "Счёт", 1.75, "RUB"),
                    "Wrong card credit or fee")
            require(values[8] and values[9:] == ("1", "2024-01-01", "c", "source", "2024-02-20"),
                    "Wrong card credit window")
            require(row[2].data_type == row[6].data_type == "n", "Unassigned credits must remain numeric")
            checked[("pending", values[0])] = values
        schedule, payments = "График кредитов", "Платежи по кредитам"
        if allow_legacy and not {schedule, payments}.intersection(book.sheetnames):
            print("SKIP loan reports absent in legacy desktop sample")
            return checked
        planned = list(book[schedule].rows)
        require(len(planned) == 3 and len(planned[0]) == 15, "Expected two loan dates")
        for row, state, due, principal, interest, paid, fees, gap in (
                (planned[1], "Просрочено", "2024-02-10", 1500, 50, 1000, 30, 900),
                (planned[2], "Будущий срок", "2024-03-31", 500, 10, 0, 0, None)):
            values = tuple(c.value for c in row)
            require(values == ("2024-02-20", state, 500, "RUB", "Учебный кредит", due,
                               principal, interest, paid, fees, gap, None, 0, "1", "loan"), "Loan cutoff values")
            for i in (2, 6, 7, 8, 9, 10, 12):
                require(values[i] is None or row[i].data_type == "n", "Loan amount changed to text")
            checked[("schedule", due)] = values
        transfers = list(book[payments].rows)
        require(len(transfers) == 3 and len(transfers[0]) == 11, "Future payment or missing instalment")
        for row, date, principal, fee in ((transfers[1], "2024-02-10", 600, 20),
                                          (transfers[2], "2024-02-15", 400, 10)):
            values = tuple(c.value for c in row)
            require(values[:7] == (date, "Погашение", principal, "RUB", "Учебный кредит", "2024-02-10", fee)
                    and values[7] and values[8:] == ("1", "1", "loan"), "Wrong loan transfer or link")
            require(row[2].data_type == row[6].data_type == "n", "Loan payments must remain numeric")
            checked[("repayment", date)] = values
        require(transfers[1][7].value != transfers[2][7].value, "Duplicate loan payment")
        outside = "Переводы вне графика"
        if allow_legacy and outside not in book.sheetnames:
            print("SKIP unlinked transfers absent in legacy desktop sample")
        else:
            unlinked = list(book[outside].rows)
            require(len(unlinked) == 2 and len(unlinked[0]) == 14, "Unexpected unlinked transfers")
            row = unlinked[1]
            values = tuple(cell.value for cell in row)
            require(values[:8] == ("2024-02-19", "Без привязки", 125.25, "RUB", "Учебный кредит",
                                   "Погашения", 2.75, "RUB"), "Wrong unlinked amount or fee")
            require(values[8] and values[8] not in (transfers[1][7].value, transfers[2][7].value) and
                    values[9:] == ("1", "1", "loan", "bank", "2024-02-20"), "Wrong loan or duplicate credit")
            require(row[2].data_type == row[6].data_type == "n", "Unlinked amounts must remain numeric")
            checked[("unlinked", values[0])] = values
        interest = "Проценты по периодам"
        if allow_legacy and interest not in book.sheetnames:
            print("SKIP savings schedule absent in legacy desktop sample")
            return checked
        savings = list(book[interest].rows)
        require(len(savings) == 4 and len(savings[0]) == 16, "Expected three interest periods")
        for row, status, start, end, plan, actual in (
                (savings[1], "Зачислено", "2024-01-30", "2024-01-31", 20, 19.8),
                (savings[2], "Без подтверждения", "2024-02-01", "2024-02-18", 180, None),
                (savings[3], "Будущий период", "2024-02-19", "2024-02-22", 40, None)):
            values = tuple(c.value for c in row)
            require(values[:8] == ("2024-02-20", status, actual, "RUB", "Накопления", start, end, plan)
                    and values[10] == plan and values[13:] == ("1", "savings", "Накопительный"),
                    "Savings forecast, period, status or actual changed")
            if actual is None:
                require(values[8:10] == values[11:13] == (None, None), "Unconfirmed credit exposed")
            else:
                require(values[8:10] == (-0.2, "2024-02-01") and values[11] and values[12] == "1",
                        "Wrong interest difference, date or journal link")
            for i in (2, 7, 8, 10):
                require(values[i] is None or row[i].data_type == "n", "Interest converted to text")
            checked[("interest", end)] = values
        return checked
    finally:
        book.close()


def verify_materials(paths):
    labels = ("Сырьё на начало периода", "Списано сырья за период", "Закрыто по стоимости сырья",
              "Сырьё до закрытия этапа", "Прямые затраты по потерям", "Влияние потерь на прибыль")
    expected = ((0, 50, 0, 50), (50, 0, 50, 0, 7, -57))
    verified = []
    moves = set()
    for index, path in enumerate(paths):
        book = openpyxl.load_workbook(path)
        try:
            def material_rows(name):
                header, *rows = book[name].rows
                require(tuple(c.value for c in header) == ("Дата", "Статья", "Сумма, ₽", "Документ"), name)
                require(not any(c.data_type == "f" for row in rows for c in row), "Unexpected material formula")
                return rows

            comparison = "Сравнение дат потерь"
            moved = "Потери с разными датами"
            if index == 0:
                require(not {comparison, moved}.intersection(book.sheetnames), "Future loss comparison in March")
            else:
                timing = material_rows(comparison)
                require([(r[0].value, r[2].value) for r in timing] ==
                        [("2026-04-30", -57), ("2026-04-30", 0)], "Loss date comparison")
                require("по подтверждению" in timing[0][1].value and "по списанию" in timing[1][1].value,
                        "Loss comparison labels")
                detail, = material_rows(moved)
                require((detail[0].value, detail[2].value, detail[3].value) == ("2026-04-04", -57, "zero")
                        and "31.03.2026" in detail[1].value and "до периода" in detail[1].value,
                        "Link to earlier issue")
            totals = material_rows("Сверка сырья без выпуска")
            require(len(totals) == len(expected[index]), "Wrong number of material totals")
            last = ("2026-03-31", "2026-04-30")[index]
            for pos, row in enumerate(totals):
                require(row[0].value == last and row[1].value == labels[pos], "Wrong date or stage metric")
                require(row[2].data_type == "n" and row[2].value == expected[index][pos], "Wrong carry or loss")
                # An aggregate has no document. Calc may discard the empty string cell.
                require(row[3].value in (None, ""), "Unexpected document on a material total")
            print(path.name, "aggregate document types", sorted({type(row[3].value).__name__ for row in totals}))
            details = material_rows("Строки сверки сырья")
            require(len(details) == (2, 4)[index], "Unexpected material detail count")
            for pos, row in enumerate(details):
                require(row[2].data_type == "n" and row[3].value == "zero", "Wrong cost type or stage")
                require(row[1].data_type == "s", "Material label must be text")
                prefix, marker, movement = row[1].value.rpartition(" · движение ")
                if pos < 2:
                    require(marker and prefix and movement.strip(), "Missing issue on a material line")
                    moves.add(movement)
                else:
                    require(not marker, "Unexpected issue on a stage charge")
            require([r[2].value for r in details] == ([50, 50], [50, 50, 7, -57])[index], "Breakdown differs")
            require([r[0].value for r in details] == (["2026-03-31"] * 2,
                    ["2026-03-31"] + ["2026-04-04"] * 3)[index], "Wrong recognition date")
            if not index:
                require("Этапы производства" not in book.sheetnames, "Future stage in March")
                require(not any("Причина из будущего" in str(c.value) for ws in book for row in ws for c in row),
                        "Future reason in March")
            require(("Сырьё до закрытия этапа" in book.sheetnames) == (index == 0), "Wrong open stock")
            stock = []
            if index == 0:
                for name, day, cost, ref in (("Поступления запасов", "2026-03-29", 100, "in"),
                                             ("Выбытия запасов", "2026-03-31", -50, "zero")):
                    row, = material_rows(name)
                    require(row[0].value == day and row[3].value == ref, "Stock source date or document")
                    require(row[2].data_type == "n" and row[2].value == cost, "Signed stock movement")
                    prefix, marker, key = row[1].value.rpartition(" · движение ")
                    require(prefix and marker and key.strip(), "Missing stock source")
                    if cost < 0:
                        require(key in moves, "Production and warehouse disagree on the issue")
                    stock.append(tuple(c.value for c in row))
            else:
                require(not {"Поступления запасов", "Выбытия запасов"}.intersection(book.sheetnames),
                        "Confirmation must not post the stock movement again")
            # Compare all nonempty summary fields and all four detail fields verbatim.
            verified.append(tuple(tuple(c.value for c in row[:3]) for row in totals) +
                            tuple(tuple(c.value for c in row) for row in details) + tuple(stock))
        finally:
            book.close()
    require(len(moves) == 1 and all(moves), "Original movement reference lost")
    return verified


def verify_trial(path, allow_legacy=False):
    book = openpyxl.load_workbook(path)
    try:
        accounts = path.name == "trial-accounts.xlsx"
        tail = ["Счета", "Займы"] if accounts else ["Наличие", "Рулоны"]
        history = ["Выпуск по месяцам", "Выпуск по строкам", "Изделия по размерам", "Выпуск неизвестен"]
        if not accounts and (not allow_legacy or any(name in book.sheetnames for name in history)):
            tail += history
            if not allow_legacy or "Расход по размерам" in book.sheetnames:
                tail.append("Расход по размерам")
        require(book.sheetnames == ["Описание", "Итоги", "До переноса", "После переноса", "Изменения"] + tail,
                "Unexpected trial sheets")
        require(book["Описание"]["A1"].value == "Отчёт", "Expected report, not backup")
        result = {}
        for sheet in book:
            rows = []
            for row in sheet:
                require(all(cell.data_type not in ("f", "e") for cell in row), "Active formula or error")
                rows.append(tuple(cell.value for cell in row))
            result[sheet.title] = rows
        summary = dict(result["Итоги"][1:])
        require(summary["Дата среза"] == "2026-12-30", "Trial cutoff")
        if accounts:
            require(summary["Источник"] == "FinancePM", "Trial source")
            require(result["Счета"][1:] == [("11", "Дом", "RUB", 9700, 9699.75, -0.25, "Расхождение")],
                    "Trial account ID, balance or difference")
            debts = {row[0]: row[1:] for row in result["Займы"][1:]}
            require(debts == {"loan-out": ("Вам должны", 300, 300, "Совпало"),
                              "loan-in": ("Закрыт", 0, "—", "Без сверки")}, "Trial debt values or status")
            require(summary["Без сверки"] == "1" and summary["Расхождения и устаревшие значения"] == "1",
                    "Trial control totals")
        else:
            require(summary["Источник"] == "Блокнот", "Notebook source")
            if not allow_legacy or "Рулонов с известным метражом" in summary:
                require(summary["Рулонов с известным метражом"] == "2" and summary["Сверено по метражу"] == "0"
                        and summary["Обязательная сверка метража"] == "Нет", "Weight-only length coverage")
            require(len(result["Наличие"]) == 2 and result["Наличие"][1][-1] == "Совпало только по весу",
                    "Length was not independently checked")
            on_hand = result["Наличие"]
            if allow_legacy and len(on_hand[0]) == 5:
                print("SKIP sale price absent in legacy desktop sample")
            else:
                require(on_hand[0] == ("Строка", "Позиция", "В пробе", "Введено", "Цена продажи, ₽",
                                        "Единица цены", "Проверка"), "Stock verification columns")
                require(on_hand[1][3:6] == ("4;4;3,25", 300, "кг") and book["Наличие"]["E2"].data_type == "n",
                        "Sale price, unit or physical count changed")
            rolls = result["Рулоны"][1:]
            require(len(rolls) == 3 and {r[1] for r in rolls} == {"1", "2", "3"}, "Individual rolls")
            require({r[2:] for r in rolls} == {(4, 190), (4, 185.5), (3.25, "—")}, "Weight and length pairs")
            if history[0] in result:
                sizes = "Расход по размерам"
                dims = ()
                if sizes in result:
                    dims = (13, 45)
                    require(result[sizes][0] == ("Месяц", "Ширина, см", "Толщина, мкм", "Всего, кг",
                            "С выпуском, кг", "Без данных о выпуске, кг", "Рулонов без выпуска в записи",
                            "Выпуск, шт", "Без припусков, м"), "Film usage columns")
                    require(result[sizes][1:] == [("2025-12", 13, 45, 2.75, 2.75, 0, 0, 20, 5.4),
                                                  ("2026-01", 13, 45, 1.5, 1, 0.5, 2, 10, 2.5)],
                            "Known output and unallocated mass by month and film size")
                    for row in list(book[sizes].rows)[1:]:
                        require(all(c.data_type == "n" for c in row[1:]), "Film measures must be numeric")
                    for title in history[1:]:
                        require(result[title][0][-2:] == ("Ширина, см", "Толщина, мкм"), "Missing film size")
                        for row in list(book[title].rows)[1:]:
                            require(all(c.data_type == "n" for c in row[-2:]), "Film dimensions must be numeric")
                else:
                    print("SKIP film dimensions absent in legacy desktop sample")
                require(result[history[0]][1:] == [("2025-12", 1, 2.75, 20, 5.4), ("2026-01", 1, 1, 10, 2.5)],
                        "Output month, consumption, count or length")
                require(result[history[1]][1:] == [("2025-12-31", "4", 2.75, 20, 5.4) + dims,
                                                   ("2026-01-01", "6", 1, 10, 2.5) + dims], "Input duplicated or cutoff ignored")
                require(result[history[2]][1:] == [("2025-12-31", "4", 25, 12, 3) + dims,
                                                   ("2025-12-31", "4", 30, 8, 2.4) + dims,
                                                   ("2026-01-01", "6", 25, 10, 2.5) + dims], "Output sizes or units")
                require(result[history[3]][1:] == [("2026-01-01", "7", "1", 0.25) + dims,
                                                   ("2026-01-01", "7", "2", 0.25) + dims], "Missing output must stay separate")
            else:
                print("SKIP historical output sheets in legacy desktop sample")
        return result
    finally:
        book.close()


def verify_profit(path):
    book = openpyxl.load_workbook(path)
    try:
        require(book.sheetnames == ["Описание", "Итоги", "Статьи", "По документам"], "Profit sheets")
        data = {}
        for sheet in book:
            lines = []
            for row in sheet:
                require(not any(c.data_type in ("f", "e") for c in row), "Formula or error in profit report")
                lines.append(tuple(None if c.value == "" else c.value for c in row))
            data[sheet.title] = lines
        expected = {"Итоги": [2700, 2200, 1843, 1693, 1743],
                    "Статьи": [2500, 200, 0, -400, -100, -300, -57, -150, 50],
                    "По документам": [2500, 200, -400, -100, -300, -57, -150, 50]}
        for name, values in expected.items():
            rows = data[name]
            require(rows[0] == ("Дата", "Статья", "Сумма, ₽", "Документ"), "Profit columns " + name)
            require([row[2] for row in rows[2 if name == "Итоги" else 1:]] == values, "Amounts " + name)
        details = data["По документам"][1:]
        require(all(row[3] == "service" and row[0] == "2026-04-30" for row in details[:4]),
                "Service must be recognized on final payment")
        require(details[5][0] == "2026-04-04" and "Полные потери" in details[5][1], "Loss confirmation")
        require("Описание визита" not in str(data), "Unnecessary service notes")
        require(sum(row[2] for row in details[:-1]) == 1693 and sum(row[2] for row in details) == 1743,
                "Net profit and personal income")
        return data
    finally:
        book.close()


def verify_revenue(path):
    book = openpyxl.load_workbook(path)
    try:
        require(book.sheetnames == ["Описание", "Итоги", "Платежи периода", "Вне выручки",
                                    "Из прежних оплат", "Признанные сделки", "Доли по сделкам"],
                "Unexpected revenue workbook structure")
        data = {}
        for sheet in book:
            lines = []
            for row in sheet:
                require(not any(c.data_type in ("f", "e") for c in row), "Formula or error in revenue report")
                lines.append(tuple(None if c.value == "" else c.value for c in row))
            data[sheet.title] = lines
        expected = {"Итоги": [750, 50, 200, 900, 900], "Платежи периода": [750], "Вне выручки": [50],
                    "Из прежних оплат": [200], "Признанные сделки": [900], "Доли по сделкам": [200, 700]}
        for name, values in expected.items():
            rows = data[name]
            require(rows[0] == ("Дата", "Статья", "Сумма, ₽", "Документ"), "Revenue columns " + name)
            require([row[2] for row in rows[2 if name == "Итоги" else 1:]] == values, "Amounts " + name)
        earlier = data["Из прежних оплат"][1][3]
        current = data["Платежи периода"][1][3]
        require(earlier and current and current != earlier and data["Вне выручки"][1][3] == current,
                "Payment references")
        require(data["Признанные сделки"][1] == ("2024-02-04", "Первый клиент", 900, "sale-one"),
                "Recognition date and deal")
        shares = data["Доли по сделкам"][1:]
        require([(row[0], row[3]) for row in shares] == [("2024-01-10", earlier), ("2024-02-04", current)]
                and all("sale-one" in row[1] for row in shares), "Receipt-to-deal allocation")
        require(all(token not in str(data) for token in ("Второй клиент", "Служебная заметка", "456.78",
                                                       "456,78", "307.25", "307,25")), "Unrelated details")
        return data
    finally:
        book.close()


def verify_stock(path):
    book = openpyxl.load_workbook(path)
    try:
        require(all(c.data_type not in ("f", "e") for sheet in book for row in sheet for c in row),
                "Unexpected stock formula or error")
        data = {sheet.title: [tuple(None if c.value == "" else c.value for c in row)
                              for row in sheet] for sheet in book}
        require("Другой склад" not in str(data), "Stock site filter")
        rows = data["Экземпляры и партии"][1:]
        require(len(rows) == 2 and len({row[4] for row in rows}) == 2, "Physical roll IDs")
        lengths = {row[2]: row[5:7] for row in rows}
        require(lengths == {2.5: (None, 50), 4: (80, None)}, "Estimated vs measured length")
        for row in rows:
            require(row[0] == "2026-03-31" and "Плёнка" in row[1] and "Цех" in row[1], "Stock date and site")
            require(row[3] == "кг" and isinstance(row[4], str) and row[4], "Stock unit and ID")
            require(isinstance(row[7], (float, int)) and Decimal(str(row[7])) == Decimal("0.000295")
                    and row[8:] == ("мг", "2026-02-28", 4), "Price, unit and initial receipt")
        amount = sum(Decimal(str(r[2])) * 1000000 * Decimal(str(r[7])) for r in rows)
        require(amount == Decimal("1917.50") and book["Итоги"]["C3"].value == 650,
                "Catalog price and remaining cost")
        return data
    finally:
        book.close()


def main(folder, excel=None):
    books = [folder / f"stage-{i}.xlsx" for i in range(3)]
    prices = [Decimal(60), Decimal(40), Decimal(20)]
    original = [verify(path, price) for path, price in zip(books, prices)]
    cutoff = folder / "balances.xlsx"
    verified = verify_balances(cutoff)
    cards = folder / "cards.xlsx"
    statements = verify_cards(cards, allow_legacy=excel is not None)
    materials = [folder / f"materials-{month}.xlsx" for month in ("march", "april")]
    carried = verify_materials(materials)
    trials = [folder / name for name in ("trial-accounts.xlsx", "trial-rolls.xlsx")]
    # Desktop users may still have the original seven-book sample bundle.
    if excel is not None and not any(path.exists() for path in trials):
        trials = []
        print("SKIP trial workbooks absent in legacy desktop sample bundle")
    stocks = [folder / "stock.xlsx"]
    if excel is not None and not stocks[0].exists():
        stocks = []
        print("SKIP stock workbook absent in legacy desktop sample bundle")
    stock = verify_stock(stocks[0]) if stocks else None
    profits = [folder / "profit.xlsx"]
    if excel is not None and not profits[0].exists():
        profits = []
        print("SKIP profit workbook absent in legacy desktop sample bundle")
    profit = verify_profit(profits[0]) if profits else None
    sales = [folder / "revenue.xlsx"]
    if excel is not None and not sales[0].exists():
        sales = []
        print("SKIP revenue workbook absent in legacy desktop sample bundle")
    revenue = verify_revenue(sales[0]) if sales else None
    checked = {path.name: verify_trial(path, allow_legacy=excel is not None) for path in trials}
    with tempfile.TemporaryDirectory() as work:
        root = Path(work)
        result = excel or root / "calc"
        if excel is None:
            result.mkdir()
            subprocess.run(["soffice", "-env:UserInstallation=" + (root / "profile").as_uri(),
                            "--headless", "--norestore", "--nodefault", "--convert-to", "xlsx",
                            "--outdir", result, *books, cutoff, cards, *materials, *trials, *sales, *profits, *stocks], timeout=120, check=True)
        else:
            require(not result.samefile(folder), "Use the directory of Excel copies")
        editor = "Excel" if excel else "Calc"
        if stocks:
            require(verify_stock(result / stocks[0].name) == stock, f"{editor} changed stock workbook")
            print(f"PASS Android XLSX and {editor} stock.xlsx 6.5 kg, two IDs, price per mg, 650 RUB")
        if profits:
            require(verify_profit(result / profits[0].name) == profit, f"{editor} changed profit workbook")
            print(f"PASS Android XLSX and {editor} profit.xlsx gross 2200 before 1843 net 1693 personal 1743")
        if sales:
            require(verify_revenue(result / sales[0].name) == revenue, f"{editor} changed revenue workbook")
            print(f"PASS Android XLSX and {editor} revenue.xlsx earlier 200 received 750 outside 50 recognized 900")
        for name, before in checked.items():
            require(verify_trial(result / name, allow_legacy=excel is not None) == before, f"{editor} changed {name}")
            print(f"PASS Android XLSX and {editor} {name} all cells and numeric controls")
        if "Расход по размерам" in checked.get("trial-rolls.xlsx", {}):
            print(f"PASS Android XLSX and {editor} film 13 cm 45 microns, 1 kg known plus 2 x 0.25 kg without output")
        if ("day", "2024-02-20") in statements:
            print(f"PASS Android XLSX and {editor} daily card credits 100 + 800, both thresholds, 19 days")
        if "trial-rolls.xlsx" in checked and "Цена продажи, ₽" in checked["trial-rolls.xlsx"]["Наличие"][0]:
            print(f"PASS Android XLSX and {editor} notebook sale price 300 RUB per kg and independent count")
        converted = verify_materials([result / p.name for p in materials])
        for i, (before, after) in enumerate(zip(carried, converted)):
            for j, (left, right) in enumerate(zip(before, after)):
                for col, (x, y) in enumerate(zip(left, right)):
                    require(x == y, f"{editor} changed {materials[i].name} row {j} column {col}: {x!r} -> {y!r}")
        require(converted == carried, f"{editor} changed material table dimensions")
        print(f"PASS Android XLSX and {editor} materials: March 50 pending, April -57 profit, one issue, stock +100 -50 once")
        require(verify_cards(result / cards.name, allow_legacy=excel is not None) == statements, f"{editor} changed card statements")
        if ("interest", "2024-01-31") in statements:
            print(f"PASS Android XLSX and {editor} interest 20 planned 19.80 received -0.20 variance 180 pending 40 future")
        if ("schedule", "2024-02-10") in statements:
            if ("unlinked", "2024-02-19") in statements:
                print(f"PASS Android XLSX and {editor} unlinked loan credit 125.25 fee 2.75 future excluded")
            print(f"PASS Android XLSX and {editor} loan schedule 900 gap, 500 remaining, 30 charges, 2 of 3 payments")
        if ("pending", "2024-02-18") in statements:
            print(f"PASS Android XLSX and {editor} unassigned card credit 46.25 fee 1.75 future excluded")
        print(f"PASS Android XLSX and {editor} cards.xlsx 12 metrics, RUB, USD, missing amounts, deadlines and gaps")
        require(verify_balances(result / cutoff.name) == verified, f"{editor} changed balances or document links")
        sections = len(verified)
        rows = sum(len(entries) for entries in verified.values())
        require((sections, rows) == (21, 57), "Unexpected closing fixture coverage")
        print(f"PASS Android XLSX and {editor} balances.xlsx {sections} sections, {rows} rows, dates, amounts and references")
        for i, path in enumerate(books):
            require(verify(result / path.name, prices[i]) == original[i], f"{editor} changed export")
            print(f"PASS Android XLSX and {editor}", path.name, prices[i] + Decimal("3.50"),
                  "included waste", original[i]["В том числе потери сырья"][0][1], "work minutes 30 and blank")


if __name__ == "__main__":
    import argparse
    parser = argparse.ArgumentParser()
    parser.add_argument("folder", type=Path)
    parser.add_argument("--excel", type=Path, help="Compare books saved by verify_excel_windows.ps1")
    args = parser.parse_args()
    main(args.folder, args.excel)
