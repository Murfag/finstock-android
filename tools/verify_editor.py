"""Cross-check only the synthetic FinStock acceptance exports. Keep outputs private."""
from decimal import Decimal
from pathlib import Path
import shutil
import sys
import openpyxl
import xlsxwriter


def exact(value):
    if value.data_type != "n" or value.value is None:
        raise ValueError(f"{value.coordinate} is not numeric")
    return Decimal(str(value.value))


def verify_report(path):
    book = openpyxl.load_workbook(path)
    try:
        for sheet in book:
            if sheet.freeze_panes!="A2" or not sheet["A1"].font.bold:
                raise ValueError(f"{sheet.title} header")
            if sheet.title not in {"Итоги", "Описание"} and sheet.max_row>1 and not sheet.auto_filter.ref:
                raise ValueError(f"{sheet.title} filter")
            if any(cell.data_type == "f" for row in sheet for cell in row):
                raise ValueError("Formula in report")
        totals = {row[1].value: row[2] for row in list(book["Итоги"].rows)[2:]}
        net = exact(totals["Чистая прибыль"])
        if totals["Чистая прибыль"].number_format != "#,##0.00":
            raise ValueError("Money format")
        parts = [exact(row[2]) for row in list(book["Состав чистой прибыли"].rows)[1:]]
        if net != 3000 or parts != [4000, -800, -200] or sum(parts) != net:
            raise ValueError("Net result or breakdown")
        for group in ("Клиент", "Город", "Канал"):
            rows = list(book["Сводка · " + group].rows)[1:]
            if len(rows) != 4 or "450 шт" not in rows[0][1].value:
                raise ValueError(f"{group} shipment units")
            if [exact(row[2]) for row in rows] != [6000, 6000, 6000, 0]:
                raise ValueError(f"{group} receipt or open balance")
        stock = list(book["Остатки"].rows)
        if len(stock) != 2 or "10 кг" not in stock[1][1].value or exact(stock[1][2]) != 2000:
            raise ValueError("Stock cost and weight")
        work = list(book["Труд · Деятельность"].rows)[1:]
        if [exact(row[2]) for row in work] != [4000, 1000]:
            raise ValueError("Profit and hourly rate")
        print(len(book.sheetnames), "report sheets. Net, stock, client, work and numeric columns verified")
    finally:
        book.close()


def rewrite(path):
    book = openpyxl.load_workbook(path)
    base = path.with_suffix("")
    try:
        if len(book.sheetnames) != 52 or book["Описание"]["A1"].value not in {"FinStock-16.1", "FinStock-16.2"}:
            raise ValueError("Wrong fixture or schema")
        with xlsxwriter.Workbook(str(base) + ".shared.xlsx") as out:
            for sheet in book:
                target = out.add_worksheet(sheet.title)
                for i, row in enumerate(sheet):
                    for j, cell in enumerate(row):
                        if cell.data_type == "f":
                            raise ValueError("Formula in exchange data")
                        if cell.value is not None:
                            if target.write_string(i, j, str(cell.value)) != 0:
                                raise ValueError("Truncated text")
        book.save(str(base) + ".openpyxl.xlsx")
        shutil.copyfile(path, str(base) + ".source.xlsx")
        print("52 sheets rewritten with openpyxl", openpyxl.__version__, "and XlsxWriter", xlsxwriter.__version__)
    finally:
        book.close()


if __name__ == "__main__":
    sample = Path(sys.argv[1])
    verify_report(Path(str(sample) + ".report.xlsx"))
    rewrite(sample)
