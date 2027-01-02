# ElinDroid

An unofficial, standalone Android launcher that runs your own Windows copy of **Elin**
(Lafrontier) natively on an ARM64 Android phone using Unity 2021.3.45f2's Android Vulkan player.
ElinDroid contains **no game files** and is not affiliated with or endorsed by Lafrontier.

## How It Works

Instead of emulating Windows x86-64 through a compatibility layer, ElinDroid runs Elin's own
**Unity 2021.3.45f2** engine natively on Android ARM64:

- **Native Unity ARM64 player + `il2mono`:** Unity's Android player (`libunity.so`, patched by
  `tools/unity/patch_libunity.py`) runs in its own `:unity` process with an `il2cpp`-API shim
  (`unity-native/src/main/cpp/il2mono/`) over Unity's ARM64 Mono runtime (`libmonobdwgc-2.0.so`,
  `libmono-native.so`), paired with Android Mono `UnityEngine*.dll` and `unityjit-linux` BCL
  overrides.
- **Native Vulkan via `vkshim`:** Renders directly on Vulkan using the phone's built-in Adreno
  driver or an optional user-imported Turnip/AdrenoTools HAL driver (`ELINDROID_VULKAN_DRIVER`).
  Uses `-force-vulkan -force-gfx-without-build` because Elin's PC `BuildSettings` targets D3D11.
- **In-app D3D11 → Vulkan shader converter (`libelinshader.so`):** Converts Elin's Windows
  `platform 4` shaders to `platform 18` Vulkan (`ptype=25`, SMOL-V SPIR-V) directly on the phone
  (originals are backed up automatically under `Elin_Data/.elindroid_orig_shaders/`).
- **Native ARM64 `FastNoiseSIMD_CLib`:** Open-source Jordan Peck FastNoiseSIMD built with ARM64
  NEON so procedurally generated maps render properly.
- **Virtual controls & soft keyboard:** Customizable on-screen button overlay, layout editor,
  profiles, full-keyboard picker, virtual mouse bridge, and Android IME soft keyboard support.
- **Modern two-screen Material 3 launcher:** Translucent slate-blue Compose UI (`Play` & `Settings`)
  for picking your Elin folder, converting shaders, tuning resolution/FPS/mipmap/driver options,
  and launching straight into the game.

## Building

APKs are built via GitHub Actions (`.github/workflows/native-apk.yml`), which downloads Unity
2021.3.45f2's Android Support package and `unityjit-linux` BCL, prepares the player set with
`tools/unity/prepare_unity.sh`, runs the static checks, and builds the release APK.

## Layout

```
elindroid/
  winlator/            Gradle host project & Compose launcher app (com.elindroid.*).
  unity-native/        Native Unity ARM64 module (GPL-3.0): Unity player host, il2mono shim,
                       vkshim + custom driver loader, ARM64 NEON FastNoiseSIMD, steam_api64 stub,
                       embedded shader converter (libelinshader.so), virtual controls & IME bridge.
  tools/               Static checks and tools/unity/ player preparation scripts.
  driver/              Notes on optional user-supplied AdrenoTools Turnip zips (not committed).
  .github/workflows/   native-apk.yml (builds on main), native-prepare.yml (manual prepare).
```

## Licence

ElinDroid's native Unity port is distributed under **GNU GPL-3.0** (`LICENSE-native`), with the
GPL-3.0 section 7 Unity-linking permission — see `THIRD-PARTY-NOTICES.md` for full attributions
of bundled open-source components (StormDroid, FastNoiseSIMD, `dxbc-spirv`, `smol-v`, etc.).
Launcher app files originally authored by ElinDroid are also covered by MIT (`LICENSE`).
