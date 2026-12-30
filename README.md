# ElinDroid

An unofficial, standalone Android launcher that runs your own Windows copy of **Elin**
(Lafrontier) locally on an ARM64 phone with Adreno graphics. Import the game folder, import a
Turnip driver zip, and tap Play.

This is a compatibility project: the unmodified Windows game runs under **bionic Proton 11.0-3
(`arm64ec`) + FEXCore** with **DXVK (`arm64ec`, gplasync 2.6.2-1)** and an Android bionic Turnip
Vulkan driver loaded through `libvulkan_wrapper.so` + `libadrenotools.so`. It is **not** a native
Unity port and contains **no game files**. Not affiliated with or endorsed by Lafrontier.

## Status

Migrating from the older glibc Wine 9.2 + Box64 runtime to bionic Proton 11.0-3 (`arm64ec`) +
FEXCore so standard AdrenoTools Turnip driver zips load directly on Android.

| Milestone | State |
|---|---|
| Standalone launcher UI, built by GitHub Actions | working |
| Bionic Proton 11.0-3 (`arm64ec`) + FEXCore 2612 + DXVK 2.6.2-1 + AdrenoTools wrapper runtime | ready for first on-device test |
| Elin boots to its main menu | pending device test |
| World generation, maps, saving | pending device test |
| Touch controls designed for Elin | minimal generic mouse mapping only |

## Requirements

- Android 8.0+ (API 26), ARM64, **Adreno GPU** (Snapdragon). Mali is not supported yet.
- Your own Elin folder (the Windows build), copied to the phone's internal storage.
- An AdrenoTools Turnip driver zip (`meta.json` + `.so`) for your Adreno GPU.
- About 1.5 GB free for the unpacked runtime plus room for the game.

## Building

APKs are built only with GitHub Actions (`.github/workflows/build-apk.yml`). The build:

1. fetches the pinned bionic `imagefs`, Proton 11.0-3 `arm64ec`, FEXCore 2612, DXVK 2.6.2-1
   `arm64ec`, and `wrapper-gamenative` archives, verifying each SHA-256 (`tools/build-runtime.sh`);
2. trims unused media/doc/dev bloat from the rootfs while keeping Vulkan, TLS/gnutls, fonts, X11,
   ALSA, and bionic loader dependencies, and packs everything into `runtime.txz` (no game files,
   no Turnip driver);
3. runs static checks (`check-braces.py`, `check-api.py`, `check-repo.py`) and builds the release
   APK.

Static checks need no SDK:

```sh
python3 tools/check-braces.py
python3 tools/check-api.py
python3 tools/check-repo.py
```

## Using the app

1. Install the APK. Grant "All files access" when asked (the game folder lives in shared storage).
2. Tap **Choose Elin folder** and select the folder that contains `Elin.exe`.
3. Tap **Choose graphics driver (Adreno)** and pick the Turnip zip for your Adreno chipset.
4. The runtime unpacks once (~1–2 minutes).
5. Tap **Play**.

In game: tap = left click, long press = right click, drag = drag & drop, two-finger drag = move
the pointer without clicking, pinch = mouse wheel (zoom). The **≡** button shows a menu with
**Keyboard** (soft keyboard for text) and **Quit**.

## Troubleshooting

Logs are written to `Download/ElinDroid/logs/`: `wineboot.log` (prefix creation if `prefixPack`
falls back), `elin.log` (runtime launch + Wine/FEX/Vulkan errors), and DXVK logs.

## Layout

```
elindroid/
  winlator/            Android project (Gradle). app/src/main/java/com/winlator = Winlator core
                       (LGPL 2.1), com/elindroid = the launcher (MIT).
  unity-native/        native Unity route: the Unity 2021.3.45f2 player files (not committed;
                       made by tools/unity/prepare_unity.sh) and the GPL-3.0 native module.
  tools/               bionic Proton runtime builder, static checks and tools/unity scripts.
  driver/              info on the user-supplied Turnip package (not committed).
  .github/workflows/   build-apk.yml (Wine APK), native-prepare.yml (Stage 1 Unity prepare)
```

## Licence

ElinDroid's own Wine-route code: MIT (`LICENSE`). Winlator core: LGPL 2.1 (`winlator/LICENSE`).
Proton-Wine: LGPL 2.1+. Tools ported from StormDroid (`tools/unity/`): GPL-3.0 (`LICENSE-native`),
Copyright (c) 2026 udarmolota. See `THIRD-PARTY-NOTICES.md`.
