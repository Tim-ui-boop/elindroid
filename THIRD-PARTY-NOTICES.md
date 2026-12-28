# ElinDroid — third-party notices

ElinDroid is an unofficial fan project. It contains **no files from Elin or Lafrontier**;
you need your own copy of the game. Elin is a trademark of its respective owner.

## Source code in this repository

| Path | Origin | Licence |
|---|---|---|
| `winlator/app/src/main/java/com/winlator/{alsaserver,core,inputcontrols,math,renderer,sysvshm,widget,winhandler,xconnector,xenvironment,xserver}/`, `winlator/app/src/main/cpp/`, `winlator/gradle*`, `winlator/LICENSE` | Winlator 11.2 (https://github.com/brunodev85/winlator-app, commit `3981d86e`) as modified by D2Android 1.6.2 (https://github.com/N1v0k/D2Android-Releases) | GNU LGPL 2.1 (`winlator/LICENSE`) |
| `winlator/app/src/main/java/com/winlator/d2/` (trace, frame counters, move ledger: small helper shims kept so the LGPL core compiles unchanged), `tools/build-runtime.{sh,py}`, `tools/blocks.sh`, `tools/fetch-wine.sh`, `tools/alsa-plugin/`, `tools/binpatch.py`, `tools/patches/` | D2Android 1.6.2 (`source/tools`, `source/LICENSE`), modified | MIT (`LICENSE`), Copyright (c) 2026 The D2Android authors |
| `winlator/app/src/main/java/com/elindroid/`, `winlator/app/build.gradle`, manifest, resources | ElinDroid | MIT (`LICENSE`) |

Files taken from Winlator carry the marker "Modified by D2Android" on their first line; their
licence remains LGPL 2.1. The MIT licence covers D2Android's and ElinDroid's own code only.

## Components downloaded at build time (not committed)

Each is fetched from its original upstream location and verified by SHA-256.

| Component | Version | Source | Licence |
|---|---|---|---|
| Wine (x86_64 build, repacked) | 9.2 | Winlator 10.1 release assets (https://github.com/brunodev85/winlator) | LGPL 2.1+ (Wine) |
| Rootfs (Ubuntu-based userland, trimmed) | Winlator 11.2 | https://github.com/brunodev85/winlator-app | Various (Ubuntu packages); see `winlator/app/src/main/assets/licenses/` |
| Box64 (Android ARM64) | 0.4.4 | https://github.com/ptitSeb/box64 | MIT |
| DXVK | 2.4.1 | https://github.com/doitsujin/dxvk (via Winlator's assets) | Zlib |
| Turnip (Mesa Vulkan for Adreno) | user-supplied AdrenoTools package | see `driver/README.md` | MIT (Mesa) |

## Android libraries

AndroidX (AppCompat, Preference), Material Components (Apache 2.0), Apache Commons Compress
(Apache 2.0), XZ for Java (Public Domain / 0BSD).

## Redistribution

Because the app links LGPL 2.1 components, every binary release is accompanied by the
corresponding source (this repository at the release tag) and this notice.
