"""Sign one locally built FinStock release. Never generates, exports or uploads keys."""
import argparse
import getpass
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile

from check_release import verify
from verify_update import compare, package, sdk

ROOT = Path(__file__).resolve().parents[1]
UNSIGNED = ROOT / 'app/build/outputs/apk/release/app-release-unsigned.apk'


def outside_repo(path):
    resolved = path.expanduser().resolve()
    if resolved.is_relative_to(ROOT):
        raise ValueError("Хранилище ключа и итоговый файл должны находиться вне репозитория")
    return resolved


def run_signer(key, alias, apk, target):
    signer = shutil.which("apksigner")
    if not signer:
        raise ValueError("Добавьте Android SDK Build Tools в PATH")
    if not sys.stdin.isatty():
        raise ValueError("Для ввода пароля нужен локальный терминал")
    password = getpass.getpass("Пароль PKCS12 (ввод скрыт) ")
    if not password or any(x in password for x in "\r\n"):
        raise ValueError("Не задан пароль")
    # Standard input only. No password in argv, environment, temporary files or logs.
    subprocess.run([signer, "sign", "--ks", key, "--ks-key-alias", alias,
                    "--ks-type", "PKCS12", "--ks-pass", "stdin", "--key-pass", "stdin",
                    "--v4-signing-enabled", "false", "--out", target, apk],
                   input=((password+"\n")*2).encode(), check=True, timeout=120)


def publish(source, output):
    # A same-volume hard link either publishes a complete file or fails.
    # An existing release must never be truncated, even by concurrent signers.
    os.link(source, output)


def prepare(key, alias, output, previous, revision, digest):
    key, output = outside_repo(key), outside_repo(output)
    if not key.is_file() or not alias.strip():
        raise ValueError("Нужны локальное хранилище PKCS12 и имя ключа")
    if output.suffix.lower() != '.apk' or output.exists():
        raise ValueError("Укажите новое имя APK")
    old = package(previous, candidate=False) if previous else None
    if old and old.debuggable:
        raise ValueError("Пробная сборка не является предыдущим выпуском владельца")
    with tempfile.TemporaryDirectory(dir=output.parent) as temp:
        unsigned, signed = Path(temp)/"input.apk", Path(temp)/"signed.apk"
        shutil.copyfile(UNSIGNED, unsigned)
        if verify(unsigned, revision) != digest.lower():
            raise ValueError("Контрольная сумма исходного APK не совпала")
        manifest = sdk("aapt", "dump", "badging", unsigned)
        if not manifest.startswith("package: name='io.finstock.pilot' ") or "application-debuggable" in manifest:
            raise ValueError("Ожидается локальная сборка release приложения FinStock")
        run_signer(key, alias, unsigned, signed)
        new = package(signed, candidate=True)
        if new.debuggable or verify(signed, revision) != new.digest:
            raise ValueError("Проверка выпуска не пройдена")
        if old:
            compare(old, new)
        publish(signed, output)
    return new


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--keystore", required=True, type=Path)
    parser.add_argument("--alias", default="finstock")
    parser.add_argument("--output", required=True, type=Path)
    parser.add_argument("--sha256", required=True)
    choice = parser.add_mutually_exclusive_group(required=True)
    choice.add_argument("--first", action="store_true")
    choice.add_argument("--previous", type=Path)
    args = parser.parse_args()
    revision = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=ROOT, text=True).strip()
    if subprocess.check_output(["git", "status", "--porcelain", "--", "app", "gradle", "*.gradle", "gradle.properties"], cwd=ROOT):
        raise ValueError("Перед выпуском нужна чистая ревизия исходников приложения")
    result = prepare(args.keystore, args.alias, args.output, args.previous, revision, args.sha256)
    print(f"FinStock {result.name} ({result.code})")
    print("Сертификат SHA-256", result.cert)
    print("SHA-256", result.digest)


if __name__ == "__main__":
    try:
        main()
    except (ValueError, KeyError, OSError, subprocess.SubprocessError) as error:
        sys.exit(f"Выпуск остановлен. {error}")
