#!/usr/bin/env bash
# Fetches the pinned bionic Proton runtime inputs and builds elindroid/runtime.txz.
# No game files and no graphics driver are fetched or included by default.
set -euo pipefail

RUNTIME_VERSION=6
PROTON_TAG=proton-11.0-3-20261226
FEX_VERSION=2612
DXVK_VERSION=2.7.1-1
DXVK_SAREK_VERSION=1.11.0
WRAPPER_VERSION=20261227.1
GNAUDIO_ASSET_REV=6ae3e6a74c88b8b30fefef6b13d741d6743fc965

REPO_DIR="$(cd "$(dirname "$0")/.." && pwd)"
CACHE_DIR="${ELIN_CACHE_DIR:-$HOME/.cache/elindroid}"
OUT_DIR="${1:-$REPO_DIR/winlator/app/src/main/assets/elindroid}"
mkdir -p "$CACHE_DIR" "$OUT_DIR"

PACKAGE=at.elindroid
SRC="$CACHE_DIR/proton-bionic"
. "$REPO_DIR/tools/blocks.sh"

# All archives are SHA-256 verified before extraction.
SOURCES="
imagefs_bionic.txz 368db62bfc58b72c97e5169bda9aa64d4246f07964c447e27c79a065e7e9c48b https://downloads.gamenative.app/imagefs_bionic.txz
proton-wine-11.0-3-arm64ec.wcp.xz 02ddcd6a9690918b92c95a0c8d7688272bd50707253de74049fce6979810b96f https://github.com/GameNative/proton-wine/releases/download/$PROTON_TAG/proton-wine-11.0-3-arm64ec.wcp.xz
FEXCore-$FEX_VERSION.wcp d1c309e46a9181f1e71bd9545de7ac40b084423663d6f88686427cbb7813fd99 https://github.com/Arihany/WinlatorWCPHub/releases/download/FEXCore/FEXCore-$FEX_VERSION.wcp
dxvk-gplasync-arm64ec-$DXVK_VERSION.wcp 227aa11dd7eddf94137b6eeea2808dc1ff3f60bd7d58c9dd78586ea1be976646 https://github.com/Arihany/WinlatorWCPHub/releases/download/DXVK-GPLASYNC-ARM64EC/dxvk-gplasync-arm64ec-$DXVK_VERSION.wcp
dxvk-sarek-async-arm64ec-$DXVK_SAREK_VERSION.wcp 11d457213427f939e761c18c3621585f7a52004b210bdefb489b924f2761d15b https://github.com/Arihany/WinlatorWCPHub/releases/download/DXVK-SAREK-ASYNC-ARM64EC/dxvk-sarek-async-arm64ec-$DXVK_SAREK_VERSION.wcp
wrapper-gamenative-$WRAPPER_VERSION.tzst f82662af69ac3faeb4e4ae54738d475459a46a34eeb2f777eb8f3ce508199579 https://downloads.gamenative.app/graphics_driver/wrapper-gamenative-$WRAPPER_VERSION.tzst
gamenative-audio-guest.tzst 0e6697b92dd78a5890ed4d4cb8da88b4fe82c4e994e6541463ac8f056bb03809 https://raw.githubusercontent.com/utkarshdalal/GameNative/master/app/src/main/assets/gamenative-audio-guest.tzst
"

echo "$SOURCES" | while read -r name sha url; do
  [ -n "$name" ] || continue
  fetch_block "proton-bionic/$name" "$sha" "$SRC/$name" "$url" || exit 1
done

# Optional: bake an Adreno driver into the runtime. The default is user-imported via file picker.
TURNIP_ZIP="${ELIN_TURNIP_ZIP:-}"
EXTRA_ARGS=()
if [ -n "$TURNIP_ZIP" ]; then
  [ -s "$TURNIP_ZIP" ] || { echo "ELIN_TURNIP_ZIP points to a missing file: $TURNIP_ZIP" >&2; exit 1; }
  EXTRA_ARGS+=(--turnip-zip "$TURNIP_ZIP")
fi

key=$( { echo "$RUNTIME_VERSION"; echo "$PACKAGE"; echo "$SOURCES"; sha256sum "$REPO_DIR/tools/build-runtime.py" | cut -d' ' -f1; [ -z "$TURNIP_ZIP" ] || sha256sum "$TURNIP_ZIP" | cut -d' ' -f1; } | sha256sum | cut -c1-16)
cached="$CACHE_DIR/runtime-$key.txz"
if [ ! -s "$cached" ] || [ ! -s "$cached.info" ]; then
  python3 -I "$REPO_DIR/tools/build-runtime.py" \
    --imagefs "$SRC/imagefs_bionic.txz" \
    --proton "$SRC/proton-wine-11.0-3-arm64ec.wcp.xz" \
    --fex "$SRC/FEXCore-$FEX_VERSION.wcp" \
    --dxvk "$SRC/dxvk-gplasync-arm64ec-$DXVK_VERSION.wcp" \
    --dxvk-sarek "$SRC/dxvk-sarek-async-arm64ec-$DXVK_SAREK_VERSION.wcp" \
    --wrapper "$SRC/wrapper-gamenative-$WRAPPER_VERSION.tzst" \
    --gnaudio "$SRC/gamenative-audio-guest.tzst" \
    --version "$RUNTIME_VERSION-$key" \
    --out "$CACHE_DIR/runtime-build.txz" \
    --package "$PACKAGE" \
    --work "$CACHE_DIR/runtime-work" \
    "${EXTRA_ARGS[@]}"
  mv "$CACHE_DIR/runtime-info.txt" "$cached.info"
  mv "$CACHE_DIR/runtime-build.txz" "$cached"
fi
cp "$cached" "$OUT_DIR/runtime.txz"
cp "$cached.info" "$OUT_DIR/runtime-info.txt"
ls -lh "$OUT_DIR/runtime.txz"
cat "$OUT_DIR/runtime-info.txt"
