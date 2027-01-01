cmake_minimum_required(VERSION 3.22.1)
project(elindroid_native_unity C)

# ElinDroid Native. Ported from StormDroid (https://github.com/udarmolota/StormDroid, GPL-3.0,
# Copyright (c) 2026 udarmolota); ElinDroid's native module is GPL-3.0 (LICENSE-native).
set(CMAKE_CXX_STANDARD 17)

# il2mono: libil2cpp.so for Unity's Android player, backed by ARM64 Mono (libmonobdwgc-2.0.so in this
# module's jniLibs, loaded at run time). gen/stubs.c holds the weak "UNIMPLEMENTED" default for every
# il2cpp_* API function; regenerate it with il2mono/gen_stubs.py when the Unity version changes.
add_library(il2cpp SHARED
    il2mono/core.c
    il2mono/api_init.c
    il2mono/api_runtime.c
    il2mono/api_more.c
    il2mono/pad.c
    il2mono/config.c
    il2mono/bepinex.c
    il2mono/gen/stubs.c)
target_compile_options(il2cpp PRIVATE -std=c11 -fvisibility=hidden -Wall -Wextra -Wno-unused-parameter)
target_link_libraries(il2cpp log dl)
target_link_options(il2cpp PRIVATE -Wl,--no-undefined)

# libvkshim.so: an observing Vulkan shim. libunity's dlopen("libvulkan.so") is patched to this name
# (tools/unity/patch_libunity.py); it depends on the system libvulkan.so, defines the resolvers and the
# frame-delivery calls, and logs them (tag VKSHIM) without changing anything.
# With ELINDROID_VULKAN_DRIVER it runs the engine on another Vulkan driver through a private copy of the
# system loader (vkshim/driver.c, libvkdriverhook.so; linker namespaces from liblinkernsbypass).
# (StormDroid's optional Swappy wrapper is left out: this Unity package carries no Swappy sources, so the
# player presents its frames itself.)
enable_language(CXX)
add_subdirectory(${CMAKE_CURRENT_SOURCE_DIR}/liblinkernsbypass
                 ${CMAKE_CURRENT_BINARY_DIR}/linkernsbypass)
# On GPUs without BC it also creates the game's BC textures as ETC2/EAC and re-encodes their blocks
# (vkshim/bc: bcconv.c, bctranscode.cpp with bcdec (MIT / Unlicense) and etcpak (BSD-3)). Always -O2 there:
# the block encoder runs while the game loads. Adreno 710 reads BC natively, so it stays off there.
add_library(vkshim SHARED vkshim/vkshim.c vkshim/driver.c
    vkshim/bc/bcconv.c
    vkshim/bc/bctranscode.cpp
    vkshim/bc/etcpak/ProcessRGB.cpp
    vkshim/bc/etcpak/Tables.cpp
    vkshim/bc/etcpak/Dither.cpp)
target_compile_options(vkshim PRIVATE -fvisibility=hidden -Wall -Wextra -Wno-unused-parameter
    $<$<COMPILE_LANGUAGE:C>:-std=c11>)
set_source_files_properties(vkshim/bc/bctranscode.cpp PROPERTIES COMPILE_OPTIONS "-O2;-fno-exceptions;-fno-rtti")
set_source_files_properties(vkshim/bc/etcpak/ProcessRGB.cpp vkshim/bc/etcpak/Tables.cpp vkshim/bc/etcpak/Dither.cpp
    PROPERTIES COMPILE_OPTIONS "-O2;-fno-exceptions;-fno-rtti;-w")
set_source_files_properties(vkshim/bc/bcconv.c PROPERTIES COMPILE_OPTIONS "-O2")
target_link_libraries(vkshim vulkan log dl linkernsbypass)
set_target_properties(vkshim PROPERTIES LINKER_LANGUAGE CXX)

add_library(vkdriverhook SHARED vkshim/driver_hook.c)
target_compile_options(vkdriverhook PRIVATE -fvisibility=hidden -Wall -Wextra)
target_link_options(vkdriverhook PRIVATE "-Wl,-z,global")

# libsteam_api64.so: "Steam is not running" for the game's Steamworks.NET (Windows-build name), which
# otherwise quits the game when the library is missing.
add_library(steam_api64_stub SHARED steam_stub/steam_api64_stub.c)
set_target_properties(steam_api64_stub PROPERTIES OUTPUT_NAME "steam_api64")

# libFastNoiseSIMD_CLib.so: native ARM64 NEON build of Jordan Peck's FastNoiseSIMD (MIT license)
# matching the 32 P/Invoke exports used by Elin's Plugins.NoiseSystem.dll for procedural map/field
# generation (e.g. Wilds/ambush maps). Without this, NoiseLayer throws DllNotFoundException and
# randomly generated fields can come out blank/sky-only.
add_library(FastNoiseSIMD_CLib SHARED
    fastnoise/FastNoiseSIMD.cpp
    fastnoise/FastNoiseSIMD_neon.cpp
    fastnoise/FastNoiseSIMD_CLib.cpp)
target_compile_options(FastNoiseSIMD_CLib PRIVATE -O2 -fvisibility=hidden -fno-exceptions -fno-rtti -w)
target_include_directories(FastNoiseSIMD_CLib PRIVATE fastnoise)
target_link_libraries(FastNoiseSIMD_CLib log m)

# libelinshader.so: in-app D3D11 (platform 4) -> Vulkan (platform 18, SMOL-V, SPIR-V 1.0) shader
# converter embedding dxbc-spirv (MIT, commit e5fc1fc) and smol-v (MIT/Unlicense).
file(GLOB DXBC_SPV_SOURCES CONFIGURE_DEPENDS
    ${CMAKE_CURRENT_SOURCE_DIR}/shaderconv/third_party/dxbc-spirv/dxbc/*.cpp
    ${CMAKE_CURRENT_SOURCE_DIR}/shaderconv/third_party/dxbc-spirv/ir/*.cpp
    ${CMAKE_CURRENT_SOURCE_DIR}/shaderconv/third_party/dxbc-spirv/ir/passes/*.cpp
    ${CMAKE_CURRENT_SOURCE_DIR}/shaderconv/third_party/dxbc-spirv/spirv/*.cpp
    ${CMAKE_CURRENT_SOURCE_DIR}/shaderconv/third_party/dxbc-spirv/util/*.cpp)
add_library(elinshader SHARED
    shaderconv/lz4_raw.cpp
    shaderconv/dxbc_wrap.cpp
    shaderconv/spv_rewrite.cpp
    shaderconv/asset_repacker.cpp
    shaderconv/shaderconv_jni.cpp
    shaderconv/third_party/smolv/smolv.cpp
    ${DXBC_SPV_SOURCES})
target_compile_definitions(elinshader PRIVATE
    DXBC_SPV_ENABLE_SM5
    DXBC_SPV_ENABLE_SPIRV
    NDEBUG)
target_compile_options(elinshader PRIVATE -std=c++17 -O2 -DNDEBUG -fno-exceptions -fno-rtti -fvisibility=hidden -w)
target_include_directories(elinshader PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}/shaderconv
    ${CMAKE_CURRENT_SOURCE_DIR}/shaderconv/third_party/dxbc-spirv
    ${CMAKE_CURRENT_SOURCE_DIR}/shaderconv/third_party/dxbc-spirv/submodules/spirv_headers/include
    ${CMAKE_CURRENT_SOURCE_DIR}/shaderconv/third_party/smolv)
target_link_libraries(elinshader log)
