# Art

Launcher, shortcut, and banner artwork for the app.

The launcher icon is an adaptive icon: a lime (`#C6F432`) folder with an offset
back plane, carrying an "MF" monogram cut out in negative space, on a
near-black background (`#0B0F0C`). The monogram is drawn geometrically, so no
font is used or bundled.

`launcher_icon.svg` is the full icon, `launcher_icon_foreground.svg` and
`launcher_icon_background.svg` are the adaptive icon layers, and
`launcher_icon_monochrome.svg` is the themed-icon layer.

To regenerate the launcher PNGs (legacy densities, round variant, Play Store
512 px, and web), run `./generate-png.sh` in this directory (requires
`rsvg-convert` and Python 3 with Pillow). Then run `./deploy-png.sh` to copy
them into `app/src/main/res` and Fastlane metadata. Shortcut and banner
regeneration still uses Inkscape when it is installed.

The `readme/` directory holds the README banner for light and dark
backgrounds and a social preview image.

`generate_lockups.py` centers the logo and wordmark lockup (horizontally and
vertically) and renders the banner PNGs (TV banner, README banners) with
`rsvg-convert`, so it works without Inkscape. It also composes the two images
that have no SVG source, the Play Store feature graphic and the social preview.
The 320x180 TV banner of the app (`banner-xhdpi.png`) is rendered without the
tagline, which would be about 5 px tall there. Run `./generate_lockups.py` and
then `./deploy-png.sh`.

The weight of the monogram and of the lockup text comes in variants, `a`
(slightly bolder) and `b` (clearly bolder). `monogram.py` builds the monogram
outline from its stroke widths (bounding box and the gap of 8 to the folder
are fixed) and rewrites all copies of it. `lockup_text.py` sets the wordmark
"Explorer" and the tagline with kerning and writes the outlines into the three
lockup SVGs. The font is Space Grotesk, a variable font under the SIL Open Font
License 1.1 (<https://github.com/floriankarsten/space-grotesk>). It is not
bundled; the script header says which file to download. `apply-logo-variant.sh
a|b` runs both scripts, regenerates all PNGs and runs the geometry check.
`monogram_montage.py` renders the before/after comparison of the icon.

`check_geometry.py` measures the result: the icon mark is centered in the
adaptive-icon canvas, the back plane does not show through the monogram, the
monogram is centered in the folder, and every lockup has equal margins on the
left and right, top and bottom. Run `python3 check_geometry.py` after changing
the artwork; it exits with an error if a check fails.
