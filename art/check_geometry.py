#!/usr/bin/env python3
"""Geometry checks for the launcher icon and the lockup images.

Prints PASS or FAIL per check and exits with status 1 if any check fails.
Requires rsvg-convert and Pillow (like generate_launcher_png.py).

Criteria (Vikunja #228):
  1  the mark is centered in the 108 dp adaptive-icon canvas
  2  the back plane does not show through the "MF" cut-out
  3  the "MF" monogram has the same gap to the folder body on all four sides
  4  the lockups (logo + wordmark) are centered on their canvas
  5  the text block is flush with the bottom edge of the icon (the tagline baseline sits on
     the lower edge of the icon) and the tagline is exactly as wide as the wordmark above it
     (left and right edges flush); vector sources to 0.5 lockup units, PNGs to 0.5 units but
     at least 1 px

Run from anywhere: python3 art/check_geometry.py
"""
from __future__ import annotations

import re
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET
from pathlib import Path

from PIL import Image, ImageChops

ART = Path(__file__).resolve().parent
ROOT = ART.parent
RES = ROOT / "app" / "src" / "main" / "res"
STORE = ROOT / "fastlane" / "metadata" / "android" / "en-US" / "images"

BACKGROUND = (0x0B, 0x0F, 0x0C)
OLIVE = (0x7A, 0x9E, 0x1E)
OLIVE_TOLERANCE = 12

# Folder body of the front plane in source coordinates (the tab above y 37.5
# is not part of the body) and a point inside the cut-out of the F's upper bar (it was
# x 78.6 before the monogram was compressed horizontally).
BODY_TOP = 37.5
PROBE = (72.0, 48.0)
# Front-plane rectangle with 2.5 units of inner padding.
SAFE_RECT = (30.0, 40.0, 80.0, 74.0)
# Where the back plane used to show through the F's upper bar (x 77.9-79.35,
# y 45-51.6), shrunk a little so that anti-aliased edges are not counted.
STRIP = (78.0, 46.0, 79.2, 51.0)
# Gap between the monogram and the edge of the folder body, same on all sides
# (the monogram is compressed horizontally to fit; its height is unchanged).
MONOGRAM_GAP = 8.0
MONOGRAM_HEIGHT = 23.0
SAFE_RADIUS_DP = 33.0
CANVAS_DP = 108.0
CENTER = 54.0

RESULTS: list[tuple[bool, str]] = []


def report(ok: bool, label: str, detail: str) -> None:
    RESULTS.append((ok, label))
    print(f"{'PASS' if ok else 'FAIL'}  {label}: {detail}")


# ---------------------------------------------------------------- helpers


def render(svg: Path, width: int, height: int | None = None) -> Image.Image:
    with tempfile.TemporaryDirectory() as tmp:
        out = Path(tmp) / "out.png"
        cmd = ["rsvg-convert", "-w", str(width)]
        if height is not None:
            cmd += ["-h", str(height)]
        subprocess.run(cmd + [str(svg), "-o", str(out)], check=True)
        return Image.open(out).convert("RGBA")


def alpha_bbox(im: Image.Image, threshold: int = 20):
    return im.getchannel("A").point(lambda a: 255 if a > threshold else 0).getbbox()


def background_bbox(im: Image.Image):
    """Bounding box of everything that differs from the dark background."""
    rgb = Image.merge("RGB", im.convert("RGBA").split()[:3])
    diff = ImageChops.difference(rgb, Image.new("RGB", im.size, BACKGROUND))
    r, g, b = diff.split()
    total = ImageChops.add(ImageChops.add(r, g), b)
    opaque = im.getchannel("A").point(lambda a: 255 if a > 128 else 0)
    mask = ImageChops.multiply(total.point(lambda v: 255 if v > 40 else 0), opaque)
    return mask.getbbox()


def is_olive(pixel) -> bool:
    r, g, b, a = pixel
    return a > 128 and all(abs(c - o) <= OLIVE_TOLERANCE for c, o in zip((r, g, b), OLIVE))


