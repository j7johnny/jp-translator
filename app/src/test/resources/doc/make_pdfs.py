#!/usr/bin/env python3
"""產生 DocPdfTest 用的測試 PDF（需要 reportlab）。用法：python3 make_pdfs.py <輸出資料夾>

日文的幾個檔用的是 PDF 內建名稱的 CID 字型（HeiseiMin-W3 等），檔案裡沒有內嵌字型，
文字靠預先定義的 CMap（UniJIS-UCS2-H、90ms-RKSJ-H）對回 Unicode——日文 PDF 很常見的做法。
"""
import sys
from reportlab.lib.pagesizes import A5
from reportlab.lib.pdfencrypt import StandardEncryption
from reportlab.pdfbase import pdfmetrics
from reportlab.pdfbase.cidfonts import CIDFont, UnicodeCIDFont
from reportlab.pdfgen import canvas

out = sys.argv[1]
W, H = A5


def new(name, **kw):
    c = canvas.Canvas(f"{out}/{name}", pagesize=A5, pageCompression=1, invariant=1, **kw)
    c.setTitle("")
    return c


# 1. 英文：每頁有頁首（書名）和頁碼；段落開頭縮排；行尾有被切開的字（pa- / tient）
def latin(name, **kw):
    c = new(name, **kw)
    for page in range(3):
        c.setFont("Helvetica", 9)
        c.drawString(50, H - 30, "The Quiet Harbor")
        c.setFont("Times-Roman", 11)
        y = H - 70
        paragraphs = [
            ["Chapter %d" % (page + 1)],
            ["    The ferry left the harbor a little after dawn, and nobody on",
             "the pier bothered to wave. It was that kind of morning: grey, pa-",
             "tient, and entirely without ceremony."],
            ["    Mika counted the gulls instead. There were nine of them on",
             "page %d of her notebook already." % (page + 1)],
        ]
        for paragraph in paragraphs:
            for line in paragraph:
                x = 50
                if line.startswith("    "):
                    x, line = 66, line.strip()
                c.drawString(x, y, line)
                y -= 14
        c.setFont("Helvetica", 9)
        c.drawCentredString(W / 2, 30, str(page + 1))
        c.showPage()
    c.save()


latin("latin.pdf")
# 要輸入密碼才能開
latin("locked.pdf", encrypt=StandardEncryption("open-sesame", ownerPassword="owner", strength=128))
# 不用密碼就能開，只是限制列印、複製（很多公家機關的 PDF 是這樣）
latin("restricted.pdf", encrypt=StandardEncryption("", ownerPassword="owner", canPrint=0, canCopy=0, strength=128))

# 2. 日文橫排：沒有內嵌字型，靠預先定義的 CMap
pdfmetrics.registerFont(UnicodeCIDFont("HeiseiMin-W3"))  # UniJIS-UCS2-H
pdfmetrics.registerFont(CIDFont("HeiseiKakuGo-W5", "90ms-RKSJ-H"))  # Shift_JIS 的字碼
c = new("ja_cid.pdf")
c.setFont("HeiseiMin-W3", 11)
y = H - 60
for line in ["　吾輩は猫である。名前はまだ無い。どこで生れたかとんと見当が",
             "つかぬ。何でも薄暗いじめじめした所でニャーニャー泣いていた事だ",
             "けは記憶している。",
             "　吾輩はここで始めて人間というものを見た。"]:
    c.drawString(40, y, line)
    y -= 16
c.setFont("HeiseiKakuGo-W5-90ms-RKSJ-H", 11)
c.drawString(40, y, "　しかもあとで聞くとそれは書生という種族であったそうだ。".encode("cp932").decode("latin-1"))
c.showPage()
c.save()

