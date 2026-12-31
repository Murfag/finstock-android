"""Only synthetic, offline UI on a freshly created CI emulator."""
import base64
import json
import os
import re
import subprocess
import time
import tempfile
import xml.etree.ElementTree as ET
from pathlib import Path

PKG = "com.finperssaver"
report = []
input_counts = dict(tap=0, text=0, keyevent=0, swipe=0)


def shell(*args):
    if len(args)>1 and args[0]=='input' and args[1] in input_counts:
        input_counts[args[1]] += 1
    # The cold start after clearing the disposable profile can exceed 25s.
    # Only wait longer for Android's launch acknowledgement, never repeat a write.
    timeout = 75 if args[:3] == ('am','start','-W') else 25
    return subprocess.check_output(["adb", "shell", *map(str, args)], timeout=timeout).decode().strip()


def snapshot(label):
    time.sleep(.55)
    for _ in range(6):
        raw = ''
        if os.getenv('SCENARIO') in ('settings','reports','search','archive') and label in {'wallet-filter','wallet-options','wallet-pick','wallet-checked','wallet-toggle','search-tools','search-filter','search-ready','search-text','search-value','archive-wallet','commit-archive','calendar','calendar-day','budget-types','budget-wallet','periods','operation-kinds','budget-monthly',
                     'monthly','budget-selected','limit','pilot','budget-save','partial-limit','over-limit','budget-detail'}:
            output = shell('am','instrument','-w','io.finstock.windowprobe/.WindowProbe')
            hit = re.search(r'tree64=([A-Za-z0-9+/=]+)',output)
            if hit:
                raw = base64.b64decode(hit.group(1)).decode()
            if '<node' not in raw:
                print('Window probe fallback',label,flush=True)
                raw = ''
        if not raw:
            raw = subprocess.check_output(['adb', 'exec-out', 'uiautomator', 'dump', '/dev/tty'], timeout=35).decode()
        if '</hierarchy>' in raw:
            root = ET.fromstring(raw[raw.index('<hierarchy'):raw.index('</hierarchy>') + 12])
            denial = next((e for e in root.iter('node') if e.get('package') in
                       {'com.android.permissioncontroller','com.google.android.permissioncontroller'}
                       and e.get('resource-id','').endswith(':id/permission_deny_button')), None)
            if denial is not None:
                title = next((e.get('text') for e in root.iter('node') if
                              e.get('resource-id','').endswith(':id/permission_message')), '')
                print('Declining system permission', title[:110], flush=True)
                x,y,u,v = map(int,re.findall(r'-?\d+',denial.get('bounds')))
                shell('input','tap',(x+u)//2,(y+v)//2)
                time.sleep(1)
                continue
            nodes = []
            for n in root.iter('node'):
                a = n.attrib
                if a['package'] not in (PKG, 'com.android.permissioncontroller',
                                         'com.android.documentsui', 'com.google.android.documentsui'):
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
    nodes=snapshot('reopen')
    if find(nodes,'Включить доступ к внешнему хранилищу.*'):
        return action(nodes,'Отмена','decline-storage')
    return nodes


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


def type_slowly(value):
    # Fast adb input can reorder keystrokes while Compose updates selection.
    for ch in value:
        shell('input','text',ch)
        time.sleep(.16)


def fill(node, value):
    shell('input', 'tap', *node['point'])
    type_slowly(value)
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
        if name=='Pilot':
            nodes = action(nodes,'Выбрать по умолчанию','default')
        elif name in ('Cash','Euro'):
            nodes = action(nodes, 'Российский рубль','currencies')
            query = next((p for p in nodes if p['widget']=='EditText'),None)
            code, title = ('EUR','Евро') if name=='Euro' else ('USD','Доллар США')
            if query:
                fill(query,code)
                nodes = snapshot(code.lower()+'-results')
            choice=next((p for p in nodes if p['label'] == title and p['widget']!='EditText'),None)
            if not choice:
                raise RuntimeError('No matching currency '+code)
            nodes=tap(choice,'choose-'+code.lower())
            if not find(nodes,title):
                raise RuntimeError('Unable to verify currency '+code)
        nodes = snapshot('wallet-values')
        if not find(nodes,name) or not find(nodes,amount+'([.,]0+)?'):
            raise RuntimeError('Unexpected wallet name or initial balance')
        nodes = action(nodes, 'Сохранить|Добавить|Готово', 'wallet-submit')
    return nodes


def record(nodes,title,amount,category,empty=False,account='Pilot',previous=False,description=None):
    if not home(nodes):
        nodes = restart()
    nodes = action(nodes,title,'new-'+title,True)
    keyboard()
    nodes = snapshot('ready-'+title)
    if not find(nodes,'Создание расхода|Создание дохода'):
        return nodes
    if empty:
        nodes = action(nodes,'Сохранить','empty')
        nodes = action(nodes,'ОК|OK|Понятно','dismiss')
        keyboard()
        nodes = snapshot('validation')
    if find(nodes,'Кошелек') and not find(nodes,account):
        nodes = action(nodes,'Кошелек','select-account')
        nodes = action(nodes,account,'pick-account')
    fields = [n for n in nodes if n['widget']=='EditText']
    amount_field = next((n for n in fields if 640<n['point'][1]<910),None)
    if not amount_field:
        return nodes
    fill(amount_field,amount)
    nodes = snapshot('sum')
    if find(nodes,'Категория'):
        nodes = action(nodes,'Категория','select-category')
        if isinstance(category, int):
            parent = find(nodes,'Авто')
            if not parent:
                raise RuntimeError('No category group')
            arrow = next(n for n in nodes if n['tap'] and n['point'][0]<200 and
                         abs(n['point'][1] - parent['point'][1])<35)
            before = {n['label'] for n in nodes}
            nodes = tap(arrow,'expand-auto')
            choices = [n for n in nodes if n['label'] and n['label'] not in before and
                       n['point'][1] < (find(nodes,'Банк') or {'point':[0,1900]})['point'][1]]
            if len(choices)<2:
                raise RuntimeError('Missing two children')
            nodes = tap(choices[category],'choose-child')
        else:
            nodes = action(nodes,category,'choose-category')
    if description:
        comment = next((p for p in nodes if p['widget']=='EditText' and p['point'][1]>1200),None)
        if not comment or comment['label']:
            raise RuntimeError('No empty description')
        fill(comment,description)
        nodes = snapshot('record-description')
        if not find(nodes,description):
            raise RuntimeError('Description mismatch')
    if previous:
        nodes = previous_day(nodes)
    if not find(nodes,account):
        raise RuntimeError('Missing expected wallet')
    return action(nodes, 'Сохранить', 'save-'+title)


def exchange(nodes, create=True):
    if create:
        wallet(nodes)
        wallet(restart(),'Cash','0')
    nodes = action(restart(),'Перевод','new-transfer',True)
    keyboard()
    nodes = snapshot('transfer-ready')
    if not find(nodes,'Создание перевода'):
        return
    for side, wallet_name in enumerate(['Pilot','Cash']):
        account = next((p for p in nodes if p['label'] in ['Кошелек','Pilot','Cash'] and
                        (p['point'][0]>540)==bool(side) and 490<p['point'][1]<720),None)
        if account and account['label']!=wallet_name:
            nodes = tap(account,'select-'+wallet_name)
            nodes = action(nodes,wallet_name+'.*','pick-'+wallet_name)
    nodes = snapshot('transfer-selected')
    fields = [n for n in nodes if n['widget']=='EditText' and 650<n['point'][1]<890]
    if len(fields)==2 and find(nodes,'Cash.*') and find(nodes,'Pilot.*'):
        fill(fields[0],'8300')
        nodes = snapshot('transfer-from')
        fill(fields[1],'100')
        nodes = snapshot('transfer-to')
        nodes = action(nodes,'Сохранить','transfer-submit')
    else:
        action(nodes,'Сохранить','empty-transfer')
    action(restart(),'Кошельки','balance-after-transfer')
    action(restart(),'Денежные перемещения','journal')


def edit_amount(nodes,value,label):
    nodes=action(nodes,'Редактировать','edit-'+label)
    keyboard()
    nodes=snapshot('ready-edit-'+label)
    if not find(nodes,'Редактирование расхода|Редактирование дохода'):
        return nodes
    field=next((p for p in nodes if p['widget']=='EditText' and 660<p['point'][1]<870),None)
    if not field:
        return nodes
    shell('input','tap',*field['point'])
    shell('input','keyevent','KEYCODE_MOVE_END')
    shell('input','keyevent',*['KEYCODE_DEL']*9)
    type_slowly(value)
    keyboard()
    nodes=snapshot('edited-'+label)
    if find(nodes,re.escape(value)+'([.,]0+)?'):
        nodes=action(nodes,'Сохранить','commit-'+label)
    return nodes


def expense_cycle(nodes):
    wallet(nodes)
    record(restart(),'Расходы','125.50','Другое')
    action(restart(),'Кошельки','balance1')
    nodes=action(restart(),'Расходы','expenses')
    nodes=action(nodes,'Расход','detail-expense')
    edit_amount(nodes,'150','expense')
    action(restart(),'Кошельки','balance2')
    nodes=action(restart(),'Расходы','expenses-edited')
    nodes=action(nodes,'Расход','saved-expense')
    if find(nodes,'Редактировать'):
        button=next((p for p in nodes if p['tap'] and p['point']==[403,2169]),None)
        if button:
            nodes=tap(button,'secondary-action')
            keyboard()
            nodes=snapshot('secondary-ready')
            if find(nodes,'Создание расхода') and find(nodes,'150([.,]0+)?'):
                nodes=action(nodes,'Сохранить','copy-expense')
            if find(nodes,'.*удалить.*'):
                nodes=action(nodes,'Нет|Отмена','keep-expense')
    action(restart(),'Кошельки','balance3')
    nodes=action(restart(),'Расходы','expenses-copies')
    if len([n for n in nodes if n['label']=='Расход'])==2:
        nodes=action(nodes,'Расход','expense-copy')
        if find(nodes,'Редактировать'):
            button=next((p for p in nodes if p['tap'] and p['point']==[105,2169]),None)
            if button:
                nodes=tap(button,'delete-copy')
                if find(nodes,'.*удалить.*'):
                    action(nodes,'Да|ОК|OK|Удалить','confirm-copy-only')
        action(restart(),'Кошельки','balance4')
    nodes=action(restart(),'Денежные перемещения','journal-filter')
    if find(nodes,'Денежные перемещения') and not home(nodes):
        button=next((p for p in nodes if p['tap'] and p['point']==[857,213]),None)
        if button:
            tap(button,'journal-tools')


def forms(nodes):
    backup(nodes)
    nodes = restart()
    nodes = record(nodes,'Доходы','800','Зарплата')
    action(restart(),'Кошельки','after-restart')
    nodes = action(restart(),'Денежные перемещения','journal')
    nodes = action(nodes,'Расход','detail-expense')
    nodes = action(nodes,'Изменить|Редактировать','edit-expense')
    nodes = action(restart(),'Расходы','history-expense')
    nodes = action(nodes,'Расход','one-expense')
    nodes = action(restart(),'Доходы','history-income')
    nodes = action(nodes,'Доход','one-income')
    edit_amount(nodes,'900','income')
    action(restart(),'Кошельки','income-balance')


def reports(nodes):
    wallet(nodes)
    nodes = record(restart(),'Расходы','300','Другое')
    nodes = record(nodes,'Расходы','700','Друзья')
    nodes = record(nodes,'Доходы','800','Зарплата')
    nodes = restart()
    nodes = action(nodes,'Отчеты|Отчёты','list')
    names = [n['label'] for n in nodes if n['tap'] and n['label']]
    assert len(names)==11, names
    for i, name in enumerate(names[:11]):
        if not find(nodes, 'Настраиваемый отчет'):
            nodes = action(restart(), 'Отчеты|Отчёты', 'list-retry')
        nodes = action(nodes, re.escape(name), 'report-'+str(i))
        if i in (0,3,7,9,10):
            button = next((p for p in nodes if p['id']=='btn_filter'),None)
            if button:
                tap(button,'filter-'+str(i))
                nodes = back('return-filter')
        if i in (1,2,5,6):
            row = find(nodes,'Зарплата|Другое')
            if row:
                tap(row,'details-'+str(i))
                nodes = back('close-detail')
            button = next((p for p in nodes if p['tap'] and p['point']==[857,213]),None)
            if button:
                tap(button,'category-tools-'+str(i))
                nodes = back('return-tools')
        if i in (7,8,9):
            nodes = action(nodes,'Месяц','month-'+str(i))
            prev = next((p for p in nodes if p['id']=='btn_prev_by_period2'),None)
            if prev:
                nodes = tap(prev,'previous-'+str(i))
        if not find(nodes,'Настраиваемый отчет') or i==0:
            nodes = back('return-'+str(i))


def panels(nodes):
    for title in ['Валюты','Настройки']:
        shell('input','swipe',550,1500,550,200,380)
        nodes = action(snapshot('menu-end'),title,'open-'+title)
        if title=='Валюты':
            nodes = back('return-currency')
    for item in ['Внешний вид','Компоненты главного меню','Язык','Настройки пользователя',
                 'Установить пароль','Напоминание','Экспорт & Импорт']:
        if not find(nodes,'Настройки пользователя'):
            break
        nodes = action(nodes,item,'settings-'+item)
        keyboard()
        nodes = back('close-'+item)
    for title in ['Бюджеты','Управление долгами','Категории','Планирование','Шаблоны']:
        nodes = action(restart(),title,'open-'+title)
        if find(nodes,title) and not home(nodes):
            add = next((p for p in nodes if p['tap'] and p['point']==[838,2158]),None)
            if add:
                nodes = tap(add,'plus-'+title)
                keyboard()
                snapshot('form-'+title)


# The folder must be a new, empty child on the disposable emulator.
# Only this folder may be selected in the system file picker.
FOLDER = 'AAA_FinStock_Lab'


def open_export(first):
    nodes = restart()
    if not home(nodes):
        return nodes
    shell('input','swipe',550,1500,550,200,380)
    menu=snapshot('menu-export')
    if not find(menu,'Настройки') and any(x['tap'] for x in menu):
        # A swipe can end before the last command on a busy emulator.
        # Retry only the scroll. Never repeat a write or an import.
        shell('input','swipe',550,1550,550,260,570)
        menu=snapshot('menu-export-retry')
    nodes = action(menu,'Настройки','open-settings')
    nodes = action(nodes,'Экспорт & Импорт','storage')
    if not first or not find(nodes,'Выберите или создайте папку.*'):
        return nodes
    shell('mkdir','-p','/sdcard/'+FOLDER)
    nodes = action(nodes,'ОК|OK','picker')
    if not find(nodes,FOLDER):
        return nodes
    if not find(nodes,'Use this folder|Использовать эту папку') or not any(
            n['id']=='breadcrumb_text' and n['label']==FOLDER for n in nodes):
        nodes = action(nodes,FOLDER,'child-directory')
    if not find(nodes,FOLDER) or not find(nodes,'Use this folder|Использовать эту папку'):
        return nodes
    nodes = action(nodes,'Use this folder|Использовать эту папку','selected-folder')
    if find(nodes,'.*'+FOLDER+'.*') and find(nodes,'.*Finance.*'):
        nodes = action(nodes,'Allow|Разрешить','confirm-folder')
        if find(nodes,'Настройки пользователя'):
            nodes = action(nodes,'Экспорт & Импорт','storage-first')
    return nodes


def read_files(stage):
    folder='/sdcard/'+FOLDER
    files=shell('find',folder,'-type','f').splitlines()
    result=[]
    newest = -1
    reports=[]
    sources=[]
    for f in sorted(files[:12]):
        if not re.fullmatch(re.escape(folder)+r'/[\w/ .()_-]+',f) or '..' in f:
            continue
        size=int(shell('stat','-c','%s',"'"+f+"'"))
        if size>2_000_000 or size<1:
            continue
        with tempfile.TemporaryDirectory() as work:
            target=Path(work,'export.bin')
            subprocess.run(['adb','pull',f,str(target)],timeout=25,check=True,capture_output=True)
            raw=target.read_bytes()
        if len(raw)!=size:
            raise RuntimeError("Export size changed")
        modified=int(shell('stat','-c','%Y',"'"+f+"'"))
        kind='other'
        if raw.startswith(bytes.fromhex('d0cf11e0a1b11ae1')):
            kind='OLE'
            if stage=='crosscheck':
                reports.append(raw)
            if stage=='xls':
                from workbook import describe
                describe(raw)
        elif raw.startswith(b'PK'):
            kind='ZIP'
        elif raw.decode('utf-8-sig','ignore').lstrip().startswith('<'):
            kind='markup'
            try:
                doc=ET.fromstring(raw)
                tags=[e.tag.split('}')[-1] for e in doc.iter()]
                vals=[e.text for e in doc.iter() if e.text]
                print('XML',doc.tag,'worksheets',tags.count('Worksheet'),'rows',tags.count('Row'),
                      'amount present',any(v in vals for v in ('125.50','125.5','125,50','125,5')),flush=True)
            except ET.ParseError:
                print('Unrecognised markup',flush=True)
        elif raw.lstrip().startswith(b'{'):
            data=json.loads(raw)
            kind='JSON'
            if data.get('version')==2:
                if stage=='crosscheck':
                    # FinancePM also leaves an extensionless JSON snapshot
                    # which can represent an empty profile after a reset.
                    if Path(f).suffix.lower()=='.data':
                        sources.append(data)
                    else:
                        print('Excluded auxiliary JSON from XLS comparison',flush=True)
                counts={k:len(data[k]) for k in ('accounts','transactions','transfers') if k in data}
                print('Snapshot', stage, counts,flush=True)
                if stage in ('debt','exchange'):
                    print('Synthetic ledger',stage,
                          [(a['name'],a['balance']) for a in data['accounts']],
                          [(t['type'],t['sum'],t.get('source'),t.get('available'))
                           for t in data['transactions']],
                          'loans',len(data.get('arrears',[])),
                          'links',len(data.get('arrear_transaction_relations',[])),flush=True)
                if (counts.get('accounts')==1 and data['accounts'][0].get('name')=='Pilot'
                        and stage in ('before','after') and modified>=newest):
                    newest=modified
                    print('Synthetic Pilot balance',stage,data['accounts'][0].get('balance'),flush=True)
                    Path(os.environ['RUNNER_TEMP'],'fixture-'+stage+'.data').write_bytes(raw)
        result.append((Path(f).suffix,kind,len(raw)))
    print('Local export files', stage,result,flush=True)
    if stage=='crosscheck':
        from workbook import reconcile
        if len(reports)!=1 or not sources:
            raise RuntimeError('Expected one XLS and a JSON export from this test')
        # The restore case also leaves sample.data (same original snapshot).
        if os.environ['SCENARIO']=='conflict':
            # Pin to exactly the original validated fixture that was imported.
            original=json.loads(Path(os.environ['RUNNER_TEMP'],'fixture-after.data').read_bytes())
            if sources[0]!=original:
                raise RuntimeError('The selected file differs from the original fixture')
        for source in sources[1:]:
            if source!=sources[0]:
                raise RuntimeError('Restoration sources differ')
        reconcile(reports[0],sources[0],os.environ['SCENARIO'])


def check_expense_export(case):
    # After replay compare the actual report with the original backup.
    if case!='conflict':
        save_export(open_export(True),'comparison')
    nodes=action(open_export(False),'Экспорт в XLS','check-xls-panel')
    if not find(nodes,'Экспорт в XLS'):
        raise RuntimeError('No XLS panel')
    action(nodes,'Экспорт','check-create-xls')
    time.sleep(2)
    read_files('crosscheck')


def save_export(nodes, stage):
    if not find(nodes,'Экспорт') or not find(nodes,'Импорт:?|Экспорт & Импорт'):
        return nodes
    nodes=action(nodes,'Экспорт','local-'+stage)
    if find(nodes, 'Денежные перемещения') and find(nodes,FOLDER):
        button=next((p for p in nodes if p['label']=='Экспорт' and p['tap']),None)
        if button:
            nodes=tap(button,'export-file-'+stage)
    if find(nodes,'.*заменить.*|.*перезаписать.*'):
        nodes=action(nodes,'ОК|OK|Да|Заменить','overwrite-lab-'+stage)
    time.sleep(2)
    read_files(stage)
    return nodes


def backup(nodes):
    wallet(nodes)
    nodes=save_export(open_export(True),'before')
    nodes=record(restart(),'Расходы','125.50','Другое',True)
    nodes=save_export(open_export(False),'after')
    nodes=open_export(False)
    nodes=action(nodes,'Экспорт в XLS','xls-panel')
    if find(nodes,'Экспорт в XLS'):
        nodes=action(nodes,'Экспорт','create-xls')
        time.sleep(2)
        read_files('xls')
    nodes=open_export(False)
    action(nodes,'Импорт','import-panel')
    paths=[Path(os.environ['RUNNER_TEMP'],'fixture-'+stage+'.data') for stage in ('before','after')]
    if not all(p.is_file() for p in paths):
        raise RuntimeError('Incomplete pair of v2 snapshots')
    else:
        snapshots=[json.loads(p.read_bytes()) for p in paths]
        if [len(d['transactions']) for d in snapshots] != [0,1]:
            raise RuntimeError('Missing expense for the second snapshot')
        d=snapshots[1]
        r=d['transactions'][0]
        acc=d['accounts'][0]
        cat=next((c for c in d['categories'] if c['id']==r['categoryId']),{})
        cur=next(c for c in d['currencies'] if c['id']==acc['currencyId'])
        print('Fixture flags',dict(direction=r['type'], source=r.get('source'),
              category_type=cat.get('type'), precision=cur['point'], available=r['available'],
              matching_wallet=r['accountId']==acc['id'], wallet_active=acc['active'],
              matching_currency=acc['currencyId']==snapshots[0]['accounts'][0]['currencyId'],
              expense=r['sum']),flush=True)
        subprocess.run(['python3','tools/compare_financepm.py',*paths],check=True)
    for p in paths:
        p.unlink(missing_ok=True)


def history_detail(kind, marker):
    title = 'Доходы' if kind=='Доход' else 'Перевод'
    nodes = action(restart(),title,marker+'-history')
    if not home(nodes):
        row=next((p for p in nodes if p['label']==kind and p['point'][1]>315),None)
        if row:
            return tap(row,marker+'-detail')
    return nodes


def copy_delete(kind, units):
    nodes=history_detail(kind,'updated')
    if not find(nodes,'Редактировать'):
        return
    copy=next((p for p in nodes if p['tap'] and p['point']==[403,2169]),None)
    if not copy:
        return
    nodes=tap(copy,'repeat')
    keyboard()
    nodes=snapshot('repeat-ready')
    if not find(nodes,'Создание дохода|Создание перевода') or not find(nodes,units+'([.,]0+)?'):
        return
    nodes=action(nodes,'Сохранить','repeat-saved')
    action(restart(),'Кошельки','balance-repeat')
    for count in ([2,1] if kind=='Перевод' else [2]):
        nodes=action(restart(),'Доходы' if kind=='Доход' else 'Перевод','remove-history')
        rows=[n for n in nodes if n['label']==kind and n['point'][1]>315]
        if len(rows)!=count or home(nodes):
            return
        nodes=tap(rows[0],'remove-detail')
        button=next((n for n in nodes if n['tap'] and n['point']==[105,2169]),None)
        if not button or not find(nodes,'Редактировать'):
            return
        nodes=tap(button,'remove-confirm')
        if not find(nodes,'.*удалить.*'):
            return
        action(nodes,'Удалить','removed')
        action(restart(),'Кошельки','balance-remove-'+str(count))


def income_series(nodes):
    wallet(nodes)
    record(restart(),'Доходы','800','Зарплата')
    action(restart(),'Кошельки','initial-income')
    edit_amount(history_detail('Доход','income'),'900','income')
    action(restart(),'Кошельки','updated-income')
    copy_delete('Доход','900')
    nodes=action(restart(),'Отчеты','list')
    nodes=action(nodes,'Настраиваемый отчет','chart')
    button=next((p for p in nodes if p['id']=='btn_filter'),None)
    if button:
        nodes=tap(button,'custom-filter')
        nodes=action(nodes,'Доходы','custom-income')
        nodes=action(nodes,'Сумма за день','custom-daily')
        shell('input','swipe',550,2090,550,850,400)
        nodes=snapshot('custom-more')
        apply=next((p for p in nodes if p['id']=='btn_check'),None)
        if apply:
            tap(apply,'custom-result')


def transfer_series(nodes):
    exchange(nodes)
    nodes=history_detail('Перевод','transfer')
    nodes=action(nodes,'Редактировать','edit-transfer')
    keyboard()
    nodes=snapshot('ready-edit-transfer')
    fields=[n for n in nodes if n['widget']=='EditText' and 650<n['point'][1]<885]
    if not find(nodes,'Редактирование перевода') or len(fields)!=2:
        return
    for field,value in zip(fields,('4150','50')):
        shell('input','tap',*field['point'])
        shell('input','keyevent','KEYCODE_MOVE_END')
        shell('input','keyevent',*['KEYCODE_DEL']*9)
        type_slowly(value)
        keyboard()
    nodes=snapshot('edited-transfer')
    if find(nodes,'4150([.,]0+)?') and find(nodes,'50([.,]0+)?'):
        action(nodes,'Сохранить','save-edited-transfer')
        action(restart(),'Кошельки','updated-transfer')
        copy_delete('Перевод','4150')
        check=action(restart(),'Кошельки','reset-balances')
        if (find(check,r'10\s*000[.,]00 ₽') and find(check,r'0[.,]00 [$]')):
            nodes=record(restart(),'Расходы','125.50','Другое')
            nodes=record(nodes,'Доходы','800','Зарплата')
            exchange(nodes,create=False)
            action(restart(),'Кошельки','combined-balances')


def new_item(title):
    nodes=action(restart(),title,'section')
    button=next((p for p in nodes if p['tap'] and p['point']==[838,2158]),None)
    if button and find(nodes,title) and not home(nodes):
        nodes=tap(button,'add')
        keyboard()
        nodes=snapshot('ready')
    return nodes


def debt_form(nodes, borrow=False):
    kind = "Взять в долг" if borrow else "Дать в долг"
    wallet(nodes)
    nodes=new_item('Управление долгами')
    if find(nodes,'Создание долга'):
        fields=[p for p in nodes if p['widget']=='EditText']
        if len(fields)>=2:
            fill(fields[0],'Demo')
            fill(fields[1],'500')
        nodes=snapshot('debt-values')
        purse=next((p for p in nodes if p['id']=='purse'),None)
        if purse:
            nodes=tap(purse,'debt-wallet')
        nodes=action(nodes,'Pilot','wallet-choice')
        direction=next((p for p in nodes if p['id']=='type_arrear'),None)
        if direction:
            nodes=tap(direction,'direction')
        nodes=action(nodes,kind,'borrow' if borrow else 'give')
        submit=next((p for p in nodes if p['id']=='btn_check'),None)
        if submit and find(nodes,'Pilot.*') and find(nodes,'500') and find(nodes,kind):
            nodes=tap(submit,'debt-save')
            nodes=action(nodes,'Demo','debt-details')
    funds=action(restart(),'Кошельки','debt-balance')
    if not find(funds,r'10\s*500[.,]00 ₽' if borrow else r'9\s*500[.,]00 ₽'):
        raise RuntimeError('Unexpected balance after loan')
    nodes=action(restart(),'Управление долгами','loan-list')
    nodes=action(nodes,'Demo','loan-after-restart')
    if not find(nodes,'Вы должны:?|Я должен:?' if borrow else 'Вам должны:') or not find(nodes,'500[.,]00 ₽'):
        raise RuntimeError('Missing loan after restart')
    nodes=action(nodes,'Погашение долга','repay')
    keyboard()
    nodes=snapshot('repay-form')
    if not find(nodes,'Pilot'):
        purse=next((p for p in nodes if p['id']=='purse'),None)
        if purse:
            nodes=action(tap(purse,'repay-wallet'),'Pilot','repay-pilot')
    field=next((p for p in nodes if p['id']=='summa' and p['widget']=='EditText'),None)
    if not field:
        raise RuntimeError('No repayment input')
    shell('input','tap',*field['point'])
    shell('input','keyevent','KEYCODE_MOVE_END')
    shell('input','keyevent',*['KEYCODE_DEL']*12)
    type_slowly('200')
    keyboard()
    nodes=snapshot('repay-values')
    submit=next((p for p in nodes if p['id']=='btn_check'),None)
    if not submit or not find(nodes,'200([.,]0+)?') or not find(nodes,'Pilot'):
        raise RuntimeError('Review repayment values')
    tap(submit,'repay-saved')
    nodes=action(restart(),'Управление долгами','after-repayment')
    nodes=action(nodes,'Demo','remaining-debt')
    balance=action(restart(),'Кошельки','after-repayment-balance')
    action(restart(),'Денежные перемещения','loan-journal')
    if borrow or os.getenv('SCENARIO')=='lend':
        if not find(nodes,'300[.,]00 ₽') or not find(balance,r'10\s*300[.,]00 ₽' if borrow else r'9\s*700[.,]00 ₽'):
            raise RuntimeError('Unexpected balance after partial repayment')
        nodes=action(restart(),'Управление долгами','loan-reopen')
        nodes=action(nodes,'Demo','borrowed')
        nodes=action(nodes,'Погашение долга','close-form')
        keyboard()
        nodes=snapshot('close-ready')
        button=next((p for p in nodes if p['id']=='btn_check'),None)
        if not button or not find(nodes,'300([.,]0+)?') or not find(nodes,'Pilot'):
            raise RuntimeError('Expected remaining amount in form')
        tap(button,'close-accepted')
        action(restart(),'Управление долгами','closed-list')
        final=action(restart(),'Кошельки','closed-balance')
        action(restart(),'Денежные перемещения','closed-journal')
        save_export(open_export(True),'debt')
        if not find(final,r'10\s*000[.,]00 ₽'):
            raise RuntimeError('Repayment did not clear the balance')
        return
    save_export(open_export(True),'debt')
    if not find(nodes,'300[.,]00 ₽') or not find(balance,r'9\s*700[.,]00 ₽'):
        raise RuntimeError('Partial repayment not confirmed')


def exchange_export(nodes):
    exchange(nodes)
    record(restart(),'Доходы','800','Зарплата')
    record(restart(),'Расходы','125.50','Другое')
    action(restart(),'Кошельки','combined-wallets')
    save_export(open_export(True),'exchange')
    nodes=action(open_export(False),'Экспорт в XLS','xls-panel')
    if find(nodes,'Экспорт в XLS'):
        action(nodes,'Экспорт','create-xls')
        time.sleep(2)
        read_files('xls')


def category_totals(nodes):
    wallet(nodes)
    record(restart(),'Расходы','300',0)
    record(restart(),'Расходы','700',1)
    action(restart(),'Кошельки','after-children')
    nodes=action(restart(),'Отчеты','all-reports')
    nodes=action(nodes,'Расходы по категориям','parent-total')
    nodes=action(nodes,'Авто','children-total')
    nodes=action(nodes,'Авто.*|Бензин|Заправка|Мойка','child-detail')
    nodes=action(restart(),'Денежные перемещения','both-children')
    if not find(nodes,r'300[.,]00 ₽') or not find(nodes,r'700[.,]00 ₽'):
        raise RuntimeError('Missing child transactions')


def currency_share(nodes):
    wallet(nodes,'Pilot','50000')
    wallet(restart(),'Euro','10')
    record(restart(),'Расходы','16999.99','Другое')
    record(restart(),'Расходы','24394.49','Друзья')
    record(restart(),'Расходы','2.27','Другое',account='Euro')
    balances=action(restart(),'Кошельки','currency-balances')
    expect_amount(balances,r'8\s*605[.,]52 ₽','RUB account')
    expect_amount(balances,r'7[.,]73 €','EUR account')
    action(restart(),'Денежные перемещения','currency-journal')
    nodes=action(restart(),'Отчеты','currency-reports')
    nodes=action(nodes,'Расходы по категориям','currency-share')
    if find(nodes,'Российский рубль') and not find(nodes,r'41[.,]07%'):
        nodes=action(nodes,'Российский рубль','rub-choice')
    expect_amount(nodes,r'41[.,]07%','RUB category share')
    expect_amount(nodes,r'100[.,]00%','EUR category share')
    shell('input','swipe',550,1800,550,550,400)
    snapshot('currency-more')
    nodes=action(restart(),'Отчеты','pie-list')
    action(nodes,'Круговая диаграмма - Расходы','currency-pie')


def previous_day(nodes):
    from datetime import datetime, timedelta
    date = find(nodes,r'\d{2}\.\d{2}\.\d{4}')
    if not date:
        raise RuntimeError('Missing transaction date')
    today = datetime.strptime(date['label'],'%d.%m.%Y')
    yesterday = today - timedelta(days=1)
    nodes = tap(date,'calendar')
    if today.month != yesterday.month:
        nodes=action(nodes,'Перейти к предыдущему месяцу|Предыдущий месяц|Previous month','prior-month')
    day=str(yesterday.day)
    target = find(nodes,day) or find(nodes,rf'.*\b{day}\b.*')
    if target:
        nodes=tap(target,'calendar-day')
        nodes=action(nodes,'OK|ОК|Ок|Готово|Выбрать|Подтвердить','calendar-accept')
    if not find(nodes,re.escape(yesterday.strftime('%d.%m.%Y'))):
        raise RuntimeError('Could not confirm yesterday')
    return nodes


def expect_amount(nodes, pattern, context):
    if not find(nodes,pattern):
        raise RuntimeError('Missing expected amount in '+context)


def expect_utilization(nodes, number):
    # Compose exposes the value and the percent sign as adjacent labels.
    labels = [p['label'].replace(' ', '') for p in nodes]
    if str(number)+'%' in labels:
        return
    if not any(a==str(number) and b=='%' for a,b in zip(labels,labels[1:])):
        raise RuntimeError('Unexpected budget utilization')


def growth(nodes):
    calculator(nodes)
    record(restart(),'Расходы','1200','Другое')
    record(restart(),'Расходы','1000','Друзья',previous=True)
    action(restart(),'Денежные перемещения','dated-journal')
    nodes=action(restart(),'Отчеты','compare-list')
    nodes=action(nodes,'Сравнение - Расходы','compare-today')
    prev=next(p for p in nodes if p['id']=='btn_prev_by_period')
    nodes=tap(prev,'compare-two-days')
    for amount in (r'1\s*000[.,]00 ₽', r'1\s*200[.,]00 ₽', r'45[.,]45%', r'54[.,]55%'):
        expect_amount(nodes,amount,'expense comparison')


def measured_expense(account, amount, route, description=None):
    # Start on the main screen. Don't mix taps, text input and closing the IME.
    nodes=restart()
    if not home(nodes):
        raise RuntimeError("Unexpected start for "+route)
    first=len(report)
    before=input_counts.copy()
    result=record(nodes,'Расходы',amount,'Другое',account=account,description=description)
    steps=[v['step'] for v in report[first:]]
    if not home(result) or not steps or steps[-1]!='save-Расходы':
        raise RuntimeError("Unconfirmed return to home for "+route)
    counts={k:v-before[k] for k,v in input_counts.items()}
    print('ROUTE',route,json.dumps(counts,sort_keys=True),'steps',','.join(steps),flush=True)
    return result


def wallet_filter_trial():
    journal=action(restart(),'Денежные перемещения','filter-before')
    expect_amount(journal,r'125[.,]50 ₽','first payment')
    expect_amount(journal,r'800[.,]00 ₽','second payment')
    tool=next((x for x in journal if x['tap'] and x['widget']=='Button'
               and x['point'][1]<270 and x['point'][0]>950),None)
    if not tool:
        raise RuntimeError("No filter menu")
    def observe(items, label):
        print("FILTER",label,[(x['label'][:60],x['id']) for x in items if x['label'] or x['id']=='btn_check'][:24],flush=True)
        return items
    nodes=observe(tap(tool,'wallet-filter'),'menu')
    by_wallet=find(nodes,'По кошельку|По кошелькам')
    if not by_wallet:
        print('FILTER unavailable, no wallet control')
        return
    nodes=observe(tap(by_wallet,'wallet-toggle'),'toggle')
    if not find(nodes,'Pilot'):
        selector=find(nodes,'Выбрать кошел[её]к|Кошел[её]к|Все кошельки|Выбрать')
        if selector:
            nodes=observe(tap(selector,'wallet-options'),'options')
    account=find(nodes,'Pilot')
    if not account:
        print('FILTER unavailable, no wallet choice')
        return
    nodes=observe(tap(account,'wallet-pick'),'pick')
    submit=next((x for x in nodes if x['id']=='btn_check' and x['tap']),None)
    if submit:
        nodes=observe(tap(submit,'wallet-checked'),'checked')
    final=observe(snapshot('wallet-result'),'result')
    if find(final,r'125[.,]50 ₽') and not find(final,r'800[.,]00 ₽'):
        print('FILTER verified Pilot only')
    else:
        print('FILTER single-wallet result unconfirmed')
        return
    # Reopen without explicitly saving a default. The observation distinguishes
    # a temporary selection from a persistent setting, without presuming either.
    after=observe(action(restart(),'Денежные перемещения','wallet-reopen'),'reopened')
    if find(after,r'125[.,]50 ₽') and find(after,r'800[.,]00 ₽'):
        print('FILTER reopened with both amounts',flush=True)
    elif find(after,r'125[.,]50 ₽') and not find(after,r'800[.,]00 ₽'):
        print('FILTER reopened with Pilot only',flush=True)
    else:
        print('FILTER reopen unconfirmed',flush=True)
    balances=action(restart(),'Кошельки','wallet-after-filter')
    expect_amount(balances,r'9\s*874[.,]50 ₽','Pilot after wallet filter')
    expect_amount(balances,r'200[.,]00 ₽','Spare after wallet filter')
    print('FILTER balances unchanged 9874.50 and 200.00',flush=True)
    measured_expense('Pilot','10','two-no-description')
    accounts=action(restart(),'Кошельки','wallet-after-quick-entry')
    expect_amount(accounts,r'9\s*864[.,]50 ₽','Pilot short entry')
    expect_amount(accounts,r'200[.,]00 ₽','Spare short entry')
    print('ROUTE quick entry verified 9864.50 and 200.00',flush=True)


def search_trial(nodes):
    wallet(nodes)
    wallet(restart(),'Spare','1000')
    measured_expense('Pilot','125.50','two-first','Metro')
    measured_expense('Spare','800','two-second','Taxi')
    accounts=action(restart(),'Кошельки','filter-wallets')
    expect_amount(accounts,r'9\s*874[.,]50 ₽','Pilot after two entries')
    expect_amount(accounts,r'200[.,]00 ₽','Spare after two entries')
    print('ROUTE balances verified 9874.50 and 200.00',flush=True)
    journal=action(restart(),'Денежные перемещения','search-journal')
    expect_amount(journal,r'125[.,]50 ₽','journal')
    expect_amount(journal,r'800[.,]00 ₽','journal')
    tool=next((x for x in journal if x['tap'] and x['widget']=='Button'
               and x['point'][1]<270 and x['point'][0]>950),None)
    if not tool:
        raise RuntimeError("No filter menu")
    nodes=tap(tool,'search-tools')
    if not find(nodes,'По тексту'):
        raise RuntimeError('No text filter')
    nodes=action(nodes,'По тексту','search-text')
    fields=[n for n in nodes if n['widget']=='EditText']
    if len(fields)!=1:
        raise RuntimeError('Expected a single search field')
    fill(fields[0],'Metro')
    nodes=snapshot('search-value')
    submit=next((x for x in nodes if x['id']=='btn_check' and x['tap']),None)
    if not submit or not find(nodes,'.*Metro.*'):
        if not find(nodes,r'.*(недоступ|интернет|повторить|полн[а-я]+ версии).*'):
            raise RuntimeError('Unconfirmed search term')
        print('TEXT input unavailable. No subscription or network enabled.',flush=True)
        wallet_filter_trial()
        return
    tap(submit,'search-apply')
    nodes=snapshot('search-filtered')
    if find(nodes,r'125[.,]50 ₽') and not find(nodes,r'800[.,]00 ₽'):
        print('Search selected the sole matching description')
    else:
        print('Description-only result unconfirmed, see search-filtered')
    action(restart(),'Кошельки','balance-after-filter')
    wallet_filter_trial()


def archive_trial(nodes):
    wallet(nodes)
    measured_expense('Pilot','125.50','one-first','Metro')
    wallet(restart(),'Spare','50')
    nodes=action(restart(),'Кошельки','original-wallets')
    expect_amount(nodes,r'9\s*874[.,]50 ₽','before rename')
    nodes=action(nodes,'Pilot','wallet-details')
    nodes=action(nodes,'Изменить|Редактировать','wallet-edit')
    field=next((n for n in nodes if n['widget']=='EditText' and n['label']=='Pilot'),None)
    if not field:
        raise RuntimeError('Expected the original wallet name before editing')
    # A focused field can select the whole current name or put the
    # cursor at the end. Write a complete, deterministic test name.
    shell('input','tap',*field['point'])
    shell('input','keyevent','KEYCODE_MOVE_END')
    shell('input','keyevent',*['KEYCODE_DEL']*8)
    type_slowly('PilotTwo')
    keyboard()
    nodes=snapshot('wallet-new-name')
    name=next((p['label'] for p in nodes if p['widget']=='EditText' and p['label']=='PilotTwo'), None)
    if name:
        action(nodes,'Сохранить|Готово','wallet-renamed')
        nodes=action(restart(),'Кошельки','after-rename')
        if not find(nodes,name):
            raise RuntimeError('Missing renamed wallet')
        expect_amount(nodes,r'9\s*874[.,]50 ₽','after rename')
        nodes=action(nodes,name,'rename-details')
        nodes=action(nodes,'Редактировать','edit-renamed')
        if find(nodes,'Отметить как не активный'):
            nodes=action(nodes,'Отметить как не активный','archive-wallet')
            action(nodes,'Сохранить','commit-archive')
    else:
        raise RuntimeError('Rename input not verified')
    current=action(restart(),'Кошельки','after-archive')
    if not find(current,'PilotTwo') or not find(current,'Spare'):
        raise RuntimeError('Expected both synthetic wallet names before export')
    print('RENAME verified PilotTwo and Spare before export', flush=True)
    action(restart(),'Денежные перемещения','after-archive-journal')


def restore_trial(nodes, conflict=False):
    # The only source is the just-created, validated one-row sample on this AVD.
    wallet(nodes)
    record(restart(),'Расходы','125.50','Другое')
    save_export(open_export(True),'after')
    path=Path(os.environ['RUNNER_TEMP'],'fixture-after.data')
    sample=json.loads(path.read_bytes())
    if (len(sample['transactions']) != 1 or sample['transactions'][0]['sum']!='125.5'
            or sample['accounts'][0]['name'] != 'Pilot'):
        raise RuntimeError('Unexpected fixture')
    if (os.getenv('RUNNER_ENVIRONMENT')!='github-hosted' or shell('getprop','ro.kernel.qemu')!='1'
            or PKG!='com.finperssaver' or shell('settings','get','global','airplane_mode_on')!='1'):
        raise RuntimeError('Requires the disposable reference test profile')
    # Drop this test installation's private data, never touch shared storage.
    if shell('pm','clear',PKG)!='Success':
        raise RuntimeError('Could not reset disposable reference profile')
    # Android clears per-application locales along with private data.
    shell('cmd','locale','set-app-locales',PKG,'--locales','ru-RU')
    nodes=start()
    if not home(nodes):
        raise RuntimeError('Expected empty Russian home screen after reset')
    nodes=action(nodes,'Кошельки','clean-wallets')
    if not find(nodes,'Кошельки') or find(nodes,'Pilot'):
        raise RuntimeError('Old profile still visible')
    nodes=open_export(True)
    if not find(nodes,'Импорт'):
        raise RuntimeError('Storage not set up')
    subprocess.run(['adb','push',str(path),'/sdcard/'+FOLDER+'/sample.data'],check=True)
    for i in ('first','again'):
        if i=='again' and conflict:
            record(restart(),'Доходы','800','Зарплата')
            extra=action(restart(),'Кошельки','intermediate-wallets')
            expect_amount(extra,r'10\s*674[.,]50 ₽','before conflict')
        nodes=action(open_export(False),'Импорт',i+'-import')
        nodes=action(nodes,'Укажите файл',i+'-choose')
        if not find(nodes,r'sample[.]data') and find(nodes,FOLDER):
            nodes=action(nodes,FOLDER,i+'-open-folder')
        nodes=action(nodes,r'sample[.]data',i+'-select')
        if not find(nodes,'.*sample[.]data') or not find(nodes,'Импорт'):
            raise RuntimeError("Import path not confirmed: "+i)
        button=next((p for p in nodes if p['id']=='import_data'),None)
        if not button:
            raise RuntimeError("Import path not confirmed: "+i)
        nodes=tap(button,i+'-read')
        if find(nodes,'.*(?:импорт|замен|перезапис|восстанов).*'):
            nodes=action(nodes,'Да|ОК|OK|Продолжить|Восстановить',i+'-confirm')
        time.sleep(2)
        snapshot(i+'-result')
        balance=action(restart(),'Кошельки',i+'-wallets')
        journal=action(restart(),'Денежные перемещения',i+'-journal')
        if conflict and i=='again':
            print('REPLAY ending amounts', [v['label'] for v in balance if '₽' in v['label']],
                  [v['label'] for v in journal if '₽' in v['label']],flush=True)
            if find(journal,r'.*800[.,]00 ₽.*'):
                raise RuntimeError('Intermediate income is still visible')
        expect_amount(balance,r'9\s*874[.,]50 ₽',i+' wallet')
        amounts=[p['label'] for p in journal if p['label'].endswith('₽')]
        if len(amounts)!=1 or not find(journal,r'125[.,]50 ₽'):
            raise RuntimeError('Expected exactly one expense after '+i+' import')
        print('REPLAY verified',i,'balance 9874.50, one expense 125.50',flush=True)


def calculator(nodes):
    wallet(nodes)
    nodes=action(restart(),'Расходы','expense-calculator',True)
    keyboard()
    nodes=snapshot('before-calculator')
    amount=find(nodes,'Сумма')
    key=next(p for p in nodes if p['tap'] and p['point'][0]>850 and
             abs(p['point'][1]-amount['point'][1])<45)
    nodes=tap(key,'calculator')
    for index,key in enumerate(['1','2','5',r'÷|/|:','0','=']):
        if index==3 and not find(nodes,key):
            break
        nodes=action(nodes,key,'calc-'+str(index))
    balance=action(restart(),'Кошельки','after-calculator')
    expect_amount(balance,r'10\s*000[.,]00 ₽','calculator cancellation')


def budget_form(nodes):
    wallet(nodes)
    nodes=new_item('Бюджеты')
    nodes=action(nodes,'Бюджет по кошельку','budget-account')
    keyboard()
    nodes=snapshot('budget-fields')
    nodes=action(nodes,'Тип бюджета','budget-types')
    nodes=action(nodes,'.*месяц.*|Ежемесячный|Месячный','monthly')
    keyboard()
    nodes=snapshot('budget-monthly')
    if find(nodes,'Кошел[её]к:?|По кошельку|Кошельки:?|Выберите кошел[её]к'):
        nodes=action(nodes,'Кошел[её]к:?|По кошельку|Кошельки:?|Выберите кошел[её]к','budget-wallet')
        nodes=action(nodes,'Pilot.*','pilot')
        nodes=action(nodes,'Готово','budget-selected')
    fields=[n for n in nodes if n['widget']=='EditText']
    if len(fields)>=2 and find(nodes,'Сумма'):
        y=find(nodes,'Сумма')['point'][1]
        fill(min(fields,key=lambda p:abs(p['point'][1]-y)),'1000')
        nodes=snapshot('limit')
        if find(nodes,r'1\s*000([.,]0+)?'):
            action(nodes,'Сохранить','budget-save')
            record(restart(),'Расходы','600','Другое')
            progress=action(restart(),'Бюджеты','partial-limit')
            expect_utilization(progress,60)
            expect_amount(progress,r'400[.,]00 ₽','remaining amount')
            record(restart(),'Расходы','500','Другое')
            nodes=action(restart(),'Бюджеты','over-limit')
            expect_utilization(nodes,110)
            expect_amount(nodes,r'-100[.,]00 ₽','overdraft')
            action(nodes,'Бюджет','budget-detail')
    if not any(r['step']=='over-limit' for r in report):
        raise RuntimeError('No evidence of exceeding the limit')
    nodes=new_item('Планирование')
    nodes=action(nodes,'Без повторения','periods')
    nodes=action(nodes,'Ежемесячно','monthly-plan')
    nodes=new_item('Шаблоны')
    nodes=action(nodes,'Тип транзакции','operation-kinds')
    action(nodes,'Расход','expense-template')


if __name__ == '__main__':
    initial = start()
    if not home(initial):
        raise SystemExit('Home screen differs from the baseline. Inspect launch observations.')
    # Each scenario starts from a separate empty emulator.
    suites={'conflict':lambda n: restore_trial(n,True),'search':search_trial,'archive':archive_trial,
            'forms':currency_share,'reports':growth,'calculator':calculator,'restore':restore_trial,
            'category_totals':category_totals,'borrow':lambda n: debt_form(n, borrow=True),
            'settings':budget_form,'exchange_export':exchange_export,'backup':backup,'debt':debt_form,'lend':debt_form,
            'income_series':income_series,'transfer_series':transfer_series,
            'combined':forms,'report_matrix':reports,'expense':expense_cycle,'panels':panels}
    suites[os.environ['SCENARIO']](initial)
    if os.environ['SCENARIO'] in ('search','archive','conflict'):
        check_expense_export(os.environ['SCENARIO'])
    from evidence import observed
    checks = observed(report)
    print("Recorded views",len(report),checks)
    if os.environ['SCENARIO']=='report_matrix' and not all('opened-'+str(i) in checks for i in range(1,12)):
        raise SystemExit('Not all 11 report screens confirmed')
