# ElinDroid — third-party notices

ElinDroid is an unofficial fan project. It contains **no files from Elin or Lafrontier**;
you need your own copy of the game. Elin is a trademark of its respective owner.

## Source code in this repository

| Path | Origin | Licence |
|---|---|---|
| `winlator/app/src/main/java/com/winlator/{alsaserver,core,inputcontrols,math,renderer,sysvshm,widget,winhandler,xconnector,xenvironment,xserver}/`, `winlator/app/src/main/cpp/`, `winlator/gradle*`, `winlator/LICENSE` | Winlator 11.2 (https://github.com/brunodev85/winlator-app, commit `3981d86e`) as modified by D2Android 1.6.2 (https://github.com/N1v0k/D2Android-Releases) | GNU LGPL 2.1 (`winlator/LICENSE`) |
| `winlator/app/src/main/java/com/winlator/d2/` (small helper shims kept so the LGPL core compiles unchanged), `tools/blocks.sh`, `tools/binpatch.py`, `tools/patches/` | D2Android 1.6.2 (`source/tools`, `source/LICENSE`), modified | MIT (`LICENSE`), Copyright (c) 2026 The D2Android authors |
| `winlator/app/src/main/java/com/elindroid/`, `winlator/app/build.gradle`, manifest, resources, `tools/build-runtime.{sh,py}` | ElinDroid | MIT (`LICENSE`) |

Files taken from Winlator carry the marker "Modified by D2Android" on their first line; their
licence remains LGPL 2.1. The MIT licence covers D2Android's and ElinDroid's own code only.
No GPLv3 application source code is copied into this repository.

## Components downloaded at build time (not committed)

Each is fetched from its original upstream location and verified by SHA-256.

| Component | Version | Source | Licence |
|---|---|---|---|
| Bionic rootfs (`imagefs_bionic.txz`, trimmed) | GameNative imagefs | https://downloads.gamenative.app/imagefs_bionic.txz | Various (Termux/bionic packages) |
| Proton-Wine (`arm64ec`, bionic) | 11.0-3 (`proton-11.0-3-20261226`) | https://github.com/GameNative/proton-wine | LGPL 2.1+ (Wine/Proton) |
| FEXCore (`arm64ec` emulator DLLs) | 2612 | https://github.com/Arihany/WinlatorWCPHub (upstream: https://github.com/FEX-Emu/FEX) | MIT |
| DXVK (`arm64ec`, gplasync) | 2.7.1-1 | https://github.com/Arihany/WinlatorWCPHub (upstream: https://github.com/doitsujin/dxvk, patch: Ph42oN) | Zlib / libpng |
| DXVK Sarek (`arm64ec`, async, 1.x fallback) | 1.11.0 | https://github.com/Arihany/WinlatorWCPHub (upstream: https://github.com/pythonlover02/DXVK-Sarek) | Zlib / libpng |
| GameNative Audio (`gamenative-audio-guest.tzst`) | rev `6ae3e6a7` | https://github.com/GameNative/gamenative-audio (via GameNative assets) | LGPL 2.1+ |
| Bionic Vulkan wrapper & AdrenoTools hooks | 20261227.1 | https://downloads.gamenative.app/graphics_driver/wrapper-gamenative-20261227.1.tzst (upstream: libadrenotools / bionic-vulkan-wrapper) | MIT / BSD-style |
| Turnip (Mesa Vulkan for Adreno) | user-supplied AdrenoTools zip | see `driver/README.md` | MIT (Mesa) |

## Android libraries

AndroidX (AppCompat, Preference), Material Components (Apache 2.0), Apache Commons Compress
(Apache 2.0), XZ for Java (Public Domain / 0BSD).

## Redistribution

Because the app links LGPL 2.1 components, every binary release is accompanied by the
corresponding source (this repository at the release tag) and this notice.
