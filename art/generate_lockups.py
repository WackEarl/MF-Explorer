#!/usr/bin/env python3
"""Center the logo + wordmark lockups and render the banner PNGs.

Requires rsvg-convert and Pillow. Unlike generate-png.sh this does not need
Inkscape, so it also covers the banners when Inkscape is missing.

The lockup (folder logo with the "Explorer" wordmark and tagline) is defined
by the vector paths in readme/banner-dark.svg. This script measures its
bounding box, then

  - writes the centered placement (horizontally and vertically) into banner.svg
    (group transform) and readme/banner-{light,dark}.svg (viewBox),
  - renders banner-xhdpi.png (without the tagline, see XHDPI_WORDMARK_SHIFT), banner-play.png
    and the two README banners,
  - composes and renders the two images that have no SVG source of their own:
    the Play Store feature graphic and the social preview.

Afterwards run ./deploy-png.sh to copy banner-xhdpi.png and banner-play.png
into app/src/main/res and the Fastlane metadata. Check the result with
check_geometry.py.
"""
from __future__ import annotations

import re
import subprocess
import tempfile
from pathlib import Path

from PIL import Image

ART = Path(__file__).resolve().parent
STORE = ART.parent / "fastlane" / "metadata" / "android" / "en-US" / "images"

BACKGROUND = "#0B0F0C"
MEASURE_ZOOM = 4  # pixels per lockup unit when measuring
BANNER_SCALE = 0.2989  # lockup units to px in the 320x180 banner
# The lockup is 4x larger in the 1280x720 TV banner and the 1280x640 social
# preview; the feature graphic keeps its width of about 710 px.
SOCIAL_SCALE = 4 * BANNER_SCALE
FEATURE_WIDTH = 710.0
# At 320x180 the tagline would be about 5 px tall and not readable, so banner-xhdpi.png (the
# banner of the app on Android TV) is rendered without it. The wordmark then moves down by half
# of the space the tagline took (distance + cap height in lockup_text.py) to stay centered on
# the logo. The 1280x720 banner keeps the tagline.
XHDPI_WORDMARK_SHIFT = 28.0


def without_tagline(svg_text: str) -> str:
    """banner.svg without the tagline, the wordmark centered on the logo again."""
    tagline = re.search(r'<path id="tagline"[^>]*/>', svg_text)
    wordmark = re.search(r'<path id="wordmark"[^>]*/>', svg_text)
    assert tagline and wordmark, "banner.svg: wordmark/tagline paths not found"
    moved = f'<g transform="translate(0 {num(XHDPI_WORDMARK_SHIFT)})">{wordmark.group(0)}</g>'
    return svg_text.replace(tagline.group(0), "").replace(wordmark.group(0), moved)


def lockup_content(svg: Path) -> str:
    """Everything between <title> and </svg> of a banner SVG."""
    text = svg.read_text()
    return text[text.index("</title>") + len("</title>") : text.rindex("</svg>")].strip()


def rsvg(svg: Path, png: Path, width: int, height: int) -> None:
    subprocess.run(
        ["rsvg-convert", "-w", str(width), "-h", str(height), str(svg), "-o", str(png)],
        check=True,
    )


def measure(content: str) -> tuple[float, float, float, float]:
    """Bounding box (x0, y0, x1, y1) of the lockup in its own units."""
    view = (-50, -50, 1000, 400)
    svg = (
        '<svg xmlns="http://www.w3.org/2000/svg" '
        f'width="{view[2] * MEASURE_ZOOM}" height="{view[3] * MEASURE_ZOOM}" '
        f'viewBox="{view[0]} {view[1]} {view[2]} {view[3]}">{content}</svg>'
    )
    with tempfile.TemporaryDirectory() as tmp:
        src, out = Path(tmp) / "lockup.svg", Path(tmp) / "lockup.png"
        src.write_text(svg)
        rsvg(src, out, view[2] * MEASURE_ZOOM, view[3] * MEASURE_ZOOM)
        alpha = Image.open(out).convert("RGBA").getchannel("A")
    bb = alpha.point(lambda a: 255 if a > 20 else 0).getbbox()
    return (
        bb[0] / MEASURE_ZOOM + view[0],
        bb[1] / MEASURE_ZOOM + view[1],
        bb[2] / MEASURE_ZOOM + view[0],
        bb[3] / MEASURE_ZOOM + view[1],
    )


