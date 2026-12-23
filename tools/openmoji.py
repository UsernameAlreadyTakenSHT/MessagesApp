"""Makes the two files the emoji picker needs from an OpenMoji release.

    python -I tools/openmoji.py <dir holding openmoji-font.zip and openmoji.json> <repository root>

`openmoji-font.zip` is an asset of the release on github.com/hfg-gmuend/openmoji, `openmoji.json`
is `data/openmoji.json` of the same tag. Needs fontTools. Written for release 17.0.0.

It writes:

- `app/src/main/res/font/openmoji.ttf`: the vector font (COLR version 0), changed in two ways so
  that Android draws with it the emojis that end in U+FE0F, the "as a picture" selector. Android
  gives such a pair to its own emoji font unless ours declares the pair, in a `cmap` subtable of
  format 14, which is added here. The text shaper then drops the selector, so every ligature that
  spells one out is also given without it.
- `app/src/main/assets/emoji.txt`: the emojis offered, a line per group, in OpenMoji's order.
  Skin tone variants and OpenMoji's own additions, which no other app can show, are left out.

OpenMoji is licensed CC BY-SA 4.0, and so is the font as changed here.
"""
import io
import json
import sys
import zipfile

from fontTools.ttLib import TTFont
from fontTools.ttLib.tables import otTables
from fontTools.ttLib.tables._c_m_a_p import CmapSubtable

FONT = "OpenMoji-color-glyf_colr_0/OpenMoji-color-glyf_colr_0.ttf"
GROUPS = ["smileys-emotion", "people-body", "animals-nature", "food-drink", "travel-places",
          "activities", "objects", "symbols", "flags"]
AS_PICTURE, JOINER, KEYCAP = 0xFE0F, 0x200D, 0x20E3


def main(source, root):
    font = TTFont(io.BytesIO(zipfile.ZipFile(source + "/openmoji-font.zip").read(FONT)), recalcTimestamp=False)
    cmap = font.getBestCmap()
    selector = cmap[AS_PICTURE]

    added = 0
    for lookup in font["GSUB"].table.LookupList.Lookup:
        for subtable in lookup.SubTable:
            subtable = getattr(subtable, "ExtSubTable", subtable)
            if not hasattr(subtable, "ligatures"):
                continue
            # A sequence never starts with the selector, so the first glyph stays the first.
            known = {(first, *lig.Component) for first, ligs in subtable.ligatures.items() for lig in ligs}
            for first, ligs in subtable.ligatures.items():
                for lig in list(ligs):
                    if selector not in lig.Component:
                        continue
                    bare = [glyph for glyph in lig.Component if glyph != selector]
                    if (first, *bare) in known:
                        continue
                    known.add((first, *bare))
                    twin = otTables.Ligature()
                    twin.Component = bare
                    twin.LigGlyph = lig.LigGlyph
                    ligs.append(twin)
                    added += 1
                # The first that fits is taken: the longest must be tried first.
                ligs.sort(key=lambda lig: -len(lig.Component))

    bases = sorted(point for point in cmap
                   if point > 0x20 and point not in (AS_PICTURE, JOINER, KEYCAP) and not 0xE0000 <= point <= 0xE007F)
    declared = CmapSubtable.newSubtable(14)
    declared.platformID, declared.platEncID, declared.language = 0, 5, 0xFF
    declared.cmap = {}
    # None: the pair is drawn with the glyph the character has anyway.
    declared.uvsDict = {AS_PICTURE: [(point, None) for point in bases]}
    font["cmap"].tables.append(declared)
    font.save(root + "/app/src/main/res/font/openmoji.ttf")

    data = json.load(open(source + "/openmoji.json", encoding="utf-8"))
    lines = []
    for group in GROUPS:
        emojis = sorted((entry for entry in data if entry["group"] == group and not entry.get("skintone")),
                        key=lambda entry: entry["order"] if entry["order"] != "" else 10 ** 9)
        shown = [entry["emoji"] for entry in emojis
                 if all(ord(char) in cmap for char in entry["emoji"])]
        lines.append(group + "\t" + " ".join(shown))
        print(group, len(shown), "of", len(emojis))
    io.open(root + "/app/src/main/assets/emoji.txt", "w", encoding="utf-8", newline="\n").write("\n".join(lines) + "\n")
    print("ligatures added without the selector:", added, "- pairs declared:", len(bases))


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2])