def parse_transform(text: str):
    """Compose translate()/scale() lists into x' = a*x + e, y' = d*y + f."""
    a = d = 1.0
    e = f = 0.0
    for name, args in re.findall(r"(translate|scale)\(([^)]*)\)", text):
        nums = [float(v) for v in re.split(r"[ ,]+", args.strip())]
        if name == "translate":
            tx, ty = nums[0], nums[1] if len(nums) > 1 else 0.0
            e, f = e + a * tx, f + d * ty
        else:
            sx = nums[0]
            sy = nums[1] if len(nums) > 1 else sx
            a, d = a * sx, d * sy
    return a, d, e, f


def subpaths(data: str):
    out = []
    for chunk in re.findall(r"M[^M]*", data):
        pts = [tuple(map(float, p.split(","))) for p in re.findall(r"-?[\d.]+,-?[\d.]+", chunk)]
        if pts:
            out.append(pts)
    return out


def bbox(points):
    xs = [p[0] for p in points]
    ys = [p[1] for p in points]
    return min(xs), min(ys), max(xs), max(ys)


def classify(data: str) -> str:
    subs = subpaths(data)
    if bbox(subs[0])[0] < 25:
        return "ring"
    return "underlay" if len(subs) == 1 else "front"


def svg_logo_paths(svg: Path):
    """Polygon-only <path> elements (the logo planes), as (kind, data)."""
    text = svg.read_text()
    found = []
    for data in re.findall(r'<path[^>]*? d="(M[ML\d., \-Z]*)"', text):
        found.append((classify(data), data))
    return found


def xml_logo(xml: Path):
    ns = {"a": "http://schemas.android.com/apk/res/android"}
    root = ET.parse(xml).getroot()
    attr = "{%s}" % ns["a"]
    transform = []
    paths = []

    def walk(node):
        if node.tag == "group":
            tx = float(node.get(attr + "translateX", 0))
            ty = float(node.get(attr + "translateY", 0))
            sx = float(node.get(attr + "scaleX", 1))
            sy = float(node.get(attr + "scaleY", 1))
            transform.append((tx, ty, sx, sy))
        for child in node:
            if child.tag == "path":
                data = child.get(attr + "pathData")
                paths.append((classify(data), data))
            else:
                walk(child)

    walk(root)
    a = d = 1.0
    e = f = 0.0
    for tx, ty, sx, sy in transform:
        e, f = e + a * tx, f + d * ty
        a, d = a * sx, d * sy
    return (a, d, e, f), paths


def svg_icon_transform(svg: Path):
    text = svg.read_text()
    return parse_transform(re.search(r'<g transform="([^"]*)"', text).group(1))


# --------------------------------------------------------------- criterion 1


