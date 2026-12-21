#!/usr/bin/env python3
"""Before/after montage of the monogram weight variants.

  ~/toolchain/pillow-venv/bin/python art/monogram_montage.py OUT.png

Columns: V1 (approved, before), A (slightly bolder), B (clearly bolder). Rows: the
launcher icon large, at 48 dp on xxxhdpi (192 px), and at 48 px (mdpi) enlarged
4x without smoothing, so the weight at launcher size is visible.
"""
import io
import pathlib
import re
import subprocess
import sys

from PIL import Image, ImageDraw, ImageFont

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import monogram  # noqa: E402

ROOT = monogram.ROOT
SVG = (ROOT / "art/launcher_icon.svg").read_text()
BG = (11, 15, 12)
LABELS = {
    "v1": "V1 (vorher, freigegeben)",
    "a": "Variante A: leicht fetter",
    "b": "Variante B: deutlich fetter",
}


def render(svg, size):
    png = subprocess.run(
        ["rsvg-convert", "-w", str(size), "-h", str(size), "-f", "png"],
        input=svg.encode(), capture_output=True, check=True).stdout
    return Image.open(io.BytesIO(png)).convert("RGBA")


def flat(img):
    base = Image.new("RGBA", img.size, BG + (255,))
    base.alpha_composite(img)
    return base.convert("RGB")


def variant_svg(name):
    if name == "v1":
        return SVG
    new = monogram.polygon(**monogram.VARIANTS[name])
    return monogram.PATTERN.sub(lambda _m: new, SVG)


def main(out):
    font = ImageFont.truetype("/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf", 18)
    small = ImageFont.truetype("/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf", 14)
    names = ["v1", "a", "b"]
    col_w, pad = 440, 20
    rows = [("gross (432 px)", 432), ("48 dp @ xxxhdpi (192 px)", 192), ("48 px mdpi, 4x vergroessert", 48)]
    height = 60 + sum((s if s > 48 else 192) + 50 for _, s in rows)
    sheet = Image.new("RGB", (pad + 3 * (col_w + pad), height), (40, 44, 48))
    draw = ImageDraw.Draw(sheet)
    for c, name in enumerate(names):
        x = pad + c * (col_w + pad)
        draw.text((x, 15), LABELS[name], fill=(255, 255, 255), font=font)
        y = 60
        for label, size in rows:
            img = flat(render(variant_svg(name), size))
            if size == 48:
                img = img.resize((192, 192), Image.NEAREST)
            draw.text((x, y), label, fill=(170, 175, 180), font=small)
            sheet.paste(img, (x, y + 22))
            y += img.height + 50
    sheet.save(out)


if __name__ == "__main__":
    main(sys.argv[1])
