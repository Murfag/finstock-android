"""Generate the exchange contract from Room. Optionally compare local synthetic 17.1 workbooks."""
import argparse
import json
from pathlib import Path
from datetime import date

HERE = Path(__file__).resolve().parent
SCHEMA = 'app/schemas/io.finstock.pilot.PilotDb/17.json'
VERSION = "FinStock-17.1"


def contract():
    database = json.loads((HERE.parents[1] / SCHEMA).read_text(encoding="utf-8"))["database"]
    entities = sorted(database["entities"], key=lambda e: e["tableName"])
    if database["version"] != 17 or len(entities) != 52:
        raise ValueError("Check schema version")
    return entities


def describe(entities):
    fields = sum(len(e["fields"]) for e in entities)
    links = sum(len(e["foreignKeys"]) for e in entities)
    lines = [
        "# Полная книга " + VERSION,
        "",
        f"В [схеме Room 17](../../{SCHEMA}) {len(entities)} таблицы, {fields} столбца и {links} внешних ключа. "
        "Перед таблицами расположен лист «Описание». Его первая строка содержит версию, дату в формате ГГГГ-ММ-ДД и заголовок «Строк». "
        "Ниже идут номер листа, его имя и количество строк без заголовка.",
        "",
        "Столбцы указаны по порядку. В скобках после имени стоит тип хранения в базе. "
        "I означает целое число, T означает текст. Знак вопроса разрешает отсутствие значения. "
        "На диске поля полной книги записаны текстом. Пустая ячейка передаёт SQL NULL, символ `∅` кодирует пустую строку. "
        "Правила для буквальных знаков и прежних книг приведены в [описании формата](README.md).",
        "",
        "Идентификаторы сохраняйте дословно. Для составного ключа уникальна комбинация всех перечисленных полей. "
        "Имена в столбце связей слева от стрелки относятся к текущему листу. Имена справа указывают целевой лист и поля. "
        "Строки сортируются в порядке регистрации. При импорте приложение сверяет точные имена и порядок листов и столбцов.",
        "",
        "| № | Лист | Ключ | Столбцы | Внешние ключи Room |",
        "|---:|---|---|---|---|",
    ]
    for number, entity in enumerate(entities, 2):
        names = ", ".join(entity["primaryKey"]["columnNames"])
        columns = []
        for field in entity["fields"]:
            kind = {"INTEGER": "I", "TEXT": "T"}[field["affinity"]]
            columns.append(field["columnName"] + " (" + kind + ("" if field["notNull"] else "?") + ")")
        refs = [", ".join(f["columns"]) + " → " + f["table"] + "(" +
                ", ".join(f["referencedColumns"]) + ")" for f in entity["foreignKeys"]]
        lines.append(f'| {number} | {entity["tableName"]} | {names} | {", ".join(columns)} | {"<br>".join(refs) or "—"} |')
    lines.extend(["", "## Дополнительные связи документов", "",
        "Таблица перечисляет ограничения самой базы. [Проверки приложения](../../app/src/main/java/io/finstock/pilot/Transfer.kt) дополнительно сопоставляют документы, версии, движения и суммы до замены данных.",
        "",
        "- В Revision поле document ведёт к документу. Первичный ключ action связывает версию с проводками Movement. Денежная сумма в Movement хранится в минимальных единицах валюты кошелька.",
        "- В закупке PurchaseLine ссылается на конкретную версию Purchase. Связи TradeLink и SupplierShare определяют назначение платежа. Зачёт settledRub указан в копейках.",
        "- В выпуске Target.batch и Completion.batch указывают на Production.id. Usage.action и YieldRow.action указывают на Completion.id. Поле item связывает сырьё и выпущенные позиции со StockItem.",
        "- В продаже Sold.deal, Handover.deal, DueNotice.deal и Credit.deal указывают на Deal.id. Delivered.delivery связывает строку передачи с Handover.id. Credit.document относится к документу оплаты.",
        "- В налогах TaxBasis и TaxBinding используют пару bill и version для связи с TaxBill. TaxPayment связывает оплату с обязательством. TaxAllocationChange хранит изменения долей внутри одного платежа. Пара bill и billVersion указывает на версию начисления. Подтверждение начисления и движение денег учитываются отдельно.",
        "",
        "Получить документ заново можно командой `python docs/M13/schema.py --write`. Проверка без перезаписи выполняется командой `python docs/M13/schema.py`. "
        "Для независимого сравнения синтетических книг укажите пути к файлам в конце команды. Этот режим использует openpyxl и рассчитан на доверенные тестовые файлы.",
    ])
    return "\n".join(lines)+"\n"


def verify(path, entities):
    import openpyxl
    book = openpyxl.load_workbook(path, data_only=False)
    try:
        labels = ["Описание"] + [e["tableName"] for e in entities]
        if book.sheetnames != labels:
            raise ValueError("Sheet order")
        metadata = list(book.worksheets[0].values)
        if len(metadata) != len(labels) or metadata[0][0] != VERSION or metadata[0][2] != "Строк":
            raise ValueError("Format")
        date.fromisoformat(metadata[0][1])
        result = [metadata]
        for i, entity in enumerate(entities, 1):
            sheet = book.worksheets[i]
            rows = list(sheet.values)
            if (metadata[i] != (str(i+1), sheet.title, str(len(rows)-1)) or
                    rows[0] != tuple(field['columnName'] for field in entity["fields"])):
                raise ValueError(sheet.title + " headers or row count")
            keys = [rows[0].index(k) for k in entity["primaryKey"]["columnNames"]]
            if len({tuple(row[k] for k in keys) for row in rows[1:]}) != len(rows)-1:
                raise ValueError(sheet.title + " duplicate key")
            for row in rows[1:]:
                for field, cell in zip(entity["fields"], row):
                    if cell is None and field["notNull"]:
                        raise ValueError(sheet.title + " missing required field")
                    if cell is not None and field["affinity"] == "INTEGER":
                        int(cell)
            result.append(rows)
        if any(c.data_type=="f" for sheet in book for row in sheet for c in row):
            raise ValueError("Formula")
        return result
    finally:
        book.close()


if __name__ == "__main__":
    cli = argparse.ArgumentParser()
    cli.add_argument("--write", action="store_true")
    cli.add_argument("files", nargs="*", type=Path)
    args = cli.parse_args()
    entities = contract()
    page = HERE / "Workbook.md"
    content = describe(entities)
    if args.write:
        page.write_text(content, encoding="utf-8")
    if page.read_text(encoding="utf-8") != content:
        raise ValueError("Regenerate Workbook.md")
    baseline = None
    for path in args.files:
        rows = verify(path, entities)
        if baseline is not None and baseline != rows:
            raise ValueError("Different cells")
        baseline = rows
    print(len(entities), "tables checked,", len(args.files), "workbooks compared")
