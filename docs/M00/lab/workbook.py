"""Inspect a synthetic legacy workbook only on the disposable runner."""
import os
from pathlib import Path
import subprocess
import sys
import tempfile


def describe(raw):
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
        book.release_resources()
