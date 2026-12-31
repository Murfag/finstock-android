"""Inspect a synthetic legacy workbook only on the disposable runner."""
import os
from pathlib import Path
import subprocess
import sys
import tempfile


def describe(raw, check=None):
    if os.environ.get('RUNNER_ENVIRONMENT') != 'github-hosted':
        raise RuntimeError('Test runner only')
    with tempfile.TemporaryDirectory() as work:
        req=Path(work,'pinned.txt')
        req.write_text('xlrd==2.0.2 --hash=sha256:ea762c3d29f4cca48d82df517b6d89fbce4db3107f9d78713e48cd321d5c9aa9\n')
        subprocess.run([sys.executable,'-m','pip','install','--disable-pip-version-check','--no-deps',
                        '--target',work,'--only-binary=:all:','--require-hashes','-r',str(req)],
                       check=True,timeout=80)
        sys.path.insert(0,work)
        import xlrd
        book=xlrd.open_workbook(file_contents=raw)
        print('XLS BIFF version',book.biff_version,'sheets',book.nsheets,flush=True)
        for i,sheet in enumerate(book.sheets()):
            matches=[]
            for row in range(min(sheet.nrows,500)):
                for col in range(min(sheet.ncols,60)):
                    value=sheet.cell_value(row,col)
                    if str(value).strip().replace(',','.') in (
                            'Pilot','Cash','800.0','-8300.0','8300.0','100.0','Зарплата',
                            'Перевод','Доход','125.50','125.5','-125.5','-125.50','Другое','Расход','9874.5','10000.0'):
                        matches.append((row+1,col+1,sheet.cell_type(row,col),value))
            print('XLS dimensions',i+1,sheet.nrows,sheet.ncols,'test markers',matches[:32],flush=True)
        try:
            if check:
                return check(book)
        finally:
            book.release_resources()


def reconcile(raw, profile, case):
    """Only the three single-currency expense fixtures from observe.py."""
    from collections import Counter
    from decimal import Decimal
    expected = Counter({
        'search': [('Pilot', -12550), ('Pilot', -1000), ('Spare', -80000)],
        'archive': [('PilotTwo', -12550)],
        'conflict': [('Pilot', -12550)],
    }[case])
    names = {str(a['id']): a['name'] for a in profile['accounts']}
    money = Counter()
    for row in profile['transactions']:
        # FinancePM.data encodes the direction separately, while the Excel
        # report already includes the sign. Never match by row order alone.
        if str(row['type']) != '2' or str(row['source']) != '0':
            raise ValueError('Expected ordinary expenses in the test profile')
        money[(names[str(row['accountId'])], -Decimal(row['sum']) * 100)] += 1
    if money != expected:
        raise ValueError('Synthetic JSON does not match the journal')

    def check(book):
        if book.biff_version != 80 or book.nsheets != 1:
            raise ValueError('Unexpected legacy report format')
        sheet = book.sheet_by_index(0)
        if sheet.ncols != 9 or sheet.nrows != 1 + sum(expected.values()):
            raise ValueError('Unexpected report size')
        allowed = {'Название', 'Имя', 'Кошелек', 'Кошелёк', 'Тип', 'Дата',
                   'Описание', 'Валюта', 'Сумма', 'Категория', 'Комментарий',
                   'Время', 'Подкатегория', 'Тип операции', 'Счет', 'Счёт'}
        print('XLS known headers', [(i+1,h) for i,h in enumerate(sheet.row_values(0))
                                    if h in allowed], flush=True)
        # Only fixed probes for the Russian locale and this synthetic profile.
        # Do not dump unrecognised cells, identifiers or the workbook.
        import re
        fourth = sheet.cell_value(0,3)
        if isinstance(fourth,str) and re.fullmatch(r'[а-яА-ЯёЁ /()-]{1,48}', fourth):
            print('XLS column D header', fourth, flush=True)
        seen = Counter()
        for n in range(1, sheet.nrows):
            if sheet.cell_type(n,2) != 1 or sheet.cell_type(n,5) != 2:
                raise ValueError('Expected wallet text and signed numeric amount')
            seen[(sheet.cell_value(n,2), Decimal(str(sheet.cell_value(n,5))) * 100)] += 1
            cols=sheet.row_values(n)
            known={'₽','руб.','RUB','руб','Рубль','Российский рубль','Pilot','PilotTwo','Spare',''}
            print('XLS test wallet, D, currency', [cols[i] if cols[i] in known else '?' for i in (2,3,6)],
                  'date as Excel serial', sheet.cell_type(n,7)==3, flush=True)
            print('XLS test row', n+1, 'types', list(sheet.row_types(n)),
                  'known labels', [(i+1,v) for i,v in enumerate(sheet.row_values(n))
                                   if v in {'Metro','Taxi','Другое','Расход'}], flush=True)
        if seen != money:
            raise ValueError('XLS expenses differ from JSON or journal')
        print('PASS matched XLS and JSON', case, sorted(expected.elements()), flush=True)
        return True

    return describe(raw, check)
