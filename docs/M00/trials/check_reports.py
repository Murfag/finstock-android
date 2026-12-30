"""Recheck the observed Android 14 report totals without shipping third-party screenshots.

Usage: python3 docs/M00/trials/check_reports.py reference/journey.json
Only use the reports job from a documented synthetic run, never a customer export.
"""
from collections import Counter
from decimal import Decimal, ROUND_HALF_UP
import json
from pathlib import Path
import re
import sys


def amounts(labels, suffix):
    return [Decimal(raw[:-1].replace(',', '.')) for label in labels
            if re.fullmatch(r'[-+]?\d+(?:[.,]\d+)?' + suffix, raw := re.sub(r'\s+', '', label))]


def percentages(a, b):
    if a + b == 0:
        raise ValueError("An empty comparison has no percentage baseline")
    return [(v * 100 / (a + b)).quantize(Decimal('.01'), rounding=ROUND_HALF_UP) for v in (a, b)]


def check(records, spend):
    steps = {r['step']: [n['label'] for n in r['nodes']] for r in records}
    inc, zero = Decimal('800'), Decimal(0)
    checks = []

    def expect(name, rub, shares=None):
        labels = steps[name]
        if amounts(labels, '₽') != rub:
            raise ValueError(name + ': RUB amounts differ')
        if shares is not None and amounts(labels, '%') != shares:
            raise ValueError(name + ': percentage labels differ')
        checks.append(name)

    # The first day reading depends on the date of the CI run.
    # The bottom monthly total is the last labelled RUB amount.
    for index, total in [(3, inc), (4, spend), (10, inc-spend)]:
        key = 'report-' + str(index)
        labels = steps[key]
        if 'Итого:' not in labels or amounts(labels, '₽')[-1:] != [total]:
            raise ValueError(key + ': monthly total differs')
        checks.append(key)
    for index, first, second in [(7, inc, inc), (8, spend, spend), (9, inc, spend)]:
        expect('month-' + str(index), [first, second], percentages(first, second))
        expect('previous-' + str(index), [first, zero], percentages(first, zero))
    if spend == Decimal('125.50'):
        for index, category, value in [(1,'Зарплата',inc),(5,'Зарплата',inc),(6,'Другое',spend)]:
            key = 'report-' + str(index)
            if category not in steps[key]:
                raise ValueError(key + ': missing category')
            expect(key, [value]*3, [Decimal(100)])
    elif spend == Decimal(1000):
        for index in (2,6):
            key = 'report-' + str(index)
            labels = steps[key]
            if not {'Другое','Друзья'} <= set(labels):
                raise ValueError(key + ': missing category pair')
            if sorted(amounts(labels, '%')) != [30,70] or Counter(amounts(labels, '₽')) != Counter([300,700,300,700,1000]):
                raise ValueError(key + ': wrong category shares or amounts')
            checks.append(key)
    return checks


if __name__ == '__main__':
    data = json.loads(Path(sys.argv[1]).read_text(encoding="utf-8"))
    spend = Decimal(sys.argv[2]) if len(sys.argv)>2 else Decimal('125.50')
    if spend not in (Decimal('125.50'), Decimal('1000')):
        raise SystemExit('Choose the 125.50 or 1000 fixture')
    checks = check(data, spend)
    print(len(checks), 'checks passed:', ', '.join(checks))
