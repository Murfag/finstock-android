"""Generate small exchange-format fixtures using two independent writers. No input files."""
from datetime import datetime
from pathlib import Path
import openpyxl
import xlsxwriter

OUT = Path(__file__).resolve().parents[1] / 'app/src/test/resources/editor'
OUT.mkdir(exist_ok=True, parents=True)
data = {
    'Описание': [['FinStock-16.1', '2026-12-30', 'Строк'], ['2', 'Sample', '2']],
    'Sample': [['id', 'value', 'third', 'last'], ['001', None, 'Пример & <A>', None], ['002', 'А\nБ', 12550, '']],
}
wb = openpyxl.Workbook()
wb.remove(wb.active)
wb.properties.creator = "FinStock"
wb.properties.created = datetime(2026, 12, 30)
for name, rows in data.items():
    ws = wb.create_sheet(name)
    for row in rows:
        ws.append(row)
wb.save(OUT / 'inline.xlsx')
wb['Sample']['B2'] = '=1+2'
wb.save(OUT / 'formula.xlsx')
with xlsxwriter.Workbook(OUT / 'shared.xlsx') as book:
    book.set_properties({'author': 'FinStock', 'created': datetime(2026, 12, 30)})
    for name, rows in data.items():
        tab = book.add_worksheet(name)
        for i, row in enumerate(rows):
            for j, value in enumerate(row):
                if isinstance(value, str):
                    tab.write_string(i, j, value)
                elif value is not None:
                    tab.write_number(i, j, value)
