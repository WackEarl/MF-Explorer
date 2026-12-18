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
