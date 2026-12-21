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
The 320x180 TV banner of the app (`banner-xhdpi.png`) has the same layout as the
others; its tagline is small (about 7 px cap height) but readable. Run
`./generate_lockups.py` and then `./deploy-png.sh`.

The weight of the monogram and of the lockup text comes in variants, `a`
(slightly bolder) and `b` (clearly bolder). `monogram.py` builds the monogram
outline from its stroke widths (bounding box and the gap of 8 to the folder
are fixed) and rewrites all copies of it. `lockup_text.py` sets the wordmark
"Explorer" and the tagline with kerning and writes the outlines into the three
lockup SVGs. The layout of the lockup is that of the original: the wordmark stands
next to the MF in the icon, the baseline of the tagline is flush with the bottom
edge of the icon, and the tagline is exactly as wide as the wordmark above it (its
tracking is solved for that, left and right edges flush). `lockup_text.py` needs
Python packages `fonttools` and `uharfbuzz` (`pip install fonttools uharfbuzz`)
in addition to Pillow, and the font: Space Grotesk, a variable font under the SIL
Open Font License 1.1 (<https://github.com/floriankarsten/space-grotesk>, file
`fonts/ttf/SpaceGrotesk[wght].ttf`). The font is not bundled. `apply-logo-variant.sh
a|b` runs both scripts, regenerates all PNGs and runs the geometry check:

    SPACE_GROTESK=/path/to/SpaceGrotesk[wght].ttf art/apply-logo-variant.sh b

`monogram_montage.py` renders the before/after comparison of the icon.

`check_geometry.py` measures the result: the icon mark is centered in the
adaptive-icon canvas, the back plane does not show through the monogram, the
monogram is centered in the folder, every lockup has equal margins on the
left and right, top and bottom, the text block is flush with the bottom edge of
the icon, and the tagline is as wide as the wordmark (0.5 lockup units in the
SVGs; in the PNGs 0.5 units but at least 1 px, which is 3.3 units in the
320x180 banner). Run `python3 check_geometry.py` after changing
the artwork; it exits with an error if a check fails.