# 3. 日文直排：有頁首、頁碼、注音（わがはい）
pdfmetrics.registerFont(UnicodeCIDFont("HeiseiMin-W3", isVertical=True))
pdfmetrics.registerFont(UnicodeCIDFont("HeiseiKakuGo-W5"))
pages = [
    ["　吾輩は猫である。名前はまだ無い。どこで生れたかとんと", "見当がつかぬ。何でも薄暗いじめじめした所でニャーニャー", "泣いていた事だけは記憶している。",
     "　吾輩はここで始めて人間というものを見た。しかもあとで", "聞くとそれは書生という人間中で一番獰悪な種族であったそ", "うだ。", "「これは何だ」", "　と書生が言った。"],
    ["　この書生というのは時々我々を捕えて煮て食うという話で", "ある。しかしその当時は何という考もなかったから別段恐し", "いとも思わなかった。"],
    ["　ただ彼の掌に載せられてスーと持ち上げられた時何だかフ", "ワフワした感じがあったばかりである。"],
]
c = new("ja_vertical.pdf")
for n, columns in enumerate(pages):
    c.setFont("HeiseiKakuGo-W5", 8)
    c.drawString(40, H - 28, "吾輩は猫である")
    x = W - 50
    for column in columns:
        c.setFont("HeiseiMin-W3", 12)
        c.drawString(x, H - 50, column)
        x -= 22
    if n == 0:
        c.setFont("HeiseiMin-W3", 6)
        c.drawString(W - 50 + 10, H - 50 - 12, "わがはい")
    c.setFont("HeiseiKakuGo-W5", 8)
    c.drawCentredString(W / 2, 24, str(n + 1))
    c.showPage()
c.save()

# 4. 沒有文字（掃描的 PDF 就是這樣：整頁只有圖）
c = new("no_text.pdf")
c.rect(60, 60, W - 120, H - 120, fill=1)
c.showPage()
c.save()


# 5. 分成左右兩欄（論文、雜誌的排法）：有橫跨兩欄的大標題、頁首、頁碼，三頁，段落會跨欄、跨頁。
#    columns.pdf 照閱讀順序寫（先左欄再右欄）；columns_shuffled.pdf 同樣的版面但每一行寫進檔案的順序是亂的
#    （有些排版軟體會這樣），要靠位置排回來。正確答案寫在 columns.expected.txt，一行一段。
def columns():
    sentences = [
        "The ferry left the harbor a little after dawn.",
        "Nobody on the pier bothered to wave.",
        "It was that kind of morning: grey, patient, and entirely without ceremony.",
        "Mika counted the gulls instead of the passengers.",
        "There were nine of them, which seemed like too many for such a small boat.",
        "She wrote the number in her notebook and underlined it twice.",
    ]
    font, size, lead, width = "Times-Roman", 10, 13, 160
    starts = [40, W - 40 - width]
    title = "A Study of Quiet Harbors"
    expected, ops = [title], []

    def furniture(page):
        ops.append((page, 8, 40, H - 30, "Two Column Journal"))
        ops.append((page, 8, W / 2 - 4, 30, str(page)))

    furniture(1)
    ops.append((1, 18, 40, H - 65, title))
    page, col, y = 1, 0, H - 95
    for i in range(30):
        text = " ".join(sentences[(i * 5 + k * (i % 4 + 1)) % len(sentences)] for k in range(2 + i * 3 % 5))
        expected.append(text)
        lines, cur = [], ""
        for word in text.split(" "):
            limit = width - (14 if not lines else 0)
            if cur and pdfmetrics.stringWidth(cur + " " + word, font, size) > limit:
                lines.append(cur)
                cur = word
            else:
                cur = (cur + " " + word).strip()
        lines.append(cur)
        for n, text_line in enumerate(lines):
            if y < 55:
                col += 1
                if col == 2:
                    col, page = 0, page + 1
                    furniture(page)
                y = H - 95 if page == 1 else H - 55
            ops.append((page, size, starts[col] + (14 if n == 0 else 0), y, text_line))
            y -= lead
    with open(f"{out}/columns.expected.txt", "w", encoding="utf-8") as f:
        f.write("\n".join(expected) + "\n")
    for name, shuffled in (("columns.pdf", False), ("columns_shuffled.pdf", True)):
        c = new(name)
        for p in range(1, page + 1):
            mine = [op for op in ops if op[0] == p]
            if shuffled:
                mine = [mine[(k * 37 + 11) % len(mine)] for k in range(len(mine))] if len(mine) % 37 else mine[::-1]
            for _, s, x, yy, t in mine:
                c.setFont(font, s)
                c.drawString(x, yy, t)
            c.showPage()
        c.save()


columns()
