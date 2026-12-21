#!/bin/sh
# Apply a logo weight variant (a = slightly bolder, b = clearly bolder) everywhere:
# monogram in all vector copies, wordmark/tagline typesetting, all PNGs, then the
# geometry check. Needs python3 with Pillow, fontTools and uharfbuzz, rsvg-convert,
# and the Space Grotesk variable font (see lockup_text.py):
#
#   SPACE_GROTESK=/path/to/SpaceGrotesk[wght].ttf art/apply-logo-variant.sh b
set -eu

variant=${1:?usage: apply-logo-variant.sh a|b}
font=${SPACE_GROTESK:?set SPACE_GROTESK to the SpaceGrotesk[wght].ttf path}
root=$(cd "$(dirname "$0")/.." && pwd)
cd "$root"

python3 art/monogram.py apply "$variant"
python3 art/lockup_text.py --font "$font" apply "$variant"
(cd art && ./generate-png.sh && python3 generate_lockups.py && ./deploy-png.sh)
python3 art/check_geometry.py
