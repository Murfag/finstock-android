"""Generate the synthetic Calc fixture only. No user spreadsheets are opened."""
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory
from zipfile import ZipFile, ZIP_DEFLATED
import openpyxl


def main():
    directory = Path(__file__).resolve().parents[1] / 'app/src/test/resources/editor'
    with TemporaryDirectory() as work:
        root = Path(work)
        book = openpyxl.load_workbook(directory / 'inline.xlsx')
        book['Описание']['A1'] = 'FinStock-16.2'
        book['Sample']['D3'] = '∅'
        book.save(root / 'calc.xlsx')
        book.close()
        target = root / 'out'
        target.mkdir()
        subprocess.run(['soffice', '-env:UserInstallation=' + (root/'profile').as_uri(),
                        '--headless', '--norestore', '--nodefault', '--nolockcheck',
                        '--convert-to', 'xlsx', '--outdir', target, root/'calc.xlsx'],
                       check=True, timeout=180)
        with ZipFile(target/'calc.xlsx') as source, ZipFile(directory/'calc.xlsx', 'w', ZIP_DEFLATED) as out:
            for name in source.namelist():
                # Keep worksheet and print metadata but exclude workstation/account details.
                if name == 'docProps/core.xml':
                    out.writestr(name, '<cp:coreProperties xmlns:cp="http://schemas.openxmlformats.org/package/2006/metadata/core-properties"/>')
                else:
                    out.writestr(name, source.read(name))


if __name__ == '__main__':
    main()
