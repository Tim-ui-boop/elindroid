#!/usr/bin/env bash
# Fetches the pinned runtime inputs and builds elindroid/runtime.txz.
# Adapted from D2Android (MIT License). No Diablo II components are fetched.
set -euo pipefail

RUNTIME_VERSION=1
BOX64_VERSION=0.4.4
DXVK_VERSION=2.4.1

REPO_DIR="$(cd "$(dirname "$0")/.." && pwd)"
CACHE_DIR="${ELIN_CACHE_DIR:-$HOME/.cache/elindroid}"
OUT_DIR="${1:-$REPO_DIR/winlator/app/src/main/assets/elindroid}"
mkdir -p "$CACHE_DIR" "$OUT_DIR"

PACKAGE=at.elindroid

# Pinned Winlator 11.2 pieces (same pins D2Android 1.6.2 uses). SHA-256 is verified for each.
WINLATOR_COMMIT=3981d86efa4f333b2a34a7da8b6521476cd8c8b9
BASE="https://raw.githubusercontent.com/brunodev85/winlator-app/$WINLATOR_COMMIT/app/src/main/assets"
SRC="$CACHE_DIR/winlator-11.2-assets"
WINE="$CACHE_DIR/wine-9.2-x86_64.txz"
. "$REPO_DIR/tools/blocks.sh"

SOURCES="
rootfs.tzst aeea2938cc63b0708cb2da999b5a0e3915229b6ab4eac13de061c87f34ffc1dc
rootfs_patches.tzst 49ab7a5158ef7ccff5ae96dfd539df48483454ed11c0d6788a4f95e0104c864a
box64/box64-$BOX64_VERSION.tzst e1a34fed50bb38ef7fbf51ad5e5b9a76ec4c8178f9cfb4b9f6def0497f2f446c
dxwrapper/dxvk-$DXVK_VERSION.tzst 897cc48500241006c15c62f200e9a6e1ea8a674bd285da25df6f68fdcdbfe42e
"

echo "$SOURCES" | while read -r path sha; do
  [ -n "$path" ] || continue
  fetch_block "winlator-11.2/$path" "$sha" "$SRC/$path" "$BASE/$path" || exit 1
done

[ -s "$WINE" ] || bash "$REPO_DIR/tools/fetch-wine.sh"

# Optional: bake an Adreno driver into the runtime. The launcher can also import one at
# runtime (file picker), which is the default: nothing is redistributed in the APK.
TURNIP_ZIP="${ELIN_TURNIP_ZIP:-}"
EXTRA_ARGS=()
if [ -n "$TURNIP_ZIP" ]; then
  [ -s "$TURNIP_ZIP" ] || { echo "ELIN_TURNIP_ZIP points to a missing file: $TURNIP_ZIP" >&2; exit 1; }
  EXTRA_ARGS+=(--turnip-zip "$TURNIP_ZIP")
fi

ALSA_PLUGIN="$REPO_DIR/tools/alsa-plugin/module_pcm_android_aserver_elin.c"

if ! command -v aarch64-linux-gnu-gcc >/dev/null || [ ! -f /usr/include/alsa/asoundlib.h ] || [ ! -f /usr/include/X11/Xlib.h ]; then
  if [ -n "${CI:-}" ]; then
    sudo apt-get update -q && sudo apt-get install -y -q gcc-aarch64-linux-gnu libasound2-dev libx11-dev
  else
    echo "need gcc-aarch64-linux-gnu and libasound2-dev (see README)" >&2; exit 1
  fi
fi

key=$( { echo "$RUNTIME_VERSION"; echo "$PACKAGE"; echo "$SOURCES"; sha256sum "$WINE" "$REPO_DIR/tools/build-runtime.py" "$REPO_DIR/tools/alsa-plugin/module_pcm_android_aserver_elin.c" | cut -d' ' -f1; [ -z "$TURNIP_ZIP" ] || sha256sum "$TURNIP_ZIP" | cut -d' ' -f1; } | sha256sum | cut -c1-16)
cached="$CACHE_DIR/runtime-$key.txz"
if [ ! -s "$cached" ] || [ ! -s "$cached.info" ]; then
  python3 -I "$REPO_DIR/tools/build-runtime.py" --winlator-assets "$SRC" --wine "$WINE" \
    --version "$RUNTIME_VERSION-$key" --out "$CACHE_DIR/runtime-build.txz" --alsa-plugin-src "$ALSA_PLUGIN" \
    --package "$PACKAGE" --work "$CACHE_DIR/runtime-work" "${EXTRA_ARGS[@]}"
  mv "$CACHE_DIR/runtime-info.txt" "$cached.info"
  mv "$CACHE_DIR/runtime-build.txz" "$cached"
fi
cp "$cached" "$OUT_DIR/runtime.txz"
cp "$cached.info" "$OUT_DIR/runtime-info.txt"
ls -l "$OUT_DIR/runtime.txz"
cat "$OUT_DIR/runtime-info.txt"
