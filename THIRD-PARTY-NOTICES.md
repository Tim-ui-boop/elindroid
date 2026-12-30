# ElinDroid — third-party notices

ElinDroid is an unofficial fan project. It contains **no files from Elin or Lafrontier**;
you need your own copy of the game. Elin is a trademark of its respective owner.

## Source code in this repository

| Path | Origin | Licence |
|---|---|---|
| `winlator/app/src/main/java/com/winlator/{alsaserver,core,inputcontrols,math,renderer,sysvshm,widget,winhandler,xconnector,xenvironment,xserver}/`, `winlator/app/src/main/cpp/`, `winlator/gradle*`, `winlator/LICENSE` | Winlator 11.2 (https://github.com/brunodev85/winlator-app, commit `3981d86e`) as modified by D2Android 1.6.2 (https://github.com/N1v0k/D2Android-Releases) | GNU LGPL 2.1 (`winlator/LICENSE`) |
| `winlator/app/src/main/java/com/winlator/d2/` (small helper shims kept so the LGPL core compiles unchanged), `tools/blocks.sh`, `tools/binpatch.py`, `tools/patches/` | D2Android 1.6.2 (`source/tools`, `source/LICENSE`), modified | MIT (`LICENSE`), Copyright (c) 2026 The D2Android authors |
| `winlator/app/src/main/java/com/elindroid/`, `winlator/app/build.gradle`, manifest, resources, `tools/build-runtime.{sh,py}` | ElinDroid | MIT (`LICENSE`) |
| `tools/unity/prepare_unity.sh`, `tools/unity/patch_libunity.py`, `tools/unity/xar_extract.py`, and (from Stage 2 on) the native Unity module `unity-native/` | Ported from StormDroid (https://github.com/udarmolota/StormDroid), Copyright (c) 2026 udarmolota, modified for ElinDroid | GNU GPL-3.0 (`LICENSE-native`) |

Files taken from Winlator carry the marker "Modified by D2Android" on their first line; their
licence remains LGPL 2.1. The MIT licence covers D2Android's and ElinDroid's own Wine-route code only.
The native Unity route (`tools/unity/`, `unity-native/`) is GPL-3.0 and carries the same GPL-3.0
section 7 additional permission StormDroid uses for linking the Unity runtime (see `LICENSE-native`
and the notice below); it is not merged into the MIT launcher code.

## Native Unity route (GPL-3.0)

`tools/unity/` and the `unity-native/` module come from StormDroid
(https://github.com/udarmolota/StormDroid), Copyright (c) 2026 udarmolota, licensed GNU GPL-3.0.

Additional permission under GNU GPL version 3 section 7: if you modify this Program, or any covered
work, by linking or combining it with the Unity runtime (the Unity Android player libraries such as
libunity.so and libmain.so, and the UnityEngine managed modules, published by Unity Technologies),
containing parts covered by the terms of the Unity license, the licensor of this Program grants you
additional permission to convey the resulting work. Corresponding Source for a non-source form of
such a combination does not include the source code for the Unity runtime used, but includes the
source code of the parts of this Program that are combined with it. Unity's binaries are never
committed: `tools/unity/prepare_unity.sh` extracts them from Unity's own 2021.3.45f2 Android
Support package and Linux editor.

Bundled inside `unity-native/` (committed):

| Component | Licence | Notes |
|---|---|---|
| `unity-native/src/main/jniLibs/arm64-v8a/libmonobdwgc-2.0.so`, `libmono-native.so` | MIT (Mono, Unity fork) | Unity's ARM64 Mono runtime + native helper, taken from StormDroid's jniLibs (Mono commit `c11bc9adba`, built for Android ARM64) |
| `unity-native/src/main/cpp/liblinkernsbypass/` | BSD-2-Clause, Copyright (c) 2021 Billy Laws | linker-namespace helper for running a custom Vulkan driver |
| `unity-native/src/main/cpp/vkshim/bc/etcpak/` | BSD-3-Clause, Copyright (c) 2013-2022 Bartosz Taudul | ETC2/EAC block encoder (BC texture conversion) |
| `unity-native/src/main/cpp/vkshim/bc/etcpak/bcdec.h` | MIT or the Unlicense, Copyright (c) 2022 Sergii Kudlai | BC block decoder (BC texture conversion) |
| `libsteam_api64.so` (built from `steam_stub/steam_api64_stub.c`) | GPL-3.0 (StormDroid original work) | ARM64 stub answering "Steam is not running" for the game's Steamworks.NET |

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
