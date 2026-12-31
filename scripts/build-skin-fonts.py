#!/usr/bin/env python3
"""把「換個包裝」四種風格的標題字體裁成子集，放進 app/src/main/res/font，並產生 SkinGlyphs.kt。

App 的介面文字改了、標題出現新的字時重跑一次。沒重跑也不會壞：標題裡有字體沒有的字，整句會改用系統字體。

用法（要先 pip install fonttools；字體檔從 https://github.com/google/fonts 的 ofl/ 下載到同一個資料夾）：
    python3 scripts/build-skin-fonts.py <放字體的資料夾>
需要：ReggaeOne-Regular.ttf、KaiseiTokumin-ExtraBold.ttf、YujiBoku-Regular.ttf、WDXLLubrifontTC-Regular.ttf
"""
import re
import sys
from pathlib import Path

from fontTools import subset
from fontTools.pens.transformPen import TransformPen
from fontTools.pens.ttGlyphPen import TTGlyphPen
from fontTools.ttLib import TTFont

ROOT = Path(__file__).resolve().parent.parent
MAIN = ROOT / "app/src/main"
SRC = MAIN / "java/tw/jptranslator"
OUT = MAIN / "res/font"

# 常數名稱 → （來源檔、輸出的資源名稱、字體的新名字）。OFL 允許裁切與改名後散布，授權全文在 docs/fonts/
FONTS = {
    "MANGA": ("ReggaeOne-Regular.ttf", "skin_manga", "RiceBall Manga"),
    "AIZOME": ("KaiseiTokumin-ExtraBold.ttf", "skin_aizome", "RiceBall Aizome"),
    "SUMI": ("YujiBoku-Regular.ttf", "skin_sumi", "RiceBall Sumi"),
    "TILE": ("WDXLLubrifontTC-Regular.ttf", "skin_tile", "RiceBall Tile"),
}

# 日文字體沒有台灣的字形，但有同一個字的日文寫法（只差一兩筆）：借來用，標題才不會整句退回系統字體
VARIANTS = dict(zip(
    "內錄說步每查黃溫狀值產絕緣晚寬稅腳額顏靜清戶啟",
    "内録説歩毎査黄温状値産絶縁晩寛税脚額顔静清戸啓",
))

# 日文字體沒有、但拼得出來的字：左右兩邊各用哪個字、左邊佔多寬。「糰」是 App 名字裡的字，一定要有
COMPOSE = {"糰": ("米", "團", 0.40)}


def ui_chars() -> list[str]:
    """介面上會出現的字：Kotlin 的字串常值和 strings.xml。"""
    text = ""
    for f in sorted(SRC.rglob("*.kt")):
        # 字表自己、狀聲詞對照表（只疊在漫畫上，不會是標題）不算
        if f.name in ("SkinGlyphs.kt", "SoundWords.kt"):
            continue
        s = re.sub(r"/\*[\s\S]*?\*/", "", f.read_text("utf-8"))
        s = "\n".join(line if "://" in line else line.split("//")[0] for line in s.split("\n"))
        text += "".join(re.findall(r'"((?:[^"\\]|\\.)*)"', s))
    for f in sorted(MAIN.glob("res/values*/*.xml")):
        text += "".join(re.findall(r">([^<]*)<", re.sub(r"<!--[\s\S]*?-->", "", f.read_text("utf-8"))))
    wide = {c for c in text if ord(c) > 0x2E7F and ord(c) < 0xFFF0} | set("・—…「」")
    return sorted(wide | {chr(i) for i in range(0x20, 0x7F)})


def compose(font: TTFont, cmap: dict, want: str, left: str, right: str, split: float) -> None:
    """把兩個字壓扁、並排成一個新字。"""
    glyphs = font.getGlyphSet()
    width = font["hmtx"][right][0]
    pen = TTGlyphPen(None)
    glyphs[left].draw(TransformPen(pen, (split * 1.06, 0, 0, 1, 0, 0)))
    glyphs[right].draw(TransformPen(pen, ((1 - split) * 1.04, 0, 0, 1, width * (split - 0.02), 0)))
    name = f"uni{ord(want):04X}"
    font.setGlyphOrder(font.getGlyphOrder() + [name])
    font["glyf"][name] = pen.glyph()
    font["hmtx"][name] = (width, font["glyf"][name].xMin if hasattr(font["glyf"][name], "xMin") else 0)
    if "vmtx" in font:
        font["vmtx"][name] = font["vmtx"][right]
    for t in font["cmap"].tables:
        if t.isUnicode():
            t.cmap[ord(want)] = name


def build(src: Path, name: str, family: str, chars: list[str]) -> str:
    font = TTFont(src)
    cmap = font.getBestCmap()
    for want, have in VARIANTS.items():
        if ord(want) not in cmap and ord(have) in cmap:
            for t in font["cmap"].tables:
                if t.isUnicode():
                    t.cmap[ord(want)] = cmap[ord(have)]
    for want, (left, right, split) in COMPOSE.items():
        if ord(want) not in cmap and ord(left) in cmap and ord(right) in cmap:
            compose(font, cmap, want, cmap[ord(left)], cmap[ord(right)], split)
    opts = subset.Options()
    opts.layout_features = ["kern", "liga", "ccmp", "locl", "mark", "mkmk"]
    opts.hinting = False
    opts.name_IDs = [0, 1, 2, 3, 4, 6, 13, 14]
    s = subset.Subsetter(opts)
    s.populate(unicodes=[ord(c) for c in chars])
    s.subset(font)
    for r in font["name"].names:
        if r.nameID in (1, 3, 4):
            r.string = family
        elif r.nameID == 6:
            r.string = family.replace(" ", "")
    OUT.mkdir(parents=True, exist_ok=True)
    font.save(OUT / f"{name}.ttf")
    kept = TTFont(OUT / f"{name}.ttf").getBestCmap()
    return "".join(c for c in chars if ord(c) not in kept)


def literal(s: str) -> str:
    return "\n        ".join(f'"{s[i:i + 60]}" +' for i in range(0, len(s), 60)).removesuffix(" +") or '""'


def main() -> None:
    folder = Path(sys.argv[1])
    chars = ui_chars()
    missing = {k: build(folder / src, name, family, chars) for k, (src, name, family) in FONTS.items()}
    wide = "".join(c for c in chars if ord(c) >= 0x7F)
    out = SRC / "ui/theme/skin/SkinGlyphs.kt"
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text(
        "package tw.jptranslator.ui.theme.skin\n\n"
        "// 由 scripts/build-skin-fonts.py 產生，不要手改。\n\n"
        "/** 四種標題字體裁切時收進去的字（半形英數一定有），再各自扣掉原本就沒有的字。 */\n"
        "internal object SkinGlyphs {\n"
        f"    private const val WIDE =\n        {literal(wide)}\n\n"
        + "".join(f"    val {k}: Set<Char> = WIDE.toSet() - ({literal(v)}).toSet()\n" for k, v in missing.items())
        + "}\n", "utf-8", newline="\n")
    for k, (_, name, _) in FONTS.items():
        print(k, f"{(OUT / f'{name}.ttf').stat().st_size / 1024:.0f} KB", "缺", len(missing[k]), missing[k])


if __name__ == "__main__":
    main()
