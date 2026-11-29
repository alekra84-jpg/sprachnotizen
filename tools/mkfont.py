#!/usr/bin/env python3
"""
Erzeugt LVGL-9-Schriften (lv_font_fmt_txt, 4 bpp, ohne Kerning) aus TTF/OTF-Dateien.

Ersatz für lv_font_conv, nur mit Pillow. Jede Quelle liefert eine Liste von Codepoints,
so lassen sich Text (Inter) und Symbole (z. B. ⏳ aus FreeSerif) in einer Schrift kombinieren.

Aufruf: python tools/mkfont.py   (erzeugt alle Schriften aus FONTS unten nach firmware/main/fonts/)
"""
import os
import sys
from PIL import Image, ImageDraw, ImageFont

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT_DIR = os.path.join(ROOT, "firmware", "main", "fonts")

INTER = "/usr/share/fonts/opentype/inter/Inter-{}.otf"
FREESERIF = "/usr/share/fonts/truetype/freefont/FreeSerif.ttf"
DEJAVU = "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf"

# Text: ASCII, Latin-1 (Umlaute, ß, °, ·), typografische Zeichen
TEXT = list(range(0x20, 0x7F)) + list(range(0xA0, 0x100)) + [
    0x2013, 0x2014, 0x2018, 0x2019, 0x201A, 0x201C, 0x201D, 0x201E, 0x2026, 0x20AC,
]
DIGITS = [ord(c) for c in "0123456789:. -"]
# Symbole: ⏳ (wartet), ✓ (fertig), ● (Punkt), ✕ (schließen), ← → (Navigation), ⟳ (Abgleich)
SYM_FREESERIF = [0x23F3]
SYM_DEJAVU = [0x2713, 0x25CF, 0x2715, 0x2190, 0x2192, 0x27F3]

FONTS = [
    # Name,            Größe, Quellen [(Datei, Codepoints)]
    ("font_ui_28",      28, [(INTER.format("Regular"), TEXT), (FREESERIF, SYM_FREESERIF), (DEJAVU, SYM_DEJAVU)]),
    ("font_ui_34",      34, [(INTER.format("Regular"), TEXT), (FREESERIF, SYM_FREESERIF), (DEJAVU, SYM_DEJAVU)]),
    ("font_ui_40_semi", 40, [(INTER.format("SemiBold"), TEXT), (FREESERIF, SYM_FREESERIF), (DEJAVU, SYM_DEJAVU)]),
    ("font_light_40",   40, [(INTER.format("Light"), TEXT)]),
    ("font_digits_72",  72, [(INTER.format("SemiBold"), DIGITS)]),
    ("font_clock_150", 150, [(INTER.format("ExtraLight"), DIGITS)]),
]


