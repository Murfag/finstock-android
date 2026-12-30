"""Only synthetic, offline UI on a freshly created CI emulator."""
import json
import os
import re
import subprocess
import time
import xml.etree.ElementTree as ET
from pathlib import Path

PKG = "com.finperssaver"
report = []


def shell(*args):
    return subprocess.check_output(["adb", "shell", *map(str, args)], timeout=25).decode().strip()


def snapshot(label):
    time.sleep(.8)
    for _ in range(6):
        raw = subprocess.check_output(['adb', 'exec-out', 'uiautomator', 'dump', '/dev/tty'], timeout=35).decode()
        if '</hierarchy>' in raw:
            root = ET.fromstring(raw[raw.index('<hierarchy'):raw.index('</hierarchy>') + 12])
            nodes = []
            for n in root.iter('node'):
                a = n.attrib
                if a['package'] not in (PKG, 'com.android.permissioncontroller'):
                    continue
                x, y, u, v = map(int, re.findall(r'-?\d+', a['bounds']))
                title = a['text'] or a['content-desc']
                if not title and a["clickable"] != "true" and a["scrollable"] != "true" and "EditText" not in a["class"]:
                    continue
                nodes.append(dict(label=title[:110], widget=a['class'].split('.')[-1],
                            id=a['resource-id'].split('/')[-1], point=[(x+u)//2, (y+v)//2],
                            enabled=a["enabled"]=="true", tap=a["clickable"]=="true", scroll=a['scrollable']=='true'))
            if nodes:
                report.append(dict(step=label,nodes=nodes))
                Path("reference/journey.json").write_text(json.dumps(report,ensure_ascii=False))
                print("Observed", label, len(nodes), flush=True)
                return nodes
        time.sleep(1)
    print("UI unavailable", raw[:120], flush=True)
    print([x[:150] for x in shell("dumpsys", "window").splitlines() if "mCurrentFocus" in x][:2])
    print(shell("logcat", "-d", "-b", "crash")[-1100:])
    raise RuntimeError("Reference view did not appear")


def find(nodes, pattern):
    return next((n for n in nodes if re.fullmatch(pattern, n['label'].strip(), re.I)), None)


def tap(n, label):
    shell('input', 'tap', *n['point'])
    return snapshot(label)


def start():
    if os.getenv("RUNNER_ENVIRONMENT") != "github-hosted" or shell('getprop','ro.kernel.qemu') != "1":
        raise RuntimeError("Requires disposable emulator")
    if shell('settings','get','global','airplane_mode_on') != '1':
        raise RuntimeError("Offline only")
    print(shell("am","start","-W","-n",PKG+"/.vers2.ui.settings2.SplashScreenActivity"),flush=True)
    time.sleep(4)
    for _ in range(3):
        windows = shell('dumpsys','window')
        if any('mCurrentFocus' in w and 'com.google.android.apps.nexuslauncher' in w for w in windows.splitlines()):
            print('Recovering emulator launcher',flush=True)
            shell('am','force-stop','com.google.android.apps.nexuslauncher')
            shell('am','start','-W','-n',PKG+'/.vers2.ui.settings2.SplashScreenActivity')
            time.sleep(3)
        else:
            break
    nodes = snapshot('launch')
    for i in range(6):
        n = find(nodes,"Не разрешать|Don.t allow|Пропустить|Skip|Позже|Later|Не сейчас|Not now")
        if not n:
            break
        nodes = tap(n, 'dismiss-' + str(i))
    return nodes


def home(nodes):
    return find(nodes, 'Кошельки') and find(nodes, 'Денежные перемещения')


def back(label):
    shell('input', 'keyevent', 4)
    return snapshot(label)


def restart():
    shell('am', 'force-stop', PKG)
    shell('am', 'start', '-W', '-n', PKG+'/.vers2.ui.settings2.SplashScreenActivity')
    time.sleep(2)
    return snapshot('reopen')


def action(nodes, pattern, label, plus=False):
    item = find(nodes, pattern)
    if not item:
        return nodes
    if plus:
        item = next((p for p in nodes if p['tap'] and p['point'][0]>850 and
                     abs(p['point'][1]-item['point'][1])<32), None)
    if item:
        return tap(item, label)
    return nodes


def fill(node, value):
    shell('input', 'tap', *node['point'])
    shell('input', 'text', value)
    if 'mInputShown=true' in shell('dumpsys','input_method'):
        shell('input', 'keyevent', 4)


def keyboard():
    if 'mInputShown=true' in shell('dumpsys','input_method'):
        shell('input', 'keyevent', 4)
        time.sleep(.6)


def wallet(nodes, name='Pilot', amount='10000'):
    nodes = action(nodes, 'Кошельки', 'wallets')
    if find(nodes,'Кошельки'):
        add = next((p for p in nodes if p['tap'] and p['point'][1]>1900 and p['point'][0]>700),None)
        if add:
            nodes = tap(add,'plus-wallet')
    nodes = action(nodes, 'Добавить кошел[её]к|Создать кошел[её]к|Добавить|Создать', 'wallet-form')
    keyboard()
    nodes = snapshot('wallet-form-ready')
    fields = [n for n in nodes if n['widget']=='EditText']
    if fields and find(nodes, '.*[Кк]ошел[её]к.*|.*[Бб]аланс.*|.*[Сс]чет.*'):
        fill(fields[0],name)
        if len(fields)>1:
            fill(fields[1],amount)
        nodes = snapshot('wallet-values')
        nodes = action(nodes, 'Сохранить|Добавить|Готово', 'wallet-submit')
    return nodes


def record(nodes,title,amount,category):
    if not home(nodes):
        nodes = restart()
    nodes = action(nodes,title,'new-'+title,True)
    keyboard()
    nodes = snapshot('ready-'+title)
    if not find(nodes,'Создание расхода|Создание дохода'):
        return nodes
    if title=='Расходы':
        nodes = action(nodes,'Сохранить','empty')
        nodes = action(nodes,'ОК|OK|Понятно','dismiss')
        keyboard()
        nodes = snapshot('validation')
    if find(nodes,'Кошелек') and not find(nodes,'Pilot.*'):
        nodes = action(nodes,'Кошелек','select-account')
        nodes = action(nodes,'Pilot.*','pick-account')
    fields = [n for n in nodes if n['widget']=='EditText']
    if len(fields)<2:
        return nodes
    fill(fields[1],amount)
    nodes = snapshot('sum')
    nodes = action(nodes,'Категория','select-category')
    nodes = action(nodes,category,'choose-category')
    return action(nodes, 'Сохранить', 'save-'+title)


def forms(nodes):
    wallet(nodes)
    nodes = record(restart(),'Расходы','125.50','Другое')
    nodes = record(nodes,'Доходы','800','Зарплата|Другое|Подарки')
    nodes = action(restart(),'Перевод','new-transfer',True)
    keyboard()
    nodes = snapshot('transfer-ready')
    nodes = action(nodes,'Сохранить','empty-transfer')
    action(restart(),'Денежные перемещения','journal')


def reports(nodes):
    nodes = action(nodes,'Отчеты|Отчёты','list')
    names = [n['label'] for n in nodes if n['tap'] and n['label']]
    assert len(names)==11, names
    for i, name in enumerate(names[:11]):
        if not find(nodes, 'Настраиваемый отчет'):
            nodes = action(restart(), 'Отчеты|Отчёты', 'list-retry')
        nodes = action(nodes, re.escape(name), 'report-'+str(i))
        if i==0:
            updated = action(nodes, 'Фильтр|Настройки|Дополнительные фильтры:?', 'filter')
            if updated is not nodes:
                nodes = back('return-filter')
        nodes = back('return-'+str(i))


def settings(nodes):
    shell('input','swipe',550,1500,550,200,380)
    nodes = snapshot('menu-end')
    for title in ['Настройки','Валюты','Категории','Бюджеты','Управление долгами','Денежные перемещения',
                  'Планирование','Шаблоны','Ближайшие операции','Расходы','Доходы','Перевод']:
        if not find(nodes, title):
            nodes = restart()
        if not find(nodes,title):
            continue
        nodes = action(nodes, title, 'open-'+title)
        if title=='Настройки':
            shell('input','swipe',550,1650,550,300,380)
            nodes = snapshot('settings-end')
            nodes = action(nodes,'Экспорт.*[Ии]мпорт','exchange')
        if title in ['Бюджеты','Управление долгами','Планирование','Шаблоны','Категории']:
            nodes = action(nodes, 'Добавить.*|Создать.*','form-'+title)
        nodes = back('back-'+title)


if __name__ == '__main__':
    initial = start()
    if not home(initial):
        raise SystemExit('Home screen differs from the baseline. Inspect launch observations.')
    {'forms':forms, 'reports':reports, 'settings':settings}[os.environ['SCENARIO']](initial)
    print("Recorded views",len(report))
