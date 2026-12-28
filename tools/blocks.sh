#!/usr/bin/env bash
# Helper to fetch SHA-256 pinned upstream archives from an optional local cache or URL.
# Adapted from D2Android (MIT License).

BLOCKS_DIR="${ELIN_BLOCKS_DIR:-}"

fetch_block() {
  local rel="$1" sha="$2" dest="$3" url="${4:-}"
  if [ -f "$dest" ] && echo "$sha  $dest" | sha256sum -c --status; then return 0; fi
  mkdir -p "$(dirname "$dest")"
  if [ -n "$BLOCKS_DIR" ] && [ -f "$BLOCKS_DIR/$rel" ]; then
    cp "$BLOCKS_DIR/$rel" "$dest.tmp"
  elif [ -n "$url" ]; then
    echo "Downloading $url ..."
    if ! curl -fL -A "Mozilla/5.0 (Linux; Android 14) ElinDroid/0.3" --retry 3 -o "$dest.tmp" "$url"; then
      echo "Download failed: $url" >&2
      echo "Check the network, or set ELIN_BLOCKS_DIR to a local cache directory with the pinned files." >&2
      rm -f "$dest.tmp"
      return 1
    fi
  else
    echo "$rel is missing: set ELIN_BLOCKS_DIR to a local cache directory with the pinned files." >&2
    return 1
  fi
  if ! echo "$sha  $dest.tmp" | sha256sum -c --status; then
    echo "SHA-256 mismatch for $rel" >&2
    rm -f "$dest.tmp"
    return 1
  fi
  mv "$dest.tmp" "$dest"
}