def check_icon_centered() -> None:
    px = 1080
    per_dp = px / CANVAS_DP
    for name in ("launcher_icon_foreground.svg", "launcher_icon_monochrome.svg"):
        bb = alpha_bbox(render(ART / name, px, px))
        left, top = bb[0] / per_dp, bb[1] / per_dp
        right, bottom = (px - bb[2]) / per_dp, (px - bb[3]) / per_dp
        ok = abs(left - right) <= 0.2 and abs(top - bottom) <= 0.2
        report(
            ok,
            f"1 mark centered, {name}",
            f"L {left:.2f} R {right:.2f} T {top:.2f} B {bottom:.2f} dp "
            f"(|L-R| {abs(left - right):.2f}, |T-B| {abs(top - bottom):.2f}, limit 0.2)",
        )

    transforms = {
        "launcher_icon_foreground.svg": svg_icon_transform(ART / "launcher_icon_foreground.svg"),
        "launcher_icon_monochrome.svg": svg_icon_transform(ART / "launcher_icon_monochrome.svg"),
        "launcher_icon.svg": svg_icon_transform(ART / "launcher_icon.svg"),
    }
    for name in ("launcher_icon_foreground", "launcher_icon_monochrome"):
        transforms[f"{name}.xml"], _ = xml_logo(RES / "drawable" / f"{name}.xml")
    reference = transforms["launcher_icon_foreground.svg"]
    same = all(all(abs(x - y) < 1e-6 for x, y in zip(t, reference)) for t in transforms.values())
    report(
        same,
        "1 same transform in all icon sources",
        "; ".join(f"{k}: tx {v[2]:.2f} ty {v[3]:.2f} s {v[0]:.2f}" for k, v in transforms.items()),
    )

    a, d, e, f = reference
    far = 0.0
    for _kind, data in svg_logo_paths(ART / "launcher_icon_foreground.svg"):
        for sub in subpaths(data):
            for x, y in sub:
                far = max(far, ((a * x + e - CENTER) ** 2 + (d * y + f - CENTER) ** 2) ** 0.5)
    report(far <= SAFE_RADIUS_DP, "1 mark inside the safe circle", f"farthest point {far:.2f} dp from (54, 54), limit {SAFE_RADIUS_DP:g}")

    for name, size, limit in (("launcher_icon-xxxhdpi.png", 192, 1), ("launcher_icon-play.png", 512, 2)):
        im = Image.open(ART / name).convert("RGBA")
        bb = background_bbox(im)
        left, top, right, bottom = bb[0], bb[1], im.size[0] - bb[2], im.size[1] - bb[3]
        ok = im.size == (size, size) and abs(left - right) <= limit and abs(top - bottom) <= limit
        report(
            ok,
            f"1 legacy PNG centered, {name}",
            f"L {left} R {right} T {top} B {bottom} px (limit {limit} px)",
        )


# --------------------------------------------------------------- criterion 2


def source_to_px(transform, point, per_dp):
    a, d, e, f = transform
    return (a * point[0] + e) * per_dp, (d * point[1] + f) * per_dp


def check_no_show_through() -> None:
    px = 1080
    per_dp = px / CANVAS_DP
    for name in ("launcher_icon_foreground.svg", "launcher_icon.svg", "launcher_icon_monochrome.svg"):
        transform = svg_icon_transform(ART / name)
        im = render(ART / name, px, px)
        probe = im.getpixel(tuple(int(v) for v in source_to_px(transform, PROBE, per_dp)))
        x0, y0 = source_to_px(transform, STRIP[:2], per_dp)
        x1, y1 = source_to_px(transform, STRIP[2:], per_dp)
        strip = im.crop((round(x0), round(y0), round(x1), round(y1)))
        olive = sum(1 for p in strip.getdata() if is_olive(p))
        detail = f"{olive} olive pixels in the strip x {STRIP[0]:g}-{STRIP[2]:g}, y {STRIP[1]:g}-{STRIP[3]:g}"
        if name == "launcher_icon.svg":
            probe_ok = all(abs(c - b) <= OLIVE_TOLERANCE for c, b in zip(probe[:3], BACKGROUND))
            expect = "background"
        else:
            probe_ok = probe[3] <= 20
            expect = "transparent"
        ok = olive == 0 and probe_ok
        if name == "launcher_icon_foreground.svg":
            # Transparent layer: no olive pixel anywhere in the front plane.
            x0, y0 = source_to_px(transform, SAFE_RECT[:2], per_dp)
            x1, y1 = source_to_px(transform, SAFE_RECT[2:], per_dp)
            region = im.crop((round(x0), round(y0), round(x1), round(y1)))
            inside = sum(1 for p in region.getdata() if is_olive(p))
            detail += f"; {inside} olive pixels in the front-plane area"
            ok = ok and inside == 0
        report(ok, f"2 no show-through, {name}", f"{detail}; probe {PROBE} = {probe} (expected {expect})")


# --------------------------------------------------------------- criterion 3


