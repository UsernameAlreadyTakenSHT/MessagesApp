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
  The last group holds what only OpenMoji has: its own emojis, which sit on private code points
  that no other font draws, and the plain Unicode symbols it gave a picture to.
- `app/src/main/assets/emoji_tones.txt`: for each emoji that comes in skin tones, a line with the
  emoji and its variants.

It also prints the symbols of that last group that `EmojiRuns.kt` must know by name, since
nothing in their code point says they are pictures.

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
EXTRAS = ["extras-openmoji", "extras-unicode"]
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

    def drawn(entry):
        return all(ord(char) in cmap for char in entry["emoji"])

    def ordered(entries):
        # Sorting keeps the order of the file for the entries that have no rank.
        return sorted(entries, key=lambda entry: entry["order"] if entry["order"] != "" else 10 ** 9)

    lines = []
    for group in GROUPS:
        emojis = ordered(entry for entry in data if entry["group"] == group and not entry.get("skintone"))
        shown = [entry["emoji"] for entry in emojis if drawn(entry)]
        lines.append(group + "\t" + " ".join(shown))
        print(group, len(shown), "of", len(emojis))
    # A hyphen is among them: left out, it is no picture to anyone typing one.
    extras = [entry for group in EXTRAS for entry in data
              if entry["group"] == group and drawn(entry) and ord(entry["emoji"][0]) >= 0x80]
    lines.append("extras\t" + " ".join(entry["emoji"] for entry in extras))
    print("extras", len(extras))
    write(root + "/app/src/main/assets/emoji.txt", lines)

    tones = {}
    for entry in ordered(entry for entry in data if entry.get("skintone") and drawn(entry)):
        tones.setdefault(entry["skintone_base_emoji"], []).append(entry["emoji"])
    write(root + "/app/src/main/assets/emoji_tones.txt", [base + "\t" + " ".join(variants) for base, variants in tones.items()])
    print("emojis with skin tones:", len(tones), "- variants:", sum(len(variants) for variants in tones.values()))

    named = sorted({ord(entry["emoji"][0]) for entry in extras
                    if 0x80 <= ord(entry["emoji"][0]) < 0xE000 and not 0x2600 <= ord(entry["emoji"][0]) <= 0x27BF
                    and entry["emoji"][1:2] != chr(AS_PICTURE)})
    print("for EmojiRuns.kt:", ", ".join("0x%04X" % point for point in named))
    print("ligatures added without the selector:", added, "- pairs declared:", len(bases))


def write(path, lines):
    io.open(path, "w", encoding="utf-8", newline="\n").write("\n".join(lines) + "\n")


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2])