def render_glyph(font, cp):
    """Zeichnet das Zeichen auf eine Leinwand mit bekanntem Ursprung (Grundlinie) und schneidet zu."""
    ch = chr(cp)
    adv = font.getlength(ch)
    size = font.size
    W, H = size * 4, size * 4
    ox0, oy0 = size, size * 3            # Ursprung: links auf der Grundlinie
    img = Image.new("L", (W, H), 0)
    ImageDraw.Draw(img).text((ox0, oy0), ch, font=font, fill=255, anchor="ls")
    bbox = img.getbbox()
    if not bbox:
        return dict(adv=adv, w=0, h=0, ox=0, oy=0, data=[])
    x0, y0, x1, y1 = bbox
    crop = img.crop(bbox)
    w, h = crop.size
    raw = crop.tobytes()
    data = [min(15, (v + 8) // 17) for v in raw]
    return dict(adv=adv, w=w, h=h, ox=x0 - ox0, oy=oy0 - y1, data=data)


def pack4(vals):
    out = []
    for i in range(0, len(vals), 2):
        hi = vals[i]
        lo = vals[i + 1] if i + 1 < len(vals) else 0
        out.append((hi << 4) | lo)
    return out


def char_label(cp):
    if cp in (0x5C, 0x2A) or cp < 0x20:
        return "U+%04X" % cp
    return "U+%04X \"%s\"" % (cp, chr(cp).replace("*/", "* /"))


def build(name, size, sources):
    glyphs = {}
    metrics_font = None
    for path, cps in sources:
        f = ImageFont.truetype(path, size)
        if metrics_font is None:
            metrics_font = f
        for cp in cps:
            if cp not in glyphs:
                glyphs[cp] = render_glyph(f, cp)

    ascent, descent = metrics_font.getmetrics()
    max_top = max((g["oy"] + g["h"]) for g in glyphs.values())
    min_bot = min(g["oy"] for g in glyphs.values())
    asc = max(ascent, max_top)
    desc = max(descent, -min_bot)
    line_height = asc + desc
    base_line = desc

    def height_of(c):
        g = glyphs.get(ord(c))
        return (g["oy"] + g["h"]) if g and g["h"] else 0

    cps = sorted(glyphs)
    bitmap = []
    dsc = []
    lines = []
    for cp in cps:
        g = glyphs[cp]
        idx = len(bitmap)
        packed = pack4(g["data"])
        bitmap.extend(packed)
        dsc.append("    {.bitmap_index = %d, .adv_w = %d, .box_w = %d, .box_h = %d, .ofs_x = %d, .ofs_y = %d}"
                   % (idx, round(g["adv"] * 16), g["w"], g["h"], g["ox"], g["oy"]))
        lines.append("    /* %s */" % char_label(cp))
        for i in range(0, len(packed), 16):
            lines.append("    " + ", ".join("0x%02x" % b for b in packed[i:i + 16]) + ",")

    start = cps[0]
    offsets = [cp - start for cp in cps]
    assert offsets[-1] < 65536

    src = []
    src.append("/* Automatisch erzeugt mit tools/mkfont.py – nicht von Hand ändern. */")
    src.append("/* Größe %d px, 4 bpp, %d Zeichen. Quellen: %s */" % (
        size, len(cps), ", ".join(os.path.basename(p) for p, _ in sources)))
    src.append('#include "lvgl.h"\n')
    src.append("static LV_ATTRIBUTE_LARGE_CONST const uint8_t glyph_bitmap[] = {")
    src.extend(lines if lines else ["    0"])
    if not bitmap:
        src.append("    0x00,")
    src.append("};\n")
    src.append("static const lv_font_fmt_txt_glyph_dsc_t glyph_dsc[] = {")
    src.append("    {.bitmap_index = 0, .adv_w = 0, .box_w = 0, .box_h = 0, .ofs_x = 0, .ofs_y = 0},")
    src.append(",\n".join(dsc))
    src.append("};\n")
    src.append("static const uint16_t unicode_list_0[] = {")
    for i in range(0, len(offsets), 12):
        src.append("    " + ", ".join("0x%x" % o for o in offsets[i:i + 12]) + ",")
    src.append("};\n")
    src.append("static const lv_font_fmt_txt_cmap_t cmaps[] = {")
    src.append("    {.range_start = %d, .range_length = %d, .glyph_id_start = 1, .unicode_list = unicode_list_0,"
               % (start, offsets[-1] + 1))
    src.append("     .glyph_id_ofs_list = NULL, .list_length = %d, .type = LV_FONT_FMT_TXT_CMAP_SPARSE_TINY}" % len(cps))
    src.append("};\n")
    src.append("static const lv_font_fmt_txt_dsc_t font_dsc = {")
    src.append("    .glyph_bitmap = glyph_bitmap, .glyph_dsc = glyph_dsc, .cmaps = cmaps,")
    src.append("    .kern_dsc = NULL, .kern_scale = 0, .cmap_num = 1, .bpp = 4, .kern_classes = 0, .bitmap_format = 0,")
    src.append("};\n")
    src.append("const lv_font_t %s = {" % name)
    src.append("    .get_glyph_dsc = lv_font_get_glyph_dsc_fmt_txt,")
    src.append("    .get_glyph_bitmap = lv_font_get_bitmap_fmt_txt,")
    src.append("    .line_height = %d," % line_height)
    src.append("    .base_line = %d," % base_line)
    src.append("#if LV_VERSION_CHECK(9, 6, 0) || LVGL_VERSION_MAJOR >= 10")
    src.append("    .cap_height = %d," % height_of("H"))
    src.append("    .x_height = %d," % height_of("x"))
    src.append("#endif")
    src.append("    .subpx = LV_FONT_SUBPX_NONE,")
    src.append("    .underline_position = %d," % -max(1, size // 12))
    src.append("    .underline_thickness = %d," % max(1, size // 16))
    src.append("    .static_bitmap = 1,")
    src.append("    .dsc = &font_dsc,")
    src.append("    .fallback = NULL,")
    src.append("    .user_data = NULL,")
    src.append("};")
    return "\n".join(src) + "\n", len(bitmap)


def main():
    os.makedirs(OUT_DIR, exist_ok=True)
    hdr = ["/* Automatisch erzeugt mit tools/mkfont.py */", "#pragma once", '#include "lvgl.h"', ""]
    for name, size, sources in FONTS:
        code, nbytes = build(name, size, sources)
        with open(os.path.join(OUT_DIR, name + ".c"), "w", encoding="utf-8") as f:
            f.write(code)
        hdr.append("extern const lv_font_t %s;" % name)
        print("%-18s %3d px  %6d Byte Bitmap" % (name, size, nbytes))
    with open(os.path.join(OUT_DIR, "fonts.h"), "w", encoding="utf-8") as f:
        f.write("\n".join(hdr) + "\n")


if __name__ == "__main__":
    sys.exit(main())
