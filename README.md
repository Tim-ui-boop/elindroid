# ElinDroid

An unofficial, standalone Android launcher that runs your own Windows copy of **Elin**
(Lafrontier) on an ARM64 Android phone. ElinDroid contains **no game files** and is not affiliated
with or endorsed by Lafrontier.

> **Branch note:** Active development is on the **`native-unity`** branch (the working native
> Unity 2021.3.45f2 ARM64 Vulkan port). The older **`main`** branch holds the experimental Wine /
> Proton-arm64ec + FEXCore + DXVK compatibility runtime kept as a fallback.

## What ElinDroid Is (Native Unity Route — `native-unity`)

Instead of emulating Windows x86-64 through Wine and FEXCore, the **`native-unity`** build runs
Elin's own **Unity 2021.3.45f2** engine natively on Android ARM64:

- **Native Unity ARM64 player + `il2mono`:** Unity's Android player (`libunity.so`, patched by
  `tools/unity/patch_libunity.py`) runs in its own `:unity` process with an `il2cpp`-API shim
  (`unity-native/src/main/cpp/il2mono/`) over Unity's ARM64 Mono runtime (`libmonobdwgc-2.0.so`,
  `libmono-native.so`), paired with Android Mono `UnityEngine*.dll` and `unityjit-linux` BCL
  overrides.
- **Native Vulkan via `vkshim`:** Renders directly on Vulkan (system Adreno driver or custom
  Turnip/AdrenoTools HAL driver via `ELINDROID_VULKAN_DRIVER` using `liblinkernsbypass` +
  `driver_hook.c`). Uses `-force-vulkan -force-gfx-without-build` because Elin's PC `BuildSettings`
  targets D3D11.
- **Offline D3D11 → Vulkan shader repacking:** Elin's Windows `platform 4` shaders are converted
  offline to `platform 18` Vulkan (`ptype=25`, SMOL-V SPIR-V 1.0) across all four asset files
  (`globalgamemanagers.assets`, `resources.assets`, `sharedassets0.assets`, `unity_builtin_extra`)
  so the native player renders real shaders with Adreno 710 BC texture support.
- **Native ARM64 `FastNoiseSIMD_CLib`:** Open-source Jordan Peck FastNoiseSIMD (MIT) compiled with
  ARM64 NEON (`unity-native/src/main/cpp/fastnoise/`) matching all 32 exports used by Elin's
  `Plugins.NoiseSystem.dll`, fixing blank procedural Wilds/ambush maps.
- **Customizable virtual controls & direct input bridge:** `NativeTouchOverlay`,
  `NativeControlsOverlay`, `NativeControlsEditor`, `NativeControlsProfile`, and
  `NativeInputBinding` drive legacy `UnityEngine.Input` mouse/keyboard icalls directly through
  `il2mono/pad.c` (no unreliable `injectEvent` mouse emulation). Includes draggable layout editor,
  profiles, 8-way D-pad, mouse/scroll buttons, modifiers, and searchable keyboard picker.
- **Automatic game data packaging:** `NativeLaunch` packs Elin's data into a stored archive
  (rebuilding automatically when game files change) while keeping saves safe under app-private
  `userdata/`.

## Tested Status (`0.2.16-native`, Snapdragon 6 Gen 1 / Adreno 710, Android 14)

| Area | Status | Notes |
|---|---|---|
| Boot & menus | **Verified on device** | Boots cleanly through language select, character creation, intro, and title menu |
| Gameplay & rendering | **Verified on device** | Playable at ~48–59 fps (1600×747, RSS ~1.1 GB); flashing/neon-tint CB bug fixed |
| Procedural maps / Wilds | **Verified on device** | Fixed by ARM64 NEON `libFastNoiseSIMD_CLib.so` (32/32 exports) |
| Saving & loading | **Verified on device** | Saves/auto-saves cleanly under app `userdata/` |
| Touch & virtual controls | **Verified on device** | Virtual mouse, keyboard, D-pad, scroll, layout editor, and profiles confirmed working |
| Audio | **Runs via Unity/FMOD** | `org.fmod.**` preserved in ProGuard/R8; detailed long-session audio audit still pending |
| `Custom/Liquid` shader link | **Patched offline** | Fixed VS→FS `vec2`→scalar `float` mismatch (`res#1188`, Adreno `-13`); 337/337 pass probe |
| Launcher UI cleanup | **Pending** | Legacy Wine checkboxes/spinners are still visible in `MainActivity` |
| Performance & driver tuning | **Pending** | Profiling `ELINDROID_RENDER_SIZE`, FPS cap, mipmap limit, Swappy, and Turnip vs stock Adreno |
| Mali / non-Adreno GPUs | **Untested** | Tested only on Snapdragon 6 Gen 1 / SM6450 (Adreno 710); BC texture support required |
| Mods / BepInEx 6 | **Untested** | Not yet validated end-to-end on the native Android player |
| In-app shader converter | **Not yet bundled** | Currently run offline on the game's `.assets` files; PC updates require re-running it |

## Key Fixes Shipped on `native-unity`

- **Early boot & Android dirs (`0.2.7`–`0.2.10`):** Fixed `CreateDirectoryRecursive` self-existence
  check, preserved `bitter.jnibridge.**` and `org.fmod.**` in ProGuard/R8 (`a07a6db`), and fixed
  `boot_log_stub` LR clobbering (`8fd5228`).
- **Vulkan startup (`0.2.11`, `fdef61c`):** Added `-force-gfx-without-build` alongside
  `-force-vulkan` so Unity accepts D3D11-built game data on Android Vulkan.
- **Direct input bridge & customizable controls (`0.2.13`–`0.2.15`, `608c5d0`, `14c908f`,
  `52950ed`):** Replaced `SOURCE_MOUSE` `injectEvent` with direct `UnityEngine.Input` JNI icall
  overrides in `pad.c`, then added the full overlay editor, profiles, and keyboard picker.
