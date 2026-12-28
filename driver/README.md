# Adreno driver (Turnip)

ElinDroid ships **without** a Vulkan driver and does not redistribute one. On first start the
launcher asks for a **Turnip driver package** for your Adreno chipset: a zip containing
`libvulkan_freedreno.so` and `meta.json` (the format the Turnip driver-updater apps export).

The launcher checks that the library is an ARM64 Android build, stores the zip in its private
folder, and installs it into the runtime. To change driver, tap *Choose graphics driver* again.

`turnip.zip.sha256` records the package this project was first tested with
(Mesa 27.0.0-devel for Adreno 710/720/722 by vauzi) so a copy can be verified with
`sha256sum -c driver/turnip.zip.sha256`.

## Building a driver into the runtime instead (optional)

Set `ELIN_TURNIP_ZIP=/path/to/turnip.zip` before running `tools/build-runtime.sh`. The
resulting `runtime.txz` then already contains the driver and the launcher skips the import.
