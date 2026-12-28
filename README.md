# ElinDroid

An unofficial, standalone Android launcher that runs your own Windows copy of **Elin**
(Lafrontier) locally on an ARM64 phone with Adreno graphics. Import the game folder, tap Play.

This is a compatibility project built on [D2Android](https://github.com/N1v0k/D2Android-Releases)
and [Winlator](https://github.com/brunodev85/winlator-app): the unmodified PC game runs under
Wine and Box64 with DXVK and a Turnip Vulkan driver. It is **not** a native Unity port and
contains **no game files**. Not affiliated with or endorsed by Lafrontier.

## Status

Early foundation. The launch-crash manifest bug (`ClassNotFoundException`) and several first-boot runtime bugs (missing `winhandler.exe`, `GuestComponent` missing `box64` prefix, `XServer.setRenderer` null crash, Wine prefix path/symlink issues) have been fixed and await on-device playtesting.

| Milestone | State |
|---|---|
| Diablo-free launcher with its own identity, built by GitHub Actions | builds (48 MB APK); manifest + first-boot fixes pending verification |
| 64-bit DXVK + user Turnip driver runtime | written, untested on device |
| Elin boots to its main menu | untested |
| World generation, maps, saving | untested |
| Touch controls designed for Elin | minimal generic mouse mapping only |

## Requirements

- Android 8.0+ (API 26), ARM64, **Adreno GPU** (Snapdragon). Mali is not supported yet.
- Your own Elin folder (the Windows build), copied to the phone's internal storage.
- About 1 GB free for the runtime plus room for the game.

## Building

APKs are built only with GitHub Actions (`.github/workflows/build-apk.yml`). The build:

1. fetches the pinned Winlator 11.2 rootfs, Box64 0.4.4 and DXVK 2.4.1 archives, and Wine 9.2,
   verifying each SHA-256 (`tools/build-runtime.sh`, `tools/fetch-wine.sh`);
2. trims the rootfs and packs one `runtime.txz` (`tools/build-runtime.py`);
3. compiles the native libraries and the app, then `assembleRelease`.

The repository **does not include a Vulkan driver**. The launcher asks for one on first start
(an AdrenoTools Turnip package for your chipset). See `driver/README.md`.

Locally (Linux x86_64) the same steps work if you have JDK 17, the Android SDK (platform 35,
build-tools 34.0.0, NDK 24.0.8215888, cmake 3.22.1), `gcc-aarch64-linux-gnu`,
`libasound2-dev`, `libx11-dev`, Python 3 with `zstandard`.

Static checks that need no SDK: `python3 tools/check-api.py` (every Winlator API the launcher
uses exists) and `python3 tools/check-repo.py` (no Diablo leftovers, no game files, resources resolve).

## Using the app

1. Install the APK. Grant "All files access" when asked (the game folder lives in shared storage).
2. Tap **Choose Elin folder** and select the folder that contains `Elin.exe`.
3. Tap **Choose graphics driver** and pick the Turnip zip for your Adreno chipset.
4. The runtime installs once (about a minute; Wine prefix setup on the first launch adds a bit more).
5. Tap **Play**.

In game: tap = left click, long press = right click, drag = drag & drop, two-finger drag = move
the pointer without clicking, pinch = mouse wheel (zoom). The **≡** button shows a menu with
**Keyboard** (soft keyboard for text) and **Quit**.

## Troubleshooting

Logs are written to the app's private `files/logs/`: `wineboot.log` (prefix creation) and
`elin.log` (everything the game prints). DXVK logs go to `rootfs/home/xuser/.config/dxvk-logs/`.
When reporting a problem, include the phone model, Android version, chipset, the Elin version
(`version.json`), the APK build, and those logs.

## Layout

```
elindroid/
  winlator/            Android project (Gradle). app/src/main/java/com/winlator = Winlator core
                       (LGPL 2.1), com/elindroid = the launcher (MIT).
  tools/               runtime builder and fetch scripts (no Diablo II components).
  driver/              where the user-supplied Turnip package goes (not committed).
  .github/workflows/   build-apk.yml
```

## Licence

ElinDroid's own code: MIT (`LICENSE`). Winlator core: LGPL 2.1 (`winlator/LICENSE`).
See `THIRD-PARTY-NOTICES.md`. Every release is accompanied by its source.
