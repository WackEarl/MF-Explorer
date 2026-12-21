#!/usr/bin/env python3
"""Typeset the wordmark and tagline of the logo lockups.

The lockup text ("Explorer" next to the MF folder logo, tagline below) is stored
as vector paths in readme/banner-dark.svg, readme/banner-light.svg and banner.svg.
This script sets both lines from Space Grotesk (SIL OFL 1.1, variable font with a
weight axis) with proper kerning and writes the outlines into the three SVGs:

  - wordmark: bold, optionally with a small outline stroke so the stems get closer
    to the heavy monogram; cap height, baseline and left edge are those of the
    original lockup (the "Explorer" stands next to the MF in the icon),
  - tagline: regular weight, calmer color, same cap height as the original; its
    baseline is flush with the bottom edge of the icon, and its tracking is
    solved so that the line is exactly as wide as the wordmark above it (left
    and right edges flush).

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

# Positions and proportions of the original lockup (master); only the typeface is new.
TEXT_X = 277.95        # left edge of the wordmark (E stem) in lockup units
WORDMARK_CAP = 84.89   # cap height of "Explorer"
WORDMARK_BASELINE = 152.22   # baseline of "Explorer" (next to the MF in the icon)
TAGLINE_CAP = 21.5     # cap height of the tagline
CAP_UNITS = 700        # Space Grotesk cap height in font units

# weight of the wordmark, outline stroke (lockup units) and tracking (font units / 1000 em)
VARIANTS = {
    "a": dict(wght=700, stroke=0.0, tracking=-8),
    "b": dict(wght=700, stroke=2.4, tracking=2),
}
TAGLINE = dict(wght=450)  # tracking is solved so the line is as wide as the wordmark


def num(v: float) -> str:
    return f"{v:.2f}".rstrip("0").rstrip(".")


def set_line(font_path: str, text: str, wght: float, tracking: float | None, cap: float,
             x_ink: float, baseline: float, ink_width: float | None = None):
    """Outline of a text line: (path data, ink box, tracking). Ink starts at x_ink.

    Tracking is in font units (1000 per em). With ink_width it is solved so that the ink is
    exactly that wide (the ink width grows linearly with the tracking, one step per gap).
    """
    font = hb.Font(hb.Face(hb.Blob.from_file_path(font_path)))
    font.set_variations({"wght": wght})
    buf = hb.Buffer()
    buf.add_str(text)
    buf.guess_segment_properties()
    hb.shape(font, buf, {"kern": True, "liga": False})
    scale = cap / CAP_UNITS

    def draw(pen_factory, dx, track):
        pen_x = 0.0
        for info, pos in zip(buf.glyph_infos, buf.glyph_positions):
            pen = pen_factory()
            tp = TransformPen(pen, (scale, 0, 0, -scale, dx + (pen_x + pos.x_offset) * scale, baseline))
            font.draw_glyph_with_pen(info.codepoint, tp)
            yield pen
            pen_x += pos.x_advance + track

    def ink_bounds(track):
        bounds = BoundsPen(None)
        for _pen in draw(lambda: bounds, 0.0, track):
            pass
        return bounds.bounds

    if ink_width is not None:
        natural = ink_bounds(0.0)
        tracking = (ink_width - (natural[2] - natural[0])) / scale / (len(buf.glyph_infos) - 1)
    left, top, right, bottom = ink_bounds(tracking)
    parts = [pen.getCommands() for pen in draw(lambda: SVGPathPen(None, ntos=num), x_ink - left, tracking)]
    box = (x_ink, top, x_ink + right - left, bottom)
    return "".join(parts), box, tracking


def logo_box():
    text = (ART / "readme" / "banner-dark.svg").read_text()
    start = text.index("<g transform")
    end = text.index("</g>", start) + 4
    return generate_lockups.measure(text[start:end])


PATTERN = re.compile(r'<path (?:id="wordmark"|d="M277\.95 152\.22).*?/>\s*<path .*?/>', re.S)


def build(font_path: str, variant: str):
    v = VARIANTS[variant]
    box = logo_box()
    baseline = WORDMARK_BASELINE
    tag_baseline = box[3]  # flush with the bottom edge of the icon
    # the outline stroke grows the ink by half its width on every side
    x_ink = TEXT_X + v["stroke"] / 2
    wm, wbox, _ = set_line(font_path, "Explorer", v["wght"], v["tracking"], WORDMARK_CAP, x_ink, baseline)
    # tagline: same left edge and same right edge as the (stroked) wordmark
    visible_right = wbox[2] + v["stroke"] / 2
    tl, tbox, track = set_line(font_path, "Your network media, everywhere", TAGLINE["wght"], None,
                               TAGLINE_CAP, TEXT_X, tag_baseline, ink_width=visible_right - TEXT_X)
    return wm, tl, dict(logo=box, wordmark=wbox, tagline=tbox, baseline=baseline,
                        tag_baseline=tag_baseline, tagline_tracking_font_units=round(track, 1))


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