def check_monogram() -> None:
    sources = {}
    for name in ("launcher_icon_foreground.svg", "launcher_icon_monochrome.svg", "launcher_icon.svg"):
        sources[name] = dict(svg_logo_paths(ART / name))
    for name in ("launcher_icon_foreground", "launcher_icon_monochrome"):
        sources[f"{name}.xml"] = dict(xml_logo(RES / "drawable" / f"{name}.xml")[1])
    for name in ("banner.svg", "readme/banner-dark.svg", "readme/banner-light.svg"):
        sources[name] = dict(svg_logo_paths(ART / name))

    for name, planes in sources.items():
        subs = subpaths(planes["front"])
        body, mono = bbox(subs[0]), bbox(subs[1])
        has_top_edge = any(abs(y - BODY_TOP) < 1e-6 and x > 80 for x, y in subs[0])
        left, right = mono[0] - body[0], body[2] - mono[2]
        top, bottom = mono[1] - BODY_TOP, body[3] - mono[3]
        ok = (
            has_top_edge
            and abs(mono[3] - mono[1] - MONOGRAM_HEIGHT) <= 0.05
            and all(abs(gap - MONOGRAM_GAP) <= 0.05 for gap in (top, bottom, left, right))
        )
        report(
            ok,
            f"3 monogram gap equal on all sides, {name}",
            f"monogram x {mono[0]:g}-{mono[2]:g}, y {mono[1]:g}-{mono[3]:g}; top {top:.2f} bottom {bottom:.2f} left {left:.2f} right {right:.2f}",
        )

    # All copies of the logo geometry must be the same shape.
    def shape(data: str):
        return sorted(tuple(sorted(sub)) for sub in subpaths(data))

    reference = sources["launcher_icon_foreground.svg"]
    for name, planes in sources.items():
        if name == "launcher_icon_monochrome.svg" or name == "launcher_icon_monochrome.xml":
            continue
        same = shape(planes["ring"]) == shape(reference["ring"]) and shape(planes["front"]) == shape(reference["front"])
        report(same, f"2/3 same logo geometry as the foreground, {name}", "ring and front planes identical" if same else "geometry differs")


# --------------------------------------------------------------- criterion 4

LOCKUPS = [
    # (path, expected size, kind)
    (STORE / "featureGraphic.png", (1024, 500), "opaque"),
    (STORE / "tvBanner.png", (1280, 720), "opaque"),
    (ART / "banner-play.png", (1280, 720), "opaque"),
    (ART / "banner-xhdpi.png", (320, 180), "opaque"),
    (RES / "drawable-xhdpi" / "banner.png", (320, 180), "opaque"),
    (ART / "readme" / "social-preview.png", (1280, 640), "opaque"),
    (ART / "readme" / "banner-light.png", (1280, 410), "alpha"),
    (ART / "readme" / "banner-dark.png", (1280, 410), "alpha"),
]


def lockup_geometry():
    """Width of the lockup in its own units and the source-to-lockup map."""
    svg = ART / "readme" / "banner-dark.svg"
    text = svg.read_text()
    a, d, e, f = parse_transform(re.search(r'<g transform="([^"]*)"', text).group(1))
    zoom = 8
    with tempfile.TemporaryDirectory() as tmp:
        out = Path(tmp) / "lockup.png"
        subprocess.run(["rsvg-convert", "-z", str(zoom), str(svg), "-o", str(out)], check=True)
        im = Image.open(out).convert("RGBA")
    bb = alpha_bbox(im)
    return (bb[2] - bb[0]) / zoom, (a, d, e, f)


