"""Check M00 reference amounts against the Android observations and workbook cache."""
import argparse
import csv
import json
import re
from decimal import Decimal
from pathlib import Path
from xml.etree import ElementTree
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parent


def read_trace(artifacts=None):
    with (ROOT / 'ledger.csv').open(encoding='utf8', newline='') as source:
        rows = list(csv.DictReader(source))
    if len({(r['job'],r['step']) for r in rows}) != len(rows):
        raise ValueError('Duplicate row in ledger')
    trace = {(r['job'], r['step']): {
        unit: [Decimal(v) for v in r[unit].split('|') if v]
        for unit in ('rub', 'usd', 'percent', 'eur')
    } for r in rows}
    if artifacts:
        for job in {r['job'] for r in rows}:
            if not job.isdecimal():
                raise ValueError('Invalid job number')
            views = json.loads((artifacts / job / 'journey.json').read_text(encoding='utf8'))
            for row in (r for r in rows if r['job']==job):
                step = row['step']
                view = views[int(row['index'])]
                if view['step'] != step:
                    raise ValueError(f'Step mismatch for {job} {step}')
                values = [re.sub(r'\s+', '', n['label']) for n in view['nodes']]
                values = [piece for value in values for piece in re.split(r'(?<=[₽€$]),', value)]
                if step in ('budget-save','partial-limit','over-limit'):
                    values = [values[i-1]+'%' if s=='%' and i else s for i,s in enumerate(values)]
                for unit, symbol in [('rub','₽'),('usd','$'),('percent','%'),('eur','€')]:
                    actual = [Decimal(v[:-1].replace(',','.')) for v in values
                              if v.endswith(symbol) and re.fullmatch(r'[+-]?\d+(?:[.,]\d+)?', v[:-1])]
                    if actual != trace[job,step][unit]:
                        raise ValueError(f'Artifact mismatch for {job} {step} {unit}: {actual}')
    return trace


