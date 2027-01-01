#pragma once

#include <cstddef>
#include <cstdint>
#include <functional>
#include <string>
#include <vector>

namespace elin::shaderconv {

struct ConvertStats {
    int shadersOk = 0;
    int shadersSkipped = 0;
    int shadersError = 0;
    int pairsBuilt = 0;
    int pairsTotal = 0;
    int cappedPasses = 0;
    int dxbcCompiled = 0;
    int dxbcCacheHits = 0;
    uint64_t outSize = 0;
    std::string firstError;
};

struct ConvertOptions {
    bool verbose = false;
    std::function<void(const std::string& fileLabel, int done, int total, const std::string& status)> onProgress;
};

// Low-level LZ4 raw block codec (no frame header, matches Unity shader blob blocks).
bool lz4DecompressRaw(const uint8_t* src, size_t srcLen, uint8_t* dst, size_t dstLen);
std::vector<uint8_t> lz4CompressRaw(const uint8_t* src, size_t srcLen);

// Compile a single DXBC container (SM4/SM5) to raw SPIR-V via embedded dxbc-spirv.
bool compileDxbcToSpv(const uint8_t* dxbc, size_t size, std::vector<uint8_t>& outSpv, std::string& outErr);

// Convert one Unity 2021.3.45f2 SerializedFile v22 asset (platform 4 D3D11 -> platform 18 Vulkan).
// Writes to a temporary file next to outPath and atomically renames on success.
// If inPath == outPath, uses a temp file in the same directory so the original stays intact until complete.
bool convertAssetFile(
    const std::string& inPath,
    const std::string& outPath,
    ConvertStats& stats,
    const ConvertOptions& opts = {});

// Convert all 4 standard Elin shader assets in <gameDir>/Elin_Data/ (backing up untouched PC originals
// into <gameDir>/Elin_Data/.elindroid_orig_shaders/ if not already backed up, and only reading from backups
// if present so re-runs are idempotent and safe).
// Returns true if all files succeeded without error.
bool convertGameDir(
    const std::string& gameDir,
    ConvertStats& totalStats,
    const ConvertOptions& opts = {},
    std::string* outError = nullptr);

// Check whether <gameDir>/Elin_Data/globalgamemanagers.assets contains platform-18 Vulkan shaders.
bool checkFileHasVulkanShaders(const std::string& assetPath);

} // namespace elin::shaderconv
