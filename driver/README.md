# Adreno driver (Turnip)

ElinDroid does not redistribute a Vulkan driver. Put your own AdrenoTools Turnip
package here as `turnip.zip` (a zip containing `libvulkan_freedreno.so` and
`meta.json`, as produced by the Turnip driver updater apps), or point
`ELIN_TURNIP_ZIP` at it.

The file is intentionally not committed: the driver is built by its author
("vauzi", Mesa 27.0.0-devel for Adreno 710/720/722 in the build this project
was tested with). `turnip.zip.sha256` records the tested package so a copy
can be verified.
