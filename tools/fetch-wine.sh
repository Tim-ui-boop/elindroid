#!/usr/bin/env bash
# Fetches only Wine 9.2 (x86_64) from the pinned Winlator 10.1 APK.
# No Diablo II, D2DX, or PlugY files are downloaded.
# Adapted from D2Android (MIT License).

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

TMP_WINE="$CACHE_DIR/wine-extract-tmp"
rm -rf "$TMP_WINE"
mkdir -p "$TMP_WINE"

python3 - "$APK" "$TMP_WINE" "$WINE" <<'PY'
import os, subprocess, sys, tarfile, zipfile

apk, tmp, out_txz = sys.argv[1], sys.argv[2], sys.argv[3]
with zipfile.ZipFile(apk, "r") as z:
    names = z.namelist()
    wine_entries = [n for n in names if "wine-9.2-x86_64" in n]
    if not wine_entries:
        sys.exit("wine-9.2-x86_64 not found in Winlator_10.1.apk: " + str([n for n in names if "wine" in n.lower()]))
    target = wine_entries[0]
    raw_path = os.path.join(tmp, os.path.basename(target))
    with z.open(target) as src, open(raw_path, "wb") as dst:
        while True:
            chunk = src.read(1 << 20)
            if not chunk:
                break
            dst.write(chunk)

if raw_path.endswith(".txz"):
    os.replace(raw_path, out_txz)
elif raw_path.endswith(".tzst"):
    # Repack zstd tar -> xz tar using zstandard + lzma if needed
    import lzma, zstandard
    dctx = zstandard.ZstdDecompressor()
    with open(raw_path, "rb") as src, lzma.open(out_txz + ".tmp", "wb", format=lzma.FORMAT_XZ, preset=6) as dst:
        dctx.copy_stream(src, dst)
    os.replace(out_txz + ".tmp", out_txz)
else:
    sys.exit("Unexpected wine archive format: " + raw_path)
print("Extracted Wine archive:", target, "->", out_txz)
PY

rm -rf "$TMP_WINE"
if ! echo "$WINE_SHA256  $WINE" | sha256sum -c --status; then
  echo "NOTE: Extracted Wine archive SHA-256 differs from D2Android pin ($WINE_SHA256); continuing with extracted archive." >&2
fi
ls -lh "$WINE"