def check_lockups() -> None:
    lockup_width, (a, d, e, f) = lockup_geometry()
    ring_left = a * 22.9 + e
    probe_x, probe_y = a * PROBE[0] + e - ring_left, d * PROBE[1] + f
    for path, size, kind in LOCKUPS:
        label = path.relative_to(ROOT).as_posix()
        im = Image.open(path).convert("RGBA")
        bb = alpha_bbox(im) if kind == "alpha" else background_bbox(im)
        left, top, right, bottom = bb[0], bb[1], im.size[0] - bb[2], im.size[1] - bb[3]
        ok = im.size == size and abs(left - right) <= 1 and abs(top - bottom) <= 1
        report(
            ok,
            f"4 lockup centered, {label}",
            f"{im.size[0]}x{im.size[1]}: L {left} R {right} T {top} B {bottom} px",
        )
        scale = (bb[2] - bb[0]) / lockup_width
        if scale >= 0.9:
            pixel = im.getpixel((round(bb[0] + probe_x * scale), round(bb[1] + probe_y * scale)))
            report(
                not is_olive(pixel),
                f"2 no show-through, {label}",
                f"probe pixel in the F's upper bar = {pixel}",
            )


# --------------------------------------------------------------- criterion 5

TOLERANCE_UNITS = 0.5
UNIT_ZOOM = 8  # pixels per lockup unit when measuring the vector sources
ICON_GROUP = re.compile(r'<g transform="translate\(-97\.01 -116\.07\) scale\(4\.2363\)">.*?</g>', re.S)
WORDMARK = re.compile(r'<path id="wordmark"[^>]*/>')
TAGLINE = re.compile(r'<path id="tagline"[^>]*/>')
VIEW = (-50, -50, 1000, 400)  # lockup units


def steepest_drop(profile) -> int:
    """Index of the first empty row after the largest fall in a row-by-row ink profile.

    For a line of text this is the baseline: the flat bottoms of most letters end there, the
    descenders (y, comma) and the overshoot of round letters only thin out the rows below.
    """
    values = list(profile) + [0]
    return max(range(len(profile)), key=lambda r: values[r] - values[r + 1]) + 1


def row_profile(mask: Image.Image):
    return list(mask.resize((1, mask.size[1]), Image.BOX).getdata())


def units_measure(content: str):
    """(x0, y0, x1, y1, baseline) of drawn lockup content in lockup units."""
    width, height = VIEW[2] * UNIT_ZOOM, VIEW[3] * UNIT_ZOOM
    svg = (
        f'<svg xmlns="http://www.w3.org/2000/svg" width="{width}" height="{height}" '
        f'viewBox="{VIEW[0]} {VIEW[1]} {VIEW[2]} {VIEW[3]}">{content}</svg>'
    )
    with tempfile.TemporaryDirectory() as tmp:
        src, out = Path(tmp) / "part.svg", Path(tmp) / "part.png"
        src.write_text(svg)
        subprocess.run(["rsvg-convert", "-w", str(width), "-h", str(height), str(src), "-o", str(out)], check=True)
        alpha = Image.open(out).convert("RGBA").getchannel("A")
    mask = alpha.point(lambda a: 255 if a > 20 else 0)
    x0, y0, x1, y1 = mask.getbbox()
    baseline = steepest_drop(row_profile(mask.crop((0, y0, width, y1)))) + y0
    return (
        x0 / UNIT_ZOOM + VIEW[0],
        y0 / UNIT_ZOOM + VIEW[1],
        x1 / UNIT_ZOOM + VIEW[0],
        y1 / UNIT_ZOOM + VIEW[1],
        baseline / UNIT_ZOOM + VIEW[1],
    )


def lockup_parts(svg: Path):
    """(icon, wordmark, tagline) measured in lockup units."""
    text = svg.read_text()
    return tuple(
        units_measure(pattern.search(text).group(0)) for pattern in (ICON_GROUP, WORDMARK, TAGLINE)
    )


