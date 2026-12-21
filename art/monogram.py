#!/usr/bin/env python3
"""MF monogram: parametric outline and weight variants.

The monogram is the cut-out polygon in the front plane of the folder logo. It
lives in several copies (launcher/lockup SVGs and the two Android vector
drawables). This script builds the polygon from a few stroke parameters, so that
weight variants keep the same bounding box (x 35.5-74.5, y 45.5-68.5, gap 8 to
the folder body on all four sides) and rewrites every copy in one go.

  python3 art/monogram.py list            # variants and their stroke weights
  python3 art/monogram.py show a          # print the polygon of a variant
  python3 art/monogram.py apply b         # rewrite all copies with variant b

Variants:
  v1  approved V1 (stems 6.09, F bars 6.6 / 7.6)
  a   slightly bolder  (all strokes about 7.0)
  b   clearly bolder   (all strokes 7.6, equal to the F middle bar of V1)

After `apply`, run art/generate-png.sh and art/generate_lockups.py to refresh the
PNGs, then art/check_geometry.py.
"""
import pathlib
import re
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent

# Copies of the logo geometry (each contains the monogram cut-out once).
COPIES = [
    "art/launcher_icon.svg",
    "art/launcher_icon_foreground.svg",
    "art/launcher_icon_monochrome.svg",
    "art/banner.svg",
    "art/readme/banner-dark.svg",
    "art/readme/banner-light.svg",
    "app/src/main/res/drawable/launcher_icon_foreground.xml",
    "app/src/main/res/drawable/launcher_icon_monochrome.xml",
]

X0, X1 = 35.5, 74.5          # monogram bbox (gap 8 to the body 27.5-82.5)
Y0, Y1 = 45.5, 68.5          # bbox height 23 (gap 8 to the body 37.5-76.5)
SLOPE = 0.604                # dx/dy of the M diagonals
BAR_GAP = 3.2                # gap between the F bars
MID_END = 71.7               # right end of the F middle bar
FLAT = 0.71                  # flat tip of the M at the baseline
STEM_V1 = 6.09

# s: stem width, t: F top bar, m: F middle bar, d: horizontal width of the M diagonals
VARIANTS = {
    "v1": dict(s=STEM_V1, t=6.6, m=7.6, d=8.32),
    "a": dict(s=6.9, t=7.0, m=7.4, d=8.6),
    "b": dict(s=7.6, t=7.6, m=7.6, d=8.87),
}


def _n(v):
    return f"{v:.2f}".rstrip("0").rstrip(".")


def polygon(s, t, m, d):
    grow = s - STEM_V1
    xl = X0 + s                       # inner edge of the left stem
    fl = 55.68 - grow / 2             # F stem, left edge
    fr = fl + s                       # F stem, right edge
    xc = (xl + fl) / 2                # axis of the M's V
    ys = Y1 - (xc - FLAT / 2 - xl) / SLOPE      # where the V meets the stems
    xt = xl - (ys - Y0) * SLOPE + d   # top notch, left corner
    ya = Y0 + (xc - xt) / SLOPE       # top notch apex
    yb = Y0 + t                       # F top bar, lower edge
    ym1 = yb + BAR_GAP                # F middle bar, upper edge
    ym2 = ym1 + m                     # F middle bar, lower edge
    if not xt > xl:
        raise ValueError("top notch corner left of the stem edge")
    pts = [
        (X1, yb), (fr, yb), (fr, ym1), (MID_END, ym1), (MID_END, ym2),
        (fr, ym2), (fr, Y1), (fl, Y1), (fl, ym2), (fl, ys),
        (xc + FLAT / 2, Y1), (xc - FLAT / 2, Y1), (xl, ys), (xl, Y1),
        (X0, Y1), (X0, Y0 + 1.85), (X0, Y0), (xl, Y0), (xt, Y0), (xc, ya),
        (2 * xc - xt, Y0), (fl, Y0), (fr, Y0), (fr + (xt - xl), Y0), (X1, Y0),
    ]
    return "M" + " L".join(f"{_n(x)},{_n(y)}" for x, y in pts) + " Z"


PATTERN = re.compile(r"M74\.5,[0-9.]+ L[0-9., L]*?L74\.5,45\.5 Z")


def apply(name, root=ROOT):
    new = polygon(**VARIANTS[name])
    for rel in COPIES:
        path = root / rel
        text = path.read_text()
        found = PATTERN.findall(text)
        if len(found) != 1:
            raise SystemExit(f"{rel}: expected exactly one monogram, found {len(found)}")
        path.write_text(PATTERN.sub(lambda _m: new, text))
    return new


def main(argv):
    cmd = argv[1] if len(argv) > 1 else "list"
    if cmd == "list":
        for name, v in VARIANTS.items():
            print(name, v)
    elif cmd == "show":
        print(polygon(**VARIANTS[argv[2]]))
    elif cmd == "apply":
        apply(argv[2])
        print(f"applied {argv[2]} to {len(COPIES)} copies")
    else:
        raise SystemExit(__doc__)


if __name__ == "__main__":
    main(sys.argv)
