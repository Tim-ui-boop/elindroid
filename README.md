# ElinDroid

**An unofficial Android port of Elin, running natively on your phone.**

ElinDroid runs the Windows version of *Elin* directly on ARM64 Android using Unity 2021.3.45f2's
native Android Vulkan player — not Windows emulation or Wine. Your copy of the game's C# code runs
on Unity's own ARM64 Mono runtime through a small compatibility layer (`il2mono`), while Elin's
Windows Direct3D 11 shaders are converted to Vulkan right on your phone the first time you play.

**You need your own copy of the game.** ElinDroid contains no files from *Elin* (no art, music,
text, or game code). Point it at your Elin folder on first launch, let it convert the shaders and
pack the game data once, and tap Play. Your original game folder stays safe, and your saves live
separately inside app storage so updating Elin does not wipe them.

> **Status: early / single-device playable.** ElinDroid has only been tested end-to-end on **one
> version of Elin (`EA 23.365` / `0.23.365.0` Nightly)** and **one phone** (Snapdragon 6 Gen 1,
> Adreno 710, Android 14). Other Elin versions, phones, and GPUs have not been tested yet — see
> [Known Issues & Untested Areas](#known-issues--untested-areas).
>
> **Side project / updates are not guaranteed.** ElinDroid started as a side project to see if I
> could port games to Android using only an Android phone, with no PC at all — coding, building,
> and testing all done on the phone. Because of that and limited time and resources, please don't
> expect regular updates or fixes if something breaks on your device or a newer Elin release.

## Features

- Native ARM64 Android Vulkan player (Unity 2021.3.45f2) — no Wine, DXVK, or x86 emulation
- On-device D3D11 → Vulkan shader converter (`libelinshader.so`) that backs up your original PC
  shader files automatically before converting
- Built-in Vulkan 1.0 shader compatibility (SPIR-V 1.0), so older Vulkan drivers can load the
  converted shaders; Vulkan 1.1+ is recommended for best reliability
- Optional custom AdrenoTools / Turnip Vulkan driver import for Adreno phones
- BC → ETC2/EAC texture transcoding toggle (`Auto`, `Force On`, `Off`) for phones whose GPU
  cannot read PC BC textures directly
- Render resolution scaling (`Fast 720p`, `Balanced`, `Full Native`), optional 16:9 letterbox,
  texture detail cap, and frame rate cap (`30`, `45`, `60`, or `Unlimited`)
- Touch-to-mouse gestures, customizable on-screen virtual buttons & D-pad with profiles and a
  layout editor, plus an Android soft keyboard button for text boxes and search bars
- Built-in ARM64 NEON `FastNoiseSIMD_CLib` so procedurally generated maps load properly
- Crash safety: stops submitting immediately and closes only the game process cleanly if the GPU
  hits `VK_ERROR_DEVICE_LOST`
- Experimental BepInEx 6 mod loader toggle (not yet verified on-device)
- Clean two-screen Material 3 launcher (`Play` and `Settings`)

## Requirements

- **Device:** 64-bit ARM (`arm64-v8a`) Android phone or tablet
- **Android:** Android 8.0 (API 26) or newer (tested on Android 14)
- **Graphics:** Vulkan support. Converted shaders target **Vulkan 1.0 (SPIR-V 1.0)** as the
  baseline, and **Vulkan 1.1 or newer** is recommended. The APK does not block installs on older
  devices, though phones without Vulkan cannot render the game.
- **Storage:** Around **2.5 GB of free space** (in addition to your Elin folder) for shader
  conversion, shader backups, and the internal game data cache.
- **Game files:** Your own extracted Windows copy of *Elin* (containing `Elin_Data/globalgamemanagers`).
  Only **EA 23.365 (`0.23.365.0` Nightly)** has been tested. Other Unity 2021.3.45f2 versions of
  Elin may work, though they are untested; versions on a different Unity engine build will not work
  without rebuilding the app.

## Playing

1. **Install the APK** built by GitHub Actions (see [Building](#building)).
2. **Copy your Elin folder** onto your phone's storage (keep the folder structure intact so
   `Elin_Data/` is right inside it).
3. **Open ElinDroid**, tap **Choose Elin Folder**, and select your Elin folder.
4. **Tap Play Elin.** On the first run, ElinDroid will:
   - back up your original PC shader assets into `Elin_Data/.elindroid_orig_shaders/`,
   - convert the shaders to Vulkan directly on your phone (takes only a few seconds on a
     Snapdragon 6 Gen 1), and
   - pack the game data into an internal cache archive (`data.zip`) for Unity to mount.
5. Later launches skip straight into the game unless your game files or app version changed.

### Updating Elin

When a normal Elin patch comes out, replace your Elin files on storage and tap **Play** (or
**Re-convert Shaders to Vulkan** in Settings if needed). ElinDroid rebuilds its data cache
automatically when timestamps or sizes change, while keeping your saves untouched inside
internal `userdata`. You only need a new APK if Elin upgrades its Unity version or adds a new
Windows-only native plugin.

## Settings

All settings live in the **Settings** tab and take effect on your next launch.

| Setting | Options | What it does |
|---|---|---|
| **Render Resolution** | `Fast 720p`, `Balanced`, `Full Native` | Sets the internal Vulkan render size before scaling to the screen. |
| **16:9 Letterbox** | On / Off | Centers Elin in a 16:9 frame with black side margins instead of stretching across ultrawide screens. |
| **Texture Detail** | `Full`, `Half RAM`, `Quarter` | Drops top mipmap levels to save memory and reduce heat. |
| **Frame Rate Cap** | `30`, `45`, `60`, `Unlimited` | Sets Unity's `targetFrameRate` cap (`Unlimited` passes `120`). |
| **Single-Thread Graphics** | On / Off | Runs rendering on one thread (Unity `-force-gfx-direct`). Can help stability on some GPUs, usually slower. |
| **Driver Selection** | `System Adreno`, `Custom Turnip` | Uses the phone's built-in Vulkan driver or an imported Turnip zip (`libvulkan_freedreno.so` + `meta.json`). See [driver/README.md](driver/README.md). |
| **BC Texture Transcode** | `Auto`, `Force On`, `Off` | Converts PC BC textures to ETC2/EAC on GPUs without native BC support. `Auto` lets the driver decide. |
| **Show Virtual Pad** | On / Off | Shows or hides the customizable on-screen buttons and D-pad overlay. |
| **BepInEx Mod Loader** | On / Off | Experimental. Enables a BepInEx 6 preloader (`BepInEx.Preloader.Unity.dll`) if present under `Elin/BepInEx/core/`. Turn off if the game crashes on startup. |
| **Diagnostics Logging** | On / Off | Enables `ELINDROID_DIAG=1` to write per-second Vulkan counters and memory stats to Android logcat. |

Maintenance buttons at the bottom of **Settings** let you re-run the shader converter, rebuild
the internal data cache (`Rebuild (...)` / `Rebuild Cache`), or reset launcher settings to their
defaults.

## Controls

### Touch gestures

Empty space on the screen acts as a mouse cursor passed directly into Unity's input system:

| Gesture | Action |
|---|---|
| Tap | Left click |
| Long press | Right click |
| Drag | Left-click drag (move items / pan) |
| Two-finger pinch | Mouse wheel scroll (zoom) |

Hardware mice and keyboards connected to Android are forwarded as well.

### Virtual pad & layout editor

Turn on **Show Virtual Pad** to display customizable on-screen buttons, sticky toggles (such as
Shift/Ctrl/Alt), mouse/scroll buttons, and an 8-way sliding D-pad. You can rearrange, resize,
relabel, change shapes, assign any Unity keyboard/mouse key, and save profiles inside the in-game
controls editor.

### Soft keyboard

Use the on-screen keyboard (`Keys`) button in game to open Android's keyboard. It uses a hidden
text-input sink wired into Unity's `Event.PopEvent` queue so typing, composing words, backspace,
and Enter work inside in-game search bars and text fields.

## Mods

ElinDroid includes experimental support for **BepInEx 6** preloaders found in
`Elin/BepInEx/core/` (such as `BepInEx.Preloader.Unity.dll`). It is turned off by default and has
not yet been verified with real mods on-device. If enabling it prevents Elin from starting, turn
**BepInEx Mod Loader** back off in Settings.

## Where Files Go

| What | Location |
|---|---|
| **Saves & user data** | Internal app storage: `files/native_engine/userdata/` |
| **Internal data cache** | Internal app storage: `files/native_engine/` (`data.zip` and Mono config) |
| **Original shader backups** | Inside your game folder: `Elin_Data/.elindroid_orig_shaders/` |
| **Imported Turnip driver** | Internal app storage: `files/driver/current/` |
| **Logs** | Android logcat (tags such as `VKSHIM`, `ElinDroid/NativeLaunch`, `NativeTouch`) |

Your original PC game files are never deleted or moved; only the four converted shader assets are
written after backing up the originals.

## Known Issues & Untested Areas

- **Virtual controller opacity bug:** Both global and per-button opacity sliders in the layout
  editor currently do not take effect visibly in-game.
- **Single game version tested:** Only **Elin EA 23.365 (`0.23.365.0` Nightly)** has been tested.
  Older or newer Elin updates may hit missing shaders, API changes, or other issues.
- **Single-device testing only:** Gameplay has only been tested on a Snapdragon 6 Gen 1
  (Adreno 710, Android 14). Mali, PowerVR, Xclipse, and other Adreno GPUs are untested.
- **BC → ETC2 texture transcoding untested:** Because the Adreno 710 reads PC BC textures
  natively, the software transcode path used by non-BC GPUs has not been exercised on a real
  device yet.
- **Custom Turnip driver untested in-game:** The loader path works with imported zips, but no full
  Elin playtest on Turnip has been logged yet.
- **Native audio & BepInEx unverified:** Unity's own Android audio and the BepInEx 6 loader toggle
  are wired up, but neither has a confirmed full on-device test on the native build yet.
- **One unused VR shader fails validation:** `unity_builtin_extra#15312`
  (`Hidden/VR/BlitFromTex2DToTexArraySlice`) crashes the stock Adreno linker if ever drawn; it is
  unused by Elin during normal play.
- **Harmless startup warnings:** Steamworks fails cleanly via the stub library, and a Windows-only
  `FileDragAndDrop` call logs a single `DllNotFoundException` at startup.
- **Signing key in CI:** Unless a persistent signing secret (`ELIN_KEYSTORE_B64`) is configured in
  GitHub Actions, each CI build uses a fresh temporary debug key — meaning you cannot update over
  an older build without uninstalling first (which clears internal saves unless backed up).

## How It Works

Instead of running Windows inside Wine, ElinDroid combines five pieces in the `unity-native/`
module (which runs in its own `:unity` process):

- **Unity 2021.3.45f2 Android player:** Downloaded and prepared automatically at build time by
  `tools/unity/prepare_unity.sh` (never committed to git). `tools/unity/patch_libunity.py` patches
  `libunity.so` to load `libvkshim.so` instead of `libvulkan.so`.
- **`il2mono` shim:** Exposes the `il2cpp` API symbols Unity's player expects, forwarding them to
  Unity's ARM64 Mono runtime (`libmonobdwgc-2.0.so` and `libmono-native.so`) so Elin's original
  managed DLLs run directly.
- **`vkshim` + custom driver loader:** Sits between Unity and Android's Vulkan loader for
  diagnostics, optional BC → ETC2 transcoding, optional custom Turnip driver loading via
  `ELINDROID_VULKAN_DRIVER`, and safe exit on `VK_ERROR_DEVICE_LOST`.
- **`libelinshader.so` (in-app shader converter):** Translates Elin's D3D11 (platform 4) shaders
  to Vulkan (platform 18, SMOL-V, **SPIR-V 1.0**) using `dxbc-spirv`, rewriting descriptors and
  dropping newer Vulkan 1.1/1.2/1.3 extensions (such as rewriting `OpDemoteToHelperInvocation` to
  `OpKill`) so converted shaders work on a **Vulkan 1.0+** baseline.
- **Native helpers:** ARM64 NEON `libFastNoiseSIMD_CLib.so` (matching the 32 exports used by
  Elin's `Plugins.NoiseSystem.dll`) and a tiny `libsteam_api64.so` stub that reports Steam is not
  running.

## Building

APKs are built on GitHub Actions using [`.github/workflows/native-apk.yml`](.github/workflows/native-apk.yml).
On every push to `main` (or manual run), the workflow:

1. Downloads Unity 2021.3.45f2's Android Support `.pkg` and streams the `unityjit-linux` Mono BCL
   from the Linux editor archive.
2. Runs `tools/unity/prepare_unity.sh` to assemble the player files and patched `libunity.so`.
3. Runs the repository hygiene checks:
   ```sh
   python3 tools/check-braces.py
   python3 tools/check-api.py
   python3 tools/check-repo.py
   ```
4. Compiles and packages the release APK (`applicationId: at.elindroid`, `arm64-v8a`, `minSdk 26`,
   `targetSdk 28`) and uploads it as the `ElinDroid-native-apk` workflow artifact (30-day retention).

### Project layout

```text
elindroid/
  winlator/            Gradle host project & Material 3 Compose launcher (com.elindroid.*)
  unity-native/        Native Unity ARM64 module (GPL-3.0): Unity host, il2mono shim,
                       vkshim + BC transcode + custom driver loader, ARM64 NEON FastNoiseSIMD,
                       steam_api64 stub, libelinshader.so converter, virtual controls & IME
  tools/               Static checks and tools/unity/ Unity player preparation scripts
  driver/              Notes on optional user-supplied AdrenoTools / Turnip driver zips
  .github/workflows/   native-apk.yml (builds on main), native-prepare.yml (manual prepare)
```

## Credits

- **Elin** is created by Lafrontier. ElinDroid is an unofficial fan project and is not affiliated
  with or endorsed by Lafrontier.
- [StormDroid](https://github.com/udarmolota/StormDroid) by udarmolota (GPL-3.0): the native Unity
  Android player host, `il2mono`, `vkshim`, `steam_api64` stub, and preparation scripts are ported
  from StormDroid.
- [dxbc-spirv](https://github.com/doitsujin/dxbc-spirv) by Philip Rebohle (MIT): D3D11 DXBC →
  SPIR-V translation inside `libelinshader.so`.
- [SPIRV-Headers](https://github.com/KhronosGroup/SPIRV-Headers) by Khronos (MIT-style).
- [smol-v](https://github.com/aras-p/smol-v) by Aras Pranckevicius (MIT / Unlicense): shader
  bytecode compression for Unity Vulkan blobs.
- [FastNoiseSIMD](https://github.com/Auburn/FastNoiseSIMD) by Jordan Peck (MIT): ARM64 NEON
  procedural noise library.
- `liblinkernsbypass` by Billy Laws (BSD-2-Clause): linker-namespace helper for custom Vulkan
  drivers.
- `etcpak` by Bartosz Taudul (BSD-3-Clause) and `bcdec.h` by Sergii Kudlai (MIT / Unlicense):
  optional BC → ETC2/EAC texture transcoding.

See [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md) for the complete list of components,
versions, and sources.

## License

Because the ElinDroid APK combines GPL-3.0 native engine code (`unity-native/`, `tools/unity/`,
`NativeLaunch.java`) with ElinDroid's MIT launcher code, binary releases are distributed under
**GNU GPL-3.0** ([`LICENSE-native`](LICENSE-native)), including the GPL-3.0 section 7 additional
permission for linking with the Unity runtime. Launcher files originally authored by ElinDroid are
also licensed under **MIT** ([`LICENSE`](LICENSE)).
