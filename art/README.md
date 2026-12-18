# Art

Launcher, shortcut, and banner artwork for the app.

The launcher icon is an adaptive icon: a gold folder with "MF" lettering on a
single server slab with a slot and a status LED, on a background that fades
from violet (`#3B3486`) to navy (`#1B1740`). The lettering is Outfit SemiBold
converted to paths (SIL Open Font License v1.1,
https://github.com/Outfitio/Outfit-Fonts). No font file is bundled with the
app.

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
