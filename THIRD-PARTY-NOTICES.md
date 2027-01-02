# ElinDroid — third-party notices

ElinDroid is an unofficial fan project. It contains **no files from Elin or Lafrontier**;
you need your own copy of the game. Elin is a trademark of its respective owner.

## Source code in this repository

| Path | Origin | Licence |
|---|---|---|
| `winlator/app/src/main/java/com/elindroid/` (excluding `NativeLaunch.java`), `winlator/app/build.gradle`, manifest, resources | ElinDroid | MIT (`LICENSE`) |
| `tools/unity/`, `unity-native/` (except bundled components listed below), `winlator/app/src/main/java/com/elindroid/runtime/NativeLaunch.java` | Ported from StormDroid (https://github.com/udarmolota/StormDroid), Copyright (c) 2026 udarmolota, modified for ElinDroid | GNU GPL-3.0 (`LICENSE-native`) |
| `unity-native/src/main/java/com/elindroid/nativeunity/Native{ControlsEditor,ControlsOverlay,ControlsProfile,InputBinding,TouchOverlay}.java` | ElinDroid original work (virtual controls & input bridge for `unity-native/`) | GNU GPL-3.0 (`LICENSE-native`) |
| `unity-native/src/main/cpp/fastnoise/FastNoiseSIMD*` | FastNoiseSIMD 0.7.0 (https://github.com/Auburn/FastNoiseSIMD), Copyright (c) 2017 Jordan Peck, modified (`FN_ALIGNED_SETS` disabled for unaligned managed arrays) | MIT |
| `unity-native/src/main/cpp/fastnoise/ARM/cpu-features.{c,h}` | Android Open Source Project (`cpufeatures` bundled in FastNoiseSIMD), Copyright (C) 2010 The Android Open Source Project | BSD-2-Clause |
| `unity-native/src/main/cpp/shaderconv/third_party/dxbc-spirv/` | dxbc-spirv (commit `e5fc1fc`, https://github.com/doitsujin/dxbc-spirv), Copyright (c) 2025 Philip Rebohle (SM4/SM5 + SPIR-V subset) | MIT |
| `unity-native/src/main/cpp/shaderconv/third_party/dxbc-spirv/submodules/spirv_headers/` | SPIRV-Headers (`spirv.hpp`, `GLSL.std.450.h`, https://github.com/KhronosGroup/SPIRV-Headers) | MIT-style (Khronos) |
| `unity-native/src/main/cpp/shaderconv/third_party/smolv/` | smol-v (https://github.com/aras-p/smol-v), Copyright (c) 2016-2024 Aras Pranckevicius | MIT / Unlicense |
| `unity-native/src/main/cpp/fastnoise/FastNoiseSIMD_CLib.cpp` | ElinDroid C ABI wrapper matching the 32 exports of `FastNoiseSIMD_CLib.dll` | MIT (`LICENSE`) |

The native Unity engine (`tools/unity/`, `unity-native/`, `NativeLaunch.java`) is GPL-3.0 and
carries the same GPL-3.0 section 7 additional permission StormDroid uses for linking the Unity
runtime (see `LICENSE-native` and the notice below).

## Native Unity engine (GPL-3.0)

`tools/unity/`, `NativeLaunch.java`, and the `unity-native/` module derive from StormDroid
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
| `unity-native/src/main/cpp/liblinkernsbypass/` | BSD-2-Clause, Copyright (c) 2021 Billy Laws | linker-namespace helper for running a custom Vulkan driver (`liblinkernsbypass/LICENSE`) |
| `unity-native/src/main/cpp/vkshim/bc/etcpak/` | BSD-3-Clause, Copyright (c) 2013-2022 Bartosz Taudul | ETC2/EAC block encoder (BC texture conversion) |
| `unity-native/src/main/cpp/vkshim/bc/etcpak/bcdec.h` | MIT or the Unlicense, Copyright (c) 2022 Sergii Kudlai | BC block decoder (BC texture conversion) |
| `unity-native/src/main/cpp/fastnoise/` | MIT (Jordan Peck) / BSD-2-Clause (AOSP `cpu-features`) | ARM64 NEON `libFastNoiseSIMD_CLib.so` matching the 32 exports used by Elin's `Plugins.NoiseSystem.dll` (note: `cpu-features.{c,h}` is committed in the tree, not currently compiled into the Android target) |
| `libsteam_api64.so` (built from `steam_stub/steam_api64_stub.c`) | GPL-3.0 (StormDroid original work) | ARM64 stub answering "Steam is not running" for the game's Steamworks.NET |
| `libelinshader.so` (built from `unity-native/src/main/cpp/shaderconv/`) | MIT (`dxbc-spirv`, `SPIRV-Headers`), MIT / Unlicense (`smol-v`), GPL-3.0 (ElinDroid glue) | In-app D3D11 → Vulkan (SMOL-V, SPIR-V 1.0) shader converter with automatic original-asset backup |

## Components downloaded at build time (not committed)

Each is fetched from its original upstream location (and verified by SHA-256 where applicable).

| Component | Version | Source | Licence |
|---|---|---|---|
| Unity Android Support package (`UnitySetup-Android-Support-for-Editor-2021.3.45f2.pkg`) | 2021.3.45f2 | https://download.unity3d.com/download_unity/88f88f591b2e/MacEditorTargetInstaller/UnitySetup-Android-Support-for-Editor-2021.3.45f2.pkg | Proprietary (Unity Technologies; extracted locally at build time, never committed) |
| Unity Linux editor (`unityjit-linux` Mono BCL subset only) | 2021.3.45f2 | https://download.unity3d.com/download_unity/88f88f591b2e/LinuxEditorInstaller/Unity-2021.3.45f2.tar.xz | Proprietary (Unity Technologies; BCL assemblies extracted at build time, never committed) |
| AndroidX Games Frame Pacing (`androidx.games:games-frame-pacing`) | 1.10.0 | Google Maven | Apache 2.0 |
| AdrenoTools Vulkan driver (optional, user-supplied) | user-supplied zip | see `driver/README.md` | MIT (Mesa Turnip) or vendor licence |

## Android libraries

AndroidX (AppCompat, Activity Compose, Lifecycle, Games Frame Pacing), Jetpack Compose / Material 3
(Apache 2.0), Kotlinx Coroutines (Apache 2.0).

## Redistribution

Because the ElinDroid APK combines GPL-3.0 code (`unity-native/`, `tools/unity/`,
`NativeLaunch.java`) with ElinDroid's MIT launcher code, binary releases are governed by GPL-3.0
(with the section 7 Unity-linking permission above). Every binary release is accompanied by the
corresponding source (this repository at the release tag) and this notice.