def num(value: float) -> str:
    return f"{value:.2f}"


def center_banner(box) -> None:
    """320x180 TV banner: translate the lockup to the middle of the canvas."""
    path = ART / "banner.svg"
    text = path.read_text()
    cx, cy = (box[0] + box[2]) / 2, (box[1] + box[3]) / 2
    pattern = r'<g transform="translate\([-\d.]+ [-\d.]+\) scale\(0\.2989\)">'
    match = re.search(pattern, text)
    assert match, "banner.svg: lockup group not found"
    transform = f"translate({num(160 - cx * BANNER_SCALE)} {num(90 - cy * BANNER_SCALE)}) scale({BANNER_SCALE})"
    path.write_text(text.replace(match.group(0), f'<g transform="{transform}">', 1))


def center_readme(box) -> None:
    """README banners: shift the viewBox so the lockup sits in its middle."""
    cx, cy = (box[0] + box[2]) / 2, (box[1] + box[3]) / 2
    for name in ("banner-light.svg", "banner-dark.svg"):
        path = ART / "readme" / name
        text = path.read_text()
        match = re.search(r'viewBox="(-?[\d.]+) (-?[\d.]+) ([\d.]+) ([\d.]+)"', text)
        width, height = float(match.group(3)), float(match.group(4))
        view = f'viewBox="{cx - width / 2:.2f} {cy - height / 2:.2f} {match.group(3)} {match.group(4)}"'
        path.write_text(text.replace(match.group(0), view, 1))


def compose(content: str, box, size: tuple[int, int], scale: float) -> str:
    """Lockup centered on a dark canvas of the given size."""
    width, height = size
    cx, cy = (box[0] + box[2]) / 2, (box[1] + box[3]) / 2
    tx, ty = width / 2 - cx * scale, height / 2 - cy * scale
    return (
        f'<svg xmlns="http://www.w3.org/2000/svg" width="{width}" height="{height}" '
        f'viewBox="0 0 {width} {height}" role="img" aria-label="MF Explorer">\n'
        "  <title>MF Explorer</title>\n"
        f'  <rect width="{width}" height="{height}" fill="{BACKGROUND}"/>\n'
        f'  <g transform="translate({num(tx)} {num(ty)}) scale({scale:.4f})">{content}</g>\n'
        "</svg>\n"
    )


def main() -> None:
    content = lockup_content(ART / "readme" / "banner-dark.svg")
    box = measure(content)
    print(f"lockup box: x {box[0]:.2f}-{box[2]:.2f}, y {box[1]:.2f}-{box[3]:.2f}")

    center_banner(box)
    center_readme(box)

    with tempfile.TemporaryDirectory() as tmp:
        tmp = Path(tmp)
        xhdpi = tmp / "banner-xhdpi.svg"
        xhdpi.write_text(without_tagline((ART / "banner.svg").read_text()))
        rsvg(xhdpi, ART / "banner-xhdpi.png", 320, 180)
        rsvg(ART / "banner.svg", ART / "banner-play.png", 1280, 720)
        for name in ("banner-light", "banner-dark"):
            rsvg(ART / "readme" / f"{name}.svg", ART / "readme" / f"{name}.png", 1280, 410)

        feature_scale = FEATURE_WIDTH / (box[2] - box[0])
        for svg_text, target, size in (
            (compose(content, box, (1024, 500), feature_scale), STORE / "featureGraphic.png", (1024, 500)),
            (compose(content, box, (1280, 640), SOCIAL_SCALE), ART / "readme" / "social-preview.png", (1280, 640)),
        ):
            source = tmp / (target.stem + ".svg")
            source.write_text(svg_text)
            rsvg(source, target, *size)
    print("banners, feature graphic and social preview written; run ./deploy-png.sh next")


if __name__ == "__main__":
    main()
