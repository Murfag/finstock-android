"""K08 desktop interoperability test only. Uses synthetic fixtures, no network."""
import base64
import json
import secrets
from email import policy
from email.message import EmailMessage
from email.parser import BytesParser
from io import BytesIO

import fitz
from cryptography.exceptions import InvalidTag
from cryptography.hazmat.primitives.ciphers.aead import AESGCM
from openpyxl import Workbook, load_workbook
from reportlab.pdfbase import pdfmetrics
from reportlab.pdfbase.ttfonts import TTFont
from reportlab.pdfgen.canvas import Canvas

profile = {
    "Счёт ИП, коп.": 4950000, "Карта, коп.": 1150000, "Прибыль, коп.": 300000,
    "Рулоны": 1, "Пакеты": 0, "Долг, коп.": 0, "Оплаты": 2, "Признания": 1,
}
links = {"sale": "S-001", "payments": [["P1", 200000], ["P2", 400000]], "stock": ["R2"]}
data = {"version": 1, "metrics": profile, "links": links}

# XLSX is a report, not a backup.
workbook = Workbook()
sheet = workbook.active
sheet.title = "К08"
sheet.append(["Показатель", "Значение"])
for name, value in profile.items():
    sheet.append([name, value])
payment_sheet = workbook.create_sheet("Платежи")
for pid, amount in links["payments"]:
    payment_sheet.append([links["sale"], pid, amount])
xlsx = BytesIO()
workbook.save(xlsx)
xlsx.seek(0)
book = load_workbook(xlsx, data_only=True)
assert dict(list(book["К08"].values)[1:]) == profile
assert list(book["Платежи"].values) == [("S-001","P1",200000),("S-001","P2",400000)]
print("PASS XLSX: numbers, Unicode and payment links")

pdfmetrics.registerFont(TTFont("DV", "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf"))
pdf = BytesIO()
canvas = Canvas(pdf)
canvas.setFont("DV", 12)
rows = [f"{name} = {value}" for name, value in profile.items()]
for i, line in enumerate(rows):
    canvas.drawString(40, 750 - 20*i, line)
canvas.save()
with fitz.open(stream=pdf.getvalue(), filetype="pdf") as doc:
    assert doc[0].get_text().splitlines() == rows
print("PASS PDF: all eight metrics")

# One-time in-memory key models an independently transferred recovery key.
key = AESGCM.generate_key(bit_length=256)
nonce = secrets.token_bytes(12)
payload = json.dumps(data, ensure_ascii=False).encode()
header = b"pilot-v1"
blob = nonce + AESGCM(key).encrypt(nonce, payload, header)
def restore(key_bytes, raw):
    return json.loads(AESGCM(key_bytes).decrypt(raw[:12], raw[12:], header))
assert restore(key, blob) == data
for test_key, raw in [(AESGCM.generate_key(bit_length=256), blob), (key, blob[:-1])]:
    try:
        restore(test_key, raw)
    except InvalidTag:
        continue
    raise AssertionError("Invalid backup accepted")
print("PASS backup: fresh reader, wrong key and truncation")

msg = EmailMessage(policy=policy.SMTP)
msg["From"] = "demo@example.invalid"
msg["To"] = "demo@example.invalid"
msg["Subject"] = "Тест резервной копии"
msg.set_content("Учебный профиль")
msg.add_attachment(blob, maintype="application", subtype="octet-stream", filename="test.bin")
request = {"raw": base64.urlsafe_b64encode(msg.as_bytes()).decode()}
decoded = BytesParser(policy=policy.default).parsebytes(base64.urlsafe_b64decode(request["raw"]))
assert restore(key, next(decoded.iter_attachments()).get_payload(decode=True)) == data
print("PASS Gmail draft encoding: attachment round trip, no API calls")
