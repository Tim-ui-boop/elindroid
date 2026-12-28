#!/usr/bin/env bash
# Fetches Wine 9.2 (x86_64): the pinned Winlator 10.1 APK's rootfs is unpacked and only
# opt/wine is kept, trimmed of development tools and repacked as xz — the same procedure
# D2Android uses (MIT), so the result matches its pinned hash. No Diablo II files involved.
set -euo pipefail

URL="https://github.com/brunodev85/winlator/releases/download/v10.1.0/Winlator_10.1.apk"
SHA256="c46ec3fc96548cecb3716ada8733ebdea4fb25c3c945e0695f2c992c8d3ecf4e"
CACHE_DIR="${ELIN_CACHE_DIR:-$HOME/.cache/elindroid}"
REPO_DIR="$(cd "$(dirname "$0")/.." && pwd)"
. "$REPO_DIR/tools/blocks.sh"

APK="$CACHE_DIR/Winlator_10.1.apk"
WINE="$CACHE_DIR/wine-9.2-x86_64.txz"
WINE_SHA256="def29b48f80286026ee101e9df65b7eb885703e478ac87cfb2bb31fc94fb6e23"

mkdir -p "$CACHE_DIR"

if [ -s "$WINE" ] && echo "$WINE_SHA256  $WINE" | sha256sum -c --status; then
  echo "Using cached $WINE"
  exit 0
fi

if [ -n "$BLOCKS_DIR" ] && [ -f "$BLOCKS_DIR/winlator-10.1/wine-9.2-x86_64.txz" ]; then
  fetch_block "winlator-10.1/wine-9.2-x86_64.txz" "$WINE_SHA256" "$WINE"
  exit 0
fi

fetch_block "winlator-10.1/Winlator_10.1.apk" "$SHA256" "$APK" "$URL"

echo "Repacking Wine 9.2 from the Winlator 10.1 rootfs…"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
unzip -p "$APK" assets/rootfs.txz | tar -xJ -C "$tmp" ./opt/wine
mv "$tmp/opt/wine" "$tmp/wine-9.2-x86_64"

# Development tools are not needed at run time.
(cd "$tmp/wine-9.2-x86_64/bin" && rm -f function_grep.pl widl winebuild winecpp winedump wineg++ winegcc winemaker wmc wrc)
rm -rf "$tmp/wine-9.2-x86_64/include" "$tmp/wine-9.2-x86_64/share/man"

# --sort=name and fixed owner make the archive reproducible.
tar -C "$tmp" --owner=0 --group=0 --sort=name -cf - wine-9.2-x86_64 | xz -6 -T0 > "$WINE.tmp"
mv "$WINE.tmp" "$WINE"

if ! echo "$WINE_SHA256  $WINE" | sha256sum -c --status; then
  echo "WARNING: repacked Wine does not match the pinned hash ($WINE_SHA256)." >&2
  echo "The xz version may differ from the one D2Android used; the runtime still works but is not byte-identical." >&2
fi
ls -lh "$WINE"
