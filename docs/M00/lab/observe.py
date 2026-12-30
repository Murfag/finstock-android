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
                if not title and a['clickable'] != 'true' and a['scrollable'] != 'true':
                    continue
                nodes.append(dict(label=title[:110], widget=a['class'].split('.')[-1],
                            id=a['resource-id'].split('/')[-1], point=[(x+u)//2, (y+v)//2],
                            tap=a['clickable']=='true', scroll=a['scrollable']=='true'))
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
    nodes = snapshot('launch')
    for i in range(6):
        n = find(nodes,"Не разрешать|Don.t allow|Пропустить|Skip|Позже|Later|Не сейчас|Not now")
        if not n:
            break
        nodes = tap(n, 'dismiss-' + str(i))
    return nodes


if __name__ == '__main__':
    nodes = start()
    for i in range(4):
        if any(n['widget']=='EditText' for n in nodes):
            break
        n = find(nodes,'Начать учёт|Get started|Start tracking|Добавить счёт|Добавить счет|Добавить кошел[её]к|Add account|Создать кошел[её]к|Create account|Далее|Next')
        if not n:
            break
        nodes = tap(n, 'onboarding-' + str(i))
    fields = [n for n in nodes if n['widget']=='EditText']
    if fields:
        shell('input','tap',*fields[0]['point'])
        shell('input','text','Pilot')
        nodes = snapshot('first-field')
        if len(fields) > 1:
            shell('input','tap',*fields[1]['point'])
            shell('input','text','10000')
            nodes = snapshot('second-field')
        if 'mInputShown=true' in shell('dumpsys','input_method'):
            shell('input','keyevent',4)
        nodes = snapshot('before-save')
        save = find(nodes, 'Сохранить|Save|Создать|Create|Готово|Done|Добавить|Add|Продолжить|Continue|Начать учёт|Start tracking')
        if save:
            nodes = tap(save, 'save-wallet')
    for pattern in ['Меню|Menu|Open navigation drawer|Открыть панель навигации','Отчеты|Отчёты|Reports']:
        n = find(nodes, pattern)
        if n:
            nodes = tap(n, pattern.split('|')[0])
    print("Recorded views",len(report))
