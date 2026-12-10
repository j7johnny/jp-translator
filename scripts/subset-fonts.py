#!/usr/bin/env python3
"""
把 Noto Serif TC（明體）縮成只含 App 介面用得到的字，放進 app/src/main/res/font/。

完整的字型一個字重約 10 MB；介面上的標題只用到一千多個字，縮完每個字重約幾百 KB。
介面文字有增加新的字時重跑一次（沒重跑也不會壞：缺的字會改用系統字型顯示）。

用法：
    pip install fonttools
    npm pack @expo-google-fonts/noto-serif-tc && tar -xzf expo-google-fonts-noto-serif-tc-*.tgz
    python3 scripts/subset-fonts.py package
"""
import pathlib
import sys

from fontTools import subset
from fontTools.ttLib import TTFont

ROOT = pathlib.Path(__file__).resolve().parent.parent
SOURCES = [ROOT / "app/src/main/java", ROOT / "app/src/main/res/values"]
OUT = ROOT / "app/src/main/res/font"
WEIGHTS = {
    "700Bold/NotoSerifTC_700Bold.ttf": "noto_serif_tc_bold.ttf",
    "900Black/NotoSerifTC_900Black.ttf": "noto_serif_tc_black.ttf",
}


def wanted_chars() -> set[str]:
    chars = set(map(chr, range(0x20, 0x7F)))
    chars |= set(map(chr, range(0x3040, 0x3100)))          # 平假名、片假名
    chars |= set("、。，．・：；？！…—─～「」『』（）〔〕［］｛｝〈〉《》【】＋－×÷＝％＆＠＃＊／｜"
                 "→←↑↓⇄▶◀▲▼●○◆◇■□★☆※〒々〆ー°·‧“”‘’")
    chars |= set(map(chr, range(0xFF10, 0xFF5B)))          # 全形英數
    for base in SOURCES:
        for path in list(base.rglob("*.kt")) + list(base.rglob("*.xml")):
            for ch in path.read_text(encoding="utf-8"):
                if ord(ch) >= 0x2E80:
                    chars.add(ch)
    return chars


def main() -> None:
    package = pathlib.Path(sys.argv[1] if len(sys.argv) > 1 else "package")
    chars = wanted_chars()
    OUT.mkdir(parents=True, exist_ok=True)
    for src, name in WEIGHTS.items():
        font = TTFont(package / src)
        options = subset.Options()
        options.layout_features = ["*"]
        options.name_IDs = [1, 2, 3, 4, 6]
        options.notdef_outline = True
        options.hinting = False
        subsetter = subset.Subsetter(options)
        subsetter.populate(unicodes=[ord(c) for c in chars])
        subsetter.subset(font)
        font.save(OUT / name)
        kept = len(font.getBestCmap())
        print(f"{name}: {kept} 個字，{(OUT / name).stat().st_size // 1024} KB")


if __name__ == "__main__":
    main()