def check(trace):
    checked = set()

    def expect(job, step, rub, usd=(), percent=(), eur=()):
        checked.add((str(job),step))
        observed = trace[str(job), step]
        if observed != dict(rub=list(rub), usd=list(usd), percent=list(percent), eur=list(eur)):
            raise ValueError(f'Check {job} step {step}')

    forms, settings, reports = 162960414234, 162960414159, 162960413857
    start, expense, income = 10000, Decimal('125.50'), 800
    expect(forms,'after-restart',[start-expense+income]*2)
    expect(forms,'journal',[income,expense])
    expect(forms,'history-expense',[expense]*2)
    expect(forms,'history-income',[income]*2)
    expect(forms,'commit-income',[900])
    expect(forms,'income-balance',[start-expense+900]*2)
    expect(settings,'balance-after-transfer',[start-8300]*2,[100]*2)
    expect(settings,'journal',[8300],[100])
    for i, debit in enumerate((expense,150,300,150),1):
        expect(settings,'balance'+str(i),[start-debit]*2)
    expect(settings,'commit-expense',[150])
    expect(settings,'expenses-edited',[150,150])
    expect(settings,'expenses-copies',[150,150,300])
    expect(settings,'confirm-copy-only',[150,150])
    for step in ('report-2','close-detail'):
        expect(reports,step,[700,300,700,300,1000],percent=[70,30])
    expect(reports,'details-2',[300,300,300],percent=[100])


    expect(162972730688,'debt-save',[500])
    expect(162972730688,'debt-details',[500,-500])
    expect(162972730688,'debt-balance',[start-500]*2)
    repayment_job = 162975227936
    for step in ('repay-saved', 'remaining-debt'):
        expect(repayment_job,step,[500-200,-500,200])
    expect(repayment_job,'after-repayment',[500-200])
    expect(repayment_job,'after-repayment-balance',[start-500+200]*2)
    expect(repayment_job,'loan-journal',[200,500])
    expect(162975227560,'balance-after-transfer',[start-8300]*2,[100]*2)
    expect(162975227560,'journal',[8300],[100])
    expect(162975227560,'combined-wallets',[start-8300+income-expense]*2,[100]*2)
    categories, borrowed = 162982859420, 162982859373
    expect(categories, 'after-children', [start-300-700]*2)
    expect(categories, 'parent-total', [1000,700,300,1000], percent=[100])
    expect(categories, 'children-total', [700,300,700,300,1000], percent=[70,30])
    expect(categories, 'both-children', [700,300])
    expect(borrowed, 'debt-details', [500,500])
    expect(borrowed, 'debt-balance', [start+500]*2)
    expect(borrowed, 'remaining-debt', [500-200,500,-200])
    expect(borrowed, 'after-repayment-balance', [start+500-200]*2)
    expect(borrowed, 'closed-list', [0])
    expect(borrowed, 'closed-balance', [start]*2)
    expect(borrowed, 'closed-journal', [300,200,500])
    lender, budget, days = 162984832762, 162984832583, 162984832953
    expect(lender, 'debt-details', [500,-500])
    expect(lender, 'debt-balance', [start-500]*2)
    expect(lender, 'remaining-debt', [500-200,-500,200])
    expect(lender, 'after-repayment-balance', [start-500+200]*2)
    expect(lender, 'closed-list', [0])
    expect(lender, 'closed-balance', [start]*2)
    expect(lender, 'closed-journal', [300,200,500])
    for step, used in [('budget-save',0), ('partial-limit',600), ('over-limit',600+500)]:
        expect(budget, step, [1000,used,1000-used], percent=[Decimal(used)/10])
    expect(budget, 'budget-detail', [1000])
    expect(days, 'after-calculator', [start]*2)
    expect(days, 'dated-journal', [1200,1000])
    expect(days, 'compare-today', [1200,1200], percent=[50,50])
    expect(days, 'compare-two-days', [1000,1200], percent=[Decimal('45.45'),Decimal('54.55')])
    for attempt in ('first','again'):
        expect(162987315702,attempt+'-wallets',[start-expense]*2)
        expect(162987315702,attempt+'-journal',[expense])
    conflict = 163007552252
    expect(conflict,'first-wallets',[start-expense]*2)
    expect(conflict,'first-journal',[expense])
    expect(conflict,'intermediate-wallets',[start-expense+income]*2)
    expect(conflict,'again-wallets',[start-expense]*2)
    expect(conflict,'again-journal',[expense])
    currencies = 162987315645
    rub = [Decimal('24394.49'), Decimal('16999.99')]
    eur = Decimal('2.27')
    shares = [(amount*100/sum(rub)).quantize(Decimal('.01')) for amount in rub]
    expect(currencies, 'currency-balances', [50000-sum(rub)]*2, eur=[10-eur]*2)
    expect(currencies, 'currency-journal', rub, eur=[eur])
    expect(currencies, 'currency-share', rub*2+[sum(rub)], percent=shares+[100], eur=[eur]*3)
    expect(currencies, 'currency-pie', rub+[sum(rub)], percent=shares, eur=[eur])
    income_job, exchange_job = 162967228789, 162967229114
    for step, deposit in [('initial-income',800), ('updated-income',900),
                          ('balance-repeat',1800), ('balance-remove-2',900)]:
        expect(income_job,step,[start+deposit]*2)
    expect(income_job,'custom-result',[900])
    for step, usd in [('balance-after-transfer',100), ('updated-transfer',50),
                      ('balance-repeat',100), ('balance-remove-2',50), ('balance-remove-1',0)]:
        expect(exchange_job,step,[start-usd*83]*2,[usd]*2)
    expect(exchange_job,'journal',[8300, income, expense],[100])
    expect(exchange_job,'combined-balances',[start+income-expense-8300]*2,[100]*2)
    if set(trace) != checked:
        raise ValueError(f'Unverified observations: {set(trace)-checked}')


def check_sensitivity(trace):
    """Starting from a valid ledger, verify each figure is actually asserted."""
    count = 0
    for key, row in trace.items():
        for unit, values in row.items():
            for index, value in enumerate(values):
                changed = values.copy()
                changed[index] = value + Decimal('0.01')
                try:
                    check({**trace, key: {**row, unit: changed}})
                except ValueError:
                    count += 1
                else:
                    raise ValueError(f'Undetected change at {key}, {unit}[{index}]')
    return count


def check_book():
    with ZipFile(ROOT.parent/'FinStock-M00-progress.xlsx') as book:
        sheet = ElementTree.fromstring(book.read('xl/worksheets/sheet7.xml'))
    values = {c.attrib['r']: c.findtext('{*}v') for c in sheet.findall('.//{*}c')}
    # Rows 17–19 are FinStock model results, separate from the reference app.
    checks = [(6,9850),(7,Decimal('10674.50')),(8,1700),(9,100),(10,Decimal("2374.50")),
              (11,1000),(12,30),(13,Decimal("41.07")),(14,110),(15,100),(16,300),(17,20),(18,0),(19,4000)]
    for row, amount in checks:
        if (Decimal(values['E'+str(row)]) != amount or Decimal(values['F'+str(row)]) != amount
                or values['G'+str(row)] != 'Совпало'):
            raise ValueError(f'Recheck spreadsheet row {row}')
    return len(checks)


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('--artifacts', type=Path, help='Directory containing <job>/journey.json')
    parser.add_argument('--sensitivity', action='store_true', help='Test one altered figure at a time')
    args = parser.parse_args()
    trace = read_trace(args.artifacts)
    check(trace)
    print(f'{len(trace)} observed states and {check_book()} worksheet rows agree')
    if args.sensitivity:
        print(f'{check_sensitivity(trace)} single-value changes rejected')
