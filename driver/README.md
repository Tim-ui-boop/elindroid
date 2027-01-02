# Adreno driver (Turnip) — Optional

ElinDroid ships **without** a Vulkan driver and does not redistribute one. By default it uses the
phone's built-in Vulkan driver (`System Adreno`).

If you want to test an alternative **Turnip driver package** for your Adreno chipset, choose
*Custom Turnip* in Settings and import a zip containing `libvulkan_freedreno.so` and `meta.json`.
The launcher validates that the library is an ARM64 Android ELF binary, stores it in private app
storage, and passes it to `vkshim` via `ELINDROID_VULKAN_DRIVER`.

`turnip.zip.sha256` records the checksum of the package originally used for testing
(Mesa 27.0.0-devel for Adreno 710/720/722 by vauzi) so a copy can be verified with
`sha256sum -c driver/turnip.zip.sha256`.
