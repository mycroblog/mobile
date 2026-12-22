# /// script
# requires-python = ">=3.12"
# dependencies = ["fonttools==4.69.1", "uharfbuzz==0.57.0"]
# ///
"""Makes the Noto Color Emoji of the iOS app: `task emoji:font`.

The official font keeps its pictures in CBDT, which iOS does not draw. This puts the same pictures, unchanged, into sbix,
as Apple's own emoji font has them, and checks that every emoji of shared/emoji/emoji.json is one glyph with a picture.
"""

import hashlib
import json
import sys
import urllib.request
from pathlib import Path

import uharfbuzz
from fontTools.ttLib import TTFont, newTable
from fontTools.ttLib.tables import _g_l_y_f as outlines
from fontTools.ttLib.tables.sbixGlyph import Glyph
from fontTools.ttLib.tables.sbixStrike import Strike

RELEASE = "v2026-09-24-unicode18_0"
SOURCE = f"https://raw.githubusercontent.com/googlefonts/noto-emoji/{RELEASE}/2D/fonts/"
FILES = {
    "NotoColorEmoji.ttf": "15671215ab769fdc7162a045d56fd7d7e477c51b04e6b3c761d914d8fdd6cc44",
    "LICENSE": "6a73f9541c2de74158c0e7cf6b0a58ef774f5a780bf191f2d7ec9cc53efe2bf2",
}
ROOT = Path(__file__).resolve().parents[4]
TARGET = ROOT / "app/ios/App/Resources/EmojiFont"


def fetch(name: str) -> bytes:
    with urllib.request.urlopen(SOURCE + name) as response:
        data = response.read()
    if hashlib.sha256(data).hexdigest() != FILES[name]:
        sys.exit(f"{SOURCE}{name} is not the pinned file")
    return data


def convert(source: Path, target: Path) -> set[str]:
    font = TTFont(source, recalcTimestamp=False)
    (size,), (pictures,) = font["CBLC"].strikes, font["CBDT"].strikeData
    strike = Strike(ppem=size.bitmapSizeTable.ppemY, resolution=72)
    for name in font.getGlyphOrder():
        glyph = Glyph(glyphName=name)
        if name in pictures:
            picture = pictures[name]
            metrics = picture.metrics
            glyph = Glyph(
                glyphName=name,
                graphicType="png ",
                imageData=bytes(picture.imageData),
                originOffsetX=metrics.BearingX,
                # CBDT tells the top of the picture above the baseline, sbix its bottom.
                originOffsetY=metrics.BearingY - metrics.height,
            )
        strike.glyphs[name] = glyph
    sbix = newTable("sbix")
    sbix.version, sbix.flags, sbix.strikes = 1, 1, {strike.ppem: strike}
    font["sbix"] = sbix
    # A TrueType font needs outlines, here empty ones.
    font["loca"] = newTable("loca")
    font["glyf"] = newTable("glyf")
    font["glyf"].glyphs = {name: outlines.Glyph() for name in font.getGlyphOrder()}
    font["glyf"].glyphOrder = font.getGlyphOrder()
    del font["CBDT"], font["CBLC"]
    font.save(target)
    return set(pictures)


def check(path: Path, pictures: set[str]) -> int:
    font = uharfbuzz.Font(uharfbuzz.Face(uharfbuzz.Blob.from_file_path(str(path))))
    order = TTFont(path).getGlyphOrder()
    data = json.loads((ROOT / "shared/emoji/emoji.json").read_text())
    entries = [entry for group in data["groups"] for entry in group["emoji"]]
    emoji = [text for entry in entries for text in (entry["e"], *entry.get("t", []))]
    for text in emoji:
        buffer = uharfbuzz.Buffer()
        buffer.add_str(text)
        buffer.guess_segment_properties()
        uharfbuzz.shape(font, buffer)
        glyphs = [order[info.codepoint] for info in buffer.glyph_infos]
        if len(glyphs) != 1 or glyphs[0] not in pictures:
            sys.exit(f"{text} is not one picture of the font: {glyphs}")
    return len(emoji)


def main() -> None:
    TARGET.mkdir(parents=True, exist_ok=True)
    source = ROOT / ".tmp/NotoColorEmoji-CBDT.ttf"
    source.parent.mkdir(exist_ok=True)
    source.write_bytes(fetch("NotoColorEmoji.ttf"))
    (TARGET / "OFL.txt").write_bytes(fetch("LICENSE"))
    target = TARGET / "NotoColorEmoji.ttf"
    pictures = convert(source, target)
    print(f"{check(target, pictures)} emoji, {target.stat().st_size} bytes")


main()