def check_text_block_vectors() -> None:
    for name in ("banner.svg", "readme/banner-dark.svg", "readme/banner-light.svg"):
        icon, wordmark, tagline = lockup_parts(ART / name)
        gap = tagline[4] - icon[3]
        report(
            abs(gap) <= TOLERANCE_UNITS,
            f"5 text block flush with the icon bottom, {name}",
            f"icon bottom {icon[3]:.2f}, tagline baseline {tagline[4]:.2f}, difference {gap:+.2f} units (limit {TOLERANCE_UNITS})",
        )
        left, right = tagline[0] - wordmark[0], tagline[2] - wordmark[2]
        report(
            abs(left) <= TOLERANCE_UNITS and abs(right) <= TOLERANCE_UNITS,
            f"5 tagline as wide as the wordmark, {name}",
            f"wordmark x {wordmark[0]:.2f}-{wordmark[2]:.2f} (width {wordmark[2] - wordmark[0]:.2f}), "
            f"tagline x {tagline[0]:.2f}-{tagline[2]:.2f} (width {tagline[2] - tagline[0]:.2f}); "
            f"left {left:+.2f}, right {right:+.2f} units (limit {TOLERANCE_UNITS})",
        )


def ink_mask(im: Image.Image, kind: str) -> Image.Image:
    if kind == "alpha":
        return im.getchannel("A").point(lambda a: 255 if a > 20 else 0)
    rgb = Image.merge("RGB", im.split()[:3])
    r, g, b = ImageChops.difference(rgb, Image.new("RGB", im.size, BACKGROUND)).split()
    total = ImageChops.add(ImageChops.add(r, g), b)
    return total.point(lambda v: 255 if v > 40 else 0)


def check_text_block_pngs() -> None:
    lockup_width, _ = lockup_geometry()
    icon, _wordmark, _tagline = lockup_parts(ART / "readme" / "banner-dark.svg")
    for path, size, kind in LOCKUPS:
        label = path.relative_to(ROOT).as_posix()
        im = Image.open(path).convert("RGBA")
        mask = ink_mask(im, kind)
        bb = mask.getbbox()
        scale = (bb[2] - bb[0]) / lockup_width
        tolerance = max(TOLERANCE_UNITS * scale, 1.0)
        # split between the icon and the text: halfway through the gap in the lockup
        split = round(bb[0] + (icon[2] + 12.7) * scale)
        icon_bottom = mask.crop((bb[0], 0, split, size[1])).getbbox()[3]
        text = mask.crop((split, 0, size[0], size[1]))
        rows = text.getprojection()[1]
        bands, start = [], None
        for y, value in enumerate(list(rows) + [0]):
            if value and start is None:
                start = y
            elif not value and start is not None:
                bands.append((start, y))
                start = None
        if len(bands) != 2:
            report(False, f"5 text block, {label}", f"expected 2 text lines (wordmark, tagline), found {len(bands)}")
            continue
        (w0, w1), (t0, t1) = bands
        wordmark = text.crop((0, w0, text.size[0], w1)).getbbox()
        tagline = text.crop((0, t0, text.size[0], t1)).getbbox()
        baseline = t0 + steepest_drop(row_profile(text.crop((0, t0, text.size[0], t1))))
        gap = baseline - icon_bottom
        report(
            abs(gap) <= tolerance,
            f"5 text block flush with the icon bottom, {label}",
            f"icon bottom row {icon_bottom}, tagline baseline row {baseline}, difference {gap:+d} px "
            f"= {gap / scale:+.2f} units (limit {tolerance:.2f} px = {tolerance / scale:.2f} units)",
        )
        left, right = tagline[0] - wordmark[0], tagline[2] - wordmark[2]
        report(
            abs(left) <= tolerance and abs(right) <= tolerance,
            f"5 tagline as wide as the wordmark, {label}",
            f"wordmark width {wordmark[2] - wordmark[0]} px, tagline width {tagline[2] - tagline[0]} px; "
            f"left {left:+d}, right {right:+d} px (limit {tolerance:.2f} px = {tolerance / scale:.2f} units); "
            f"tagline cap height {baseline - t0} px, whole line {t1 - t0} px",
        )


def main() -> int:
    check_icon_centered()
    check_no_show_through()
    check_monogram()
    check_lockups()
    check_text_block_vectors()
    check_text_block_pngs()
    failed = [label for ok, label in RESULTS if not ok]
    print()
    print(f"{len(RESULTS) - len(failed)} passed, {len(failed)} failed")
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