- **FastNoiseSIMD NEON (`0.2.16`, `04028c6`):** Built ARM64 NEON `libFastNoiseSIMD_CLib.so` with
  `FN_ALIGNED_SETS` disabled for unaligned managed C# `float[]` buffers.
- **Shader pipeline fixes (offline converter, deployed to game assets):**
  - Stripped colliding `OpName` / `OpMemberName` entries (prevents Qualcomm `qglc` `-13` link fails).
  - Merged `pb.cbufs` delta variables with `pass[stage].params.cb` common uniforms (fixed 8,908
    dropped CB variables that caused flashing colors, neon tints, and white portraits) while
    preserving real `int`/`bool` types and sharing cross-stage global CBs (`0x0c010000`).
  - Widened narrow FS inputs to match VS output widths (fixed `Custom/Liquid` `res#1188` `-13`
    Adreno link failure; verified `337/337` in `resources.assets`).

## Known Limitations & Untested Areas

- **Only tested on one device:** Snapdragon 6 Gen 1 (SM6450), Adreno 710, 1080×2408, Android 14.
- **Shader edge cases:**
  - `GrabPass` shaders (`Custom/Liquid*`, `UI/Blur/UIBlur`, `Custom/Sprite Reflection`,
    `Custom/BlockEx`, `FX/Censor`) are left structurally intact; subtle refraction/modal blur
    differences versus Windows D3D11 have not been exhaustively audited.
  - Water/submerged character rendering runs with zero pipeline failures on Mysilia (`Wet` tint),
    though exact visual parity with Windows has not been side-by-side verified.
  - `unity_builtin_extra#15312` (`Hidden/VR/BlitFromTex2DToTexArraySlice`, unused VR shader)
    crashes Qualcomm's offline linker probe.
- **Harmless Windows-only logs:** `FileDragAndDrop` logs `DllNotFoundException: __Internal` once at
  startup, and Steamworks fails cleanly via the `steam_api64` stub (`unity-native/src/main/cpp/steam_stub/`).
- **Elin updates:** Standard game updates work by replacing the game files and re-running the
  offline shader converter; a full APK rebuild is only needed if Elin upgrades Unity
  (`2021.3.45f2`) or adds a new Windows-only native DLL.

## Requirements

- Android 8.0+ (API 26), ARM64 (Adreno GPU tested; BC texture support assumed).
- Your own Windows copy of **Elin** (with shaders converted offline to platform-18 Vulkan for the
  native route).
- Optional: an AdrenoTools Vulkan driver zip (Turnip) for testing against the stock driver.

## Building (GitHub Actions only)

APKs are built via GitHub Actions:

- **`.github/workflows/native-apk.yml`** (`native-unity` branch): downloads Unity 2021.3.45f2
  Android Support + `unityjit-linux` BCL, runs `tools/unity/prepare_unity.sh` (verifying &
  patching `libunity.so`), builds `unity-native` (NDK r27) and the launcher APK (NDK 24), and
  uploads the release APK artifact.
- **`.github/workflows/native-prepare.yml`** (`native-unity` branch): standalone Stage 1 prepare
  artifact workflow.
- **`.github/workflows/build-apk.yml`** (`main` branch): builds the legacy bionic Proton 11.0-3
  (`arm64ec`) + FEXCore + DXVK + `gamenative-audio` compatibility APK.

Static checks (no SDK needed):

```sh
python3 tools/check-braces.py
python3 tools/check-api.py
python3 tools/check-repo.py
```

## Legacy Wine Route (`main` branch)

The `main` branch (`0fca4d8`, build #25) keeps the older **bionic Proton 11.0-3 (`arm64ec`) +
FEXCore + DXVK (`2.7.1-1` / Sarek `1.11.0`) + `gamenative-audio` + AdrenoTools Turnip** launcher.
It reaches the main menu on Adreno 710, with known open issues (choppy/slow audio from `winealsa`
lead-in silence, missing main-menu text, UI cropping). It is kept as a fallback only while active
work focuses on `native-unity`.

## Layout

```
elindroid/
  winlator/            Android launcher project (Gradle). com/winlator = Winlator core (LGPL 2.1),
                       com/elindroid = launcher UI & NativeLaunch (MIT / GPL-3.0 native bridge).
  unity-native/        Native Unity ARM64 module (GPL-3.0): Unity player host, il2mono shim,
                       vkshim + custom driver loader, ARM64 NEON FastNoiseSIMD, steam_api64 stub,
                       virtual touch/keyboard overlay & layout editor.
  tools/               Static checks, legacy Wine runtime builder, and tools/unity/ prepare scripts.
  driver/              Notes on user-supplied AdrenoTools Turnip zips (not committed).
  .github/workflows/   native-apk.yml, native-prepare.yml (native-unity), build-apk.yml (main).
```

## Licence

ElinDroid's own Wine-route code (and `FastNoiseSIMD_CLib.cpp`): MIT (`LICENSE`).
Winlator core: LGPL 2.1 (`winlator/LICENSE`). Proton-Wine & `gamenative-audio`: LGPL 2.1+.
Native Unity module, `NativeLaunch.java`, virtual controls overlay, and scripts ported from
StormDroid (`unity-native/`, `tools/unity/`): GPL-3.0 (`LICENSE-native`), with the GPL-3.0
section 7 Unity-linking permission — see `THIRD-PARTY-NOTICES.md`.
FastNoiseSIMD (`unity-native/src/main/cpp/fastnoise/`): MIT, Copyright (c) 2017 Jordan Peck
(bundled `ARM/cpu-features.{c,h}`: BSD-2-Clause, AOSP).
