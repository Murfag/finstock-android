"""Offline advisory check of two FinStock packages. Does not install either APK."""
import argparse
from dataclasses import dataclass
import hashlib
from pathlib import Path
import re
import shutil
import subprocess
import sys

from check_release import verify

PACKAGE = "io.finstock.pilot"


@dataclass(frozen=True)
class Package:
    code: int
    name: str
    cert: str
    digest: str
    debuggable: bool


def sdk(tool, *args):
    exe = shutil.which(tool)
    if not exe:
        raise ValueError(f"Добавьте Android SDK Build Tools в PATH. Нет {tool}")
    return subprocess.run([exe, *args], check=True, stdout=subprocess.PIPE,
                          encoding="utf-8", errors="replace", timeout=90).stdout


def package(file, *, candidate):
    file = Path(file).resolve(strict=True)
    tag = sdk("aapt", "dump", "badging", file)
    props = dict(re.findall(r"(\w+)='([^']*)'", tag.splitlines()[0]))
    if props.get("name") != PACKAGE:
        raise ValueError("Неверное имя пакета")
    if candidate and not re.search(r"^sdkVersion:'34'$", tag, re.MULTILINE):
        raise ValueError("Проверьте минимальную версию Android")
    output = sdk("apksigner", "verify", "--print-certs", file)
    signers = re.findall(r"^Signer #\d+ certificate SHA-256 digest: ([0-9a-f]{64})$", output, re.MULTILINE)
    if len(signers) != 1:
        raise ValueError("Для этой поставки ожидается один сертификат")
    if candidate:
        sdk("zipalign", "-c", "-P", "16", "4", file)
    digest = verify(file) if candidate else hashlib.sha256(file.read_bytes()).hexdigest()
    return Package(int(props["versionCode"]), props["versionName"], signers[0], digest,
                   "application-debuggable" in tag)


def compare(old, new):
    if old.cert != new.cert:
        raise ValueError("Сертификаты различаются. Не удаляйте прежнюю установку.")
    if new.code <= old.code:
        raise ValueError("Код обновления должен быть больше установленного")
    if new.debuggable and not old.debuggable:
        raise ValueError("Отладочная сборка поверх рабочей запрещена")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("candidate")
    parser.add_argument("--previous")
    parser.add_argument("--sha256")
    args = parser.parse_args()
    new = package(args.candidate, candidate=True)
    print(f"FinStock {new.name} ({new.code})")
    print("SHA-256", new.digest)
    print("Сертификат SHA-256", new.cert)
    if args.sha256 and new.digest != args.sha256.lower():
        raise ValueError("Контрольная сумма не совпала")
    if new.debuggable:
        print("Отладочная сборка. Только для испытаний с вымышленными данными.")
    if args.previous:
        compare(package(args.previous, candidate=False), new)
        print("Сертификат совпадает, код версии увеличен. Проверьте миграцию на копии.")
    else:
        print("Совместимость с предыдущей установкой не проверялась.")


if __name__ == "__main__":
    try:
        main()
    except (ValueError, KeyError, OSError, subprocess.SubprocessError) as err:
        sys.exit(f"Проверка остановлена. {err}")
