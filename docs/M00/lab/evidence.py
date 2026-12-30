"""Summarise observed screens from the disposable emulator, never production data."""
import json
import re
import sys
from pathlib import Path


def observed(records):
    def labels(view):
        return {n["label"].strip() for n in view["nodes"] if n["label"].strip()}

    def values(view):
        return {re.sub(r"\s+", "", t).replace(",", ".") for t in labels(view)}

    def contains(step, *texts):
        return any(v["step"] == step and set(texts) <= labels(v) for v in records)

    result = []
    if contains("launch", "Доходы", "Расходы", "Перевод", "Кошельки"):
        result.append("home")
    for title, form in [('Расходы','расхода'),('Доходы','дохода'),('Перевод','перевода')]:
        if any({'Создание '+form,'Название','Дата','Описание','Сумма'} <= labels(v)
               and v['step'].startswith('new-') for v in records):
            result.append('form-'+form)
    if contains("wallet-submit","Pilot") and any(v["step"]=="wallet-submit" and
            "Pilot" in labels(v) and "10000.00₽" in values(v) for v in records):
        result.append("initial-10000")
    if any("Pilot" in labels(v) and "10674.50₽" in values(v) and
           v['step'] in ('reopen','after-restart','decline-storage') for v in records):
        result.append("after-restart-10674.50")
    if any("Pilot" in labels(v) and "9850.00₽" in values(v) and v['step']=='balance2' for v in records):
        result.append("after-edit-9850")
    if contains("open-Настройки","Язык","Внешний вид","Экспорт & Импорт","Установить пароль"):
        result.append("settings")
    if contains("open-Бюджеты","Все","День","Месяц"):
        result.append("budgets")
    titles = next(([n['label'] for n in v['nodes'] if n['tap'] and n['label']]
                  for v in records if v['step']=='list'),[])
    if len(set(titles))==11:
        result.append('report-menu-11')
        for index,title in enumerate(titles):
            target = title.replace('Круговая диаграмма - ', '')
            if target != title:
                target += ' по категориям'
            if any(v['step']=='report-'+str(index) and target in labels(v)
                   and 'Настраиваемый отчет' not in labels(v)-{target}
                   and 'Круговая диаграмма - Доходы' not in labels(v) for v in records):
                result.append('opened-'+str(index+1))
    return result


if __name__ == '__main__':
    for name in sys.argv[1:]:
        data = json.loads(Path(name).read_text(encoding="utf-8"))
        print(len(data),'views:',', '.join(observed(data)))
