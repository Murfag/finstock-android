"""Compare all four pairs from CashPdfCheck on the local Android 16 emulator."""
from pathlib import Path
import sys
from openpyxl import load_workbook
from pypdf import PdfReader


def compact(value):
    return "".join(value.split())


def verify(folder, name, amounts):
    prefix = folder / ("branch-" + name)
    pages = PdfReader(prefix.with_suffix(".pdf")).pages
    assert len(pages) == 1, name
    text = compact(pages[0].extract_text())
    book = load_workbook(prefix.with_suffix(".xlsx"), read_only=True)
    try:
        headings = ["Итоги", "Остатки по счетам", "Движения по счетам", "По группам"]
        assert book.sheetnames == ["Описание"] + headings
        totals, balances, moves, groups = [list(book[s].values)[1:] for s in headings]
        assert compact(totals[0][1]) in text.split("Дата")[0]
        assert [r[2] for r in totals[1:]] == [sum(amounts), 0, 0, 0]
        assert [r[2] for r in balances] == [10000, 9615, 0, 83]
        assert sorted(-r[2] for r in moves) == amounts
        assert sorted(r[2] for r in groups) == amounts
        assert len({r[3] for r in moves if r[3]}) == len(amounts)
        # Text order on the tested Android renderer is date, value, label, ID.
        expected = ""
        for section, rows in zip(headings, [totals[1:], balances, moves, groups]):
            expected += compact(section)
            for day, label, amount, doc in rows:
                assert day == "2026-03-14"
                expected += day + f"{amount:.2f}" + compact(label) + (doc or "")
        assert text.endswith(expected), name
        print(name, sum(amounts), "RUB, all rows match")
    finally:
        book.close()


if __name__ == "__main__":
    if not __debug__:
        raise SystemExit("Run without -O")
    folder = Path(sys.argv[1])
    for key, values in [("all", [40, 60, 300]), ("business", [40, 300]),
                        ("after", [40]), ("moved", [300])]:
        verify(folder, key, values)
