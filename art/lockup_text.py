#!/usr/bin/env python3
"""Typeset the wordmark and tagline of the logo lockups.

The lockup text ("Explorer" next to the MF folder logo, tagline below) is stored
as vector paths in readme/banner-dark.svg, readme/banner-light.svg and banner.svg.
This script sets both lines from Space Grotesk (SIL OFL 1.1, variable font with a
weight axis) with proper kerning and writes the outlines into the three SVGs:

  - wordmark: bold, slightly tightened, optionally with a small outline stroke so
    the stems get closer to the heavy monogram,
  - tagline: smaller, regular weight, slightly open tracking, left-aligned with
    the wordmark's stem, calmer color,
  - both lines as one block, centered vertically on the folder logo, at a fixed
    distance to the logo.

Needs fontTools and uharfbuzz (pip install fonttools uharfbuzz) and the font file
(https://github.com/floriankarsten/space-grotesk, fonts/ttf/SpaceGrotesk[wght].ttf).

  python3 art/lockup_text.py --font SpaceGrotesk[wght].ttf apply a

Afterwards run art/generate_lockups.py, ./art/deploy-png.sh and
art/check_geometry.py (see art/README.md).
"""
from __future__ import annotations

import argparse
import pathlib
import re
import sys

import uharfbuzz as hb
from fontTools.pens.boundsPen import BoundsPen
from fontTools.pens.svgPathPen import SVGPathPen
from fontTools.pens.transformPen import TransformPen

ART = pathlib.Path(__file__).resolve().parent
sys.path.insert(0, str(ART))
import generate_lockups  # noqa: E402

SVGS = {  # file -> (wordmark color, tagline color)
    "banner.svg": ("#F4F6F8", "#9BA1AB"),
    "readme/banner-dark.svg": ("#F4F6F8", "#9BA1AB"),
    "readme/banner-light.svg": ("#0A0C10", "#5B616B"),
}

TEXT_X = 283.0         # left edge of the wordmark (E stem) in lockup units
WORDMARK_CAP = 84.89   # cap height of "Explorer" (unchanged from V1)
TAGLINE_CAP = 18.0     # cap height of the tagline (V1: 21.5)
BASELINE_TO_TAGLINE = 38.0   # wordmark baseline -> tagline cap line (descender p stays clear)
CAP_UNITS = 700        # Space Grotesk cap height in font units
# The 320x180 banner is rendered without the tagline and with the wordmark moved down by this.
assert generate_lockups.XHDPI_WORDMARK_SHIFT == (BASELINE_TO_TAGLINE + TAGLINE_CAP) / 2, (
    "update XHDPI_WORDMARK_SHIFT in generate_lockups.py"
)

# weight of the wordmark, outline stroke (lockup units) and tracking (font units / 1000 em)
VARIANTS = {
    "a": dict(wght=700, stroke=0.0, tracking=-8),
    "b": dict(wght=700, stroke=2.4, tracking=2),
}
TAGLINE = dict(wght=450, tracking=22)


def num(v: float) -> str:
    return f"{v:.2f}".rstrip("0").rstrip(".")


def set_line(font_path: str, text: str, wght: float, tracking: float, cap: float,
             x_ink: float, baseline: float):
    """Outline of a text line: (path data, ink box). Ink starts at x_ink."""
    font = hb.Font(hb.Face(hb.Blob.from_file_path(font_path)))
    font.set_variations({"wght": wght})
    buf = hb.Buffer()
    buf.add_str(text)
    buf.guess_segment_properties()
    hb.shape(font, buf, {"kern": True, "liga": False})
    scale = cap / CAP_UNITS

    def draw(pen_factory, dx):
        pen_x = 0.0
        for info, pos in zip(buf.glyph_infos, buf.glyph_positions):
            pen = pen_factory()
            tp = TransformPen(pen, (scale, 0, 0, -scale, dx + (pen_x + pos.x_offset) * scale, baseline))
            font.draw_glyph_with_pen(info.codepoint, tp)
            yield pen
            pen_x += pos.x_advance + tracking

    bounds = BoundsPen(None)
    for pen in draw(lambda: bounds, 0.0):
        pass
    left = bounds.bounds[0]
    parts = []
    for pen in draw(lambda: SVGPathPen(None, ntos=num), x_ink - left):
        parts.append(pen.getCommands())
    box = (x_ink, bounds.bounds[1], x_ink + bounds.bounds[2] - left, bounds.bounds[3])
    return "".join(parts), box


def logo_box():
    text = (ART / "readme" / "banner-dark.svg").read_text()
    start = text.index("<g transform")
    end = text.index("</g>", start) + 4
    return generate_lockups.measure(text[start:end])


PATTERN = re.compile(r'<path (?:id="wordmark"|d="M277\.95 152\.22).*?/>\s*<path .*?/>', re.S)


def build(font_path: str, variant: str):
    v = VARIANTS[variant]
    box = logo_box()
    cy = (box[1] + box[3]) / 2
    # the block runs from the wordmark cap line to the tagline baseline
    block = WORDMARK_CAP + BASELINE_TO_TAGLINE + TAGLINE_CAP
    top = cy - block / 2
    baseline = top + WORDMARK_CAP
    tag_baseline = baseline + BASELINE_TO_TAGLINE + TAGLINE_CAP
    # the outline stroke grows the ink by half its width on every side
    x_ink = TEXT_X + v["stroke"] / 2
    wm, wbox = set_line(font_path, "Explorer", v["wght"], v["tracking"], WORDMARK_CAP, x_ink, baseline)
    tl, tbox = set_line(font_path, "Your network media, everywhere", TAGLINE["wght"],
                        TAGLINE["tracking"], TAGLINE_CAP, TEXT_X, tag_baseline)
    return wm, tl, dict(logo=box, wordmark=wbox, tagline=tbox, baseline=baseline, tag_baseline=tag_baseline)


def apply(font_path: str, variant: str) -> dict:
    wm, tl, info = build(font_path, variant)
    stroke = VARIANTS[variant]["stroke"]
    for rel, (wm_color, tl_color) in SVGS.items():
        path = ART / rel
        text = path.read_text()
        outline = (f' stroke="{wm_color}" stroke-width="{num(stroke)}" stroke-linejoin="round"'
                   if stroke else "")
        new = (f'<path id="wordmark" d="{wm}" fill="{wm_color}"{outline}/>'
               f'<path id="tagline" d="{tl}" fill="{tl_color}"/>')
        text, n = PATTERN.subn(lambda _m: new, text)
        if n != 1:
            raise SystemExit(f"{rel}: wordmark/tagline not found ({n})")
        path.write_text(text)
    return info


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("--font", required=True, help="SpaceGrotesk[wght].ttf")
    parser.add_argument("command", choices=["apply"])
    parser.add_argument("variant", choices=sorted(VARIANTS))
    args = parser.parse_args()
    info = apply(args.font, args.variant)
    for key, value in info.items():
        print(key, value)


if __name__ == "__main__":
    main()
