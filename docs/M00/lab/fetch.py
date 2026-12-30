"""Only verified, unmodified public editions. Do not retain or redistribute binaries."""
import hashlib
import html
import io
import re
import subprocess
import sys
import zipfile
from pathlib import Path
from urllib.parse import urlparse

CERT = "929b8bba0510c2e52fd108d24603c32f92d34faa30227543445f284001bc315e"
STAMP = "3257d599a49d2c961a471ca9843f59d341a405884583fc087df4237b733bbd6d"
DIGESTS = {
    "FinancePM-4.1.3.apk": "3950804be530fc5657df9d3bb3f89dee1f1d4906b4df2ec7796033f7cb7d693d",
    "config.x86.apk": "07992d211642022d9f6a132e31321d1528103688b9141706bf5c28b060721247",
    "config.xxhdpi.apk": "f5748e222c9da3680b630953a05fa969f6c9eacb8ad68597811e4150f21913a0",
    "config.armeabi_v7a.apk": "d70d28e7f5c0d1dd6fce67b2839e686facedef559ff4852aff8d6e6fc6e117f4",
    "config.arm64_v8a.apk": "815c60f3a8094d0bb9dc1120fe3e50a32639b3db4517986f01d722890bc606cd",
    "FinancePM-3.5.27.apk": "b9d40bee82a0580c985664101245061893aeab0c9c857351335fc8f76b1b7310",
}
OLD = 'https://pool.apk.aptoide.com/apps/com-finperssaver-208-70177396-8a374dc402a8deaa64426b076a4f6072.apk'


def download(url):
    if urlparse(url).hostname not in ("finance-manager.apk.cafe", "apk.cafe", "pool.apk.aptoide.com",
                                     "finance-manager.apkcafe.fr", "apkcafe.fr"):
        raise ValueError("Unexpected link")
    return subprocess.check_output(["curl", "-fsSL", "--proto", "=https", "--max-time", "50",
                                    "--max-filesize", "40000000", "--retry", "1", url])


def verify(path, data):
    if hashlib.sha256(data).hexdigest() != DIGESTS[path.name]:
        raise ValueError("Unrecognised binary")
    path.write_bytes(data)
    cert = subprocess.check_output(["apksigner", "verify", "--verbose", "--print-certs", path], text=True)
    package = subprocess.check_output(["aapt", "dump", "badging", path], text=True).splitlines()[0]
    legacy = path.name == "FinancePM-3.5.27.apk"
    if ("Signer #1 certificate SHA-256 digest: " + CERT not in cert or "Number of signers: 1" not in cert
            or not package.startswith("package: name='com.finperssaver' versionCode='" + ("208" if legacy else "265") + "'")
            or (not legacy and ("Verified for SourceStamp: true" not in cert or STAMP not in cert))):
        raise ValueError("Unexpected signing or package metadata")
    print("Verified", path.name, DIGESTS[path.name], flush=True)


def extract(root, raw):
    with zipfile.ZipFile(io.BytesIO(raw)) as z:
        if (len(z.infolist()) != 5 or set(z.namelist()) != set(DIGESTS) - {"FinancePM-3.5.27.apk"}
                or sum(f.file_size for f in z.infolist()) > 24000000):
            raise ValueError("Unexpected archive")
        for name in z.namelist():
            verify(root / name, z.read(name))


if __name__ == "__main__":
    root = Path(sys.argv[1])
    root.mkdir(mode=0o700)
    for site in ("finance-manager.apk.cafe", "finance-manager.apkcafe.fr"):
        try:
            print("Reading version listing", site, flush=True)
            page = download("https://" + site + "/download/latest").decode()
            match = re.search(r'href="(https://[^/]+/go/\?file_id=3567728[^"]+)"', page)
            if not match:
                raise OSError("Version unavailable")
            print("Downloading verified edition from link", flush=True)
            link = html.unescape(match[1])
            try:
                raw = download(link)
            except subprocess.CalledProcessError:
                print("Download unavailable for", urlparse(link).hostname, flush=True)
                raise
            if not raw.startswith(b"PK"):
                raise OSError("Not an archive")
        except (OSError, subprocess.CalledProcessError):
            continue
        extract(root, raw)
        break
    else:
        print("::warning::4.1.3 unavailable on this host")
    try:
        old = download(OLD)
    except subprocess.CalledProcessError:
        print("::warning::3.5.27 unavailable on this host")
    else:
        verify(root / "FinancePM-3.5.27.apk", old)
    if not list(root.glob("*.apk")):
        raise SystemExit("No verified candidate")
