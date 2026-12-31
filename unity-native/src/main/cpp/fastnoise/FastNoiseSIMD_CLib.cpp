// C ABI wrapper matching the 32 P/Invoke exports in Elin's Plugins.NoiseSystem.dll
// (FastNoiseSIMD_CLib.dll). Built against Jordan Peck's FastNoiseSIMD (MIT license).
//
// Important: FN_ALIGNED_SETS is disabled in FastNoiseSIMD.h so managed C# float[] buffers
// (which are not guaranteed to be 16-byte aligned or padded to a multiple of 4 floats) can
// be passed straight into NativeFill*NoiseSet without buffer overruns or alignment faults.

#include <cstring>
#include "FastNoiseSIMD.h"

#define FN_API extern "C" __attribute__((visibility("default")))

static inline FastNoiseSIMD* as_fn(void* ptr) {
    return static_cast<FastNoiseSIMD*>(ptr);
}

static inline FastNoiseVectorSet* as_vs(void* ptr) {
    return static_cast<FastNoiseVectorSet*>(ptr);
}

FN_API int GetSIMDLevel() {
    return FastNoiseSIMD::GetSIMDLevel();
}

FN_API void SetSIMDLevel(int level) {
    FastNoiseSIMD::SetSIMDLevel(level);
}

FN_API void* NewFastNoiseSIMD(int seed) {
    return FastNoiseSIMD::NewFastNoiseSIMD(seed);
}

FN_API void NativeFree(void* ptr) {
    delete as_fn(ptr);
}

FN_API void NativeSetSeed(void* ptr, int seed) {
    if (ptr) as_fn(ptr)->SetSeed(seed);
}

FN_API int NativeGetSeed(void* ptr) {
    return ptr ? as_fn(ptr)->GetSeed() : 0;
}

FN_API void NativeSetFrequency(void* ptr, float freq) {
    if (ptr) as_fn(ptr)->SetFrequency(freq);
}

FN_API void NativeSetNoiseType(void* ptr, int noiseType) {
    if (ptr) as_fn(ptr)->SetNoiseType(static_cast<FastNoiseSIMD::NoiseType>(noiseType));
}

FN_API void NativeSetAxisScales(void* ptr, float xScale, float yScale, float zScale) {
    if (ptr) as_fn(ptr)->SetAxisScales(xScale, yScale, zScale);
}

FN_API void NativeSetFractalOctaves(void* ptr, int octaves) {
    if (ptr) as_fn(ptr)->SetFractalOctaves(octaves);
}

FN_API void NativeSetFractalLacunarity(void* ptr, float lacunarity) {
    if (ptr) as_fn(ptr)->SetFractalLacunarity(lacunarity);
}

FN_API void NativeSetFractalGain(void* ptr, float gain) {
    if (ptr) as_fn(ptr)->SetFractalGain(gain);
}

FN_API void NativeSetFractalType(void* ptr, int fractalType) {
    if (ptr) as_fn(ptr)->SetFractalType(static_cast<FastNoiseSIMD::FractalType>(fractalType));
}

FN_API void NativeSetCellularDistanceFunction(void* ptr, int distanceFunction) {
    if (ptr) as_fn(ptr)->SetCellularDistanceFunction(
        static_cast<FastNoiseSIMD::CellularDistanceFunction>(distanceFunction));
}

FN_API void NativeSetCellularReturnType(void* ptr, int returnType) {
    if (ptr) as_fn(ptr)->SetCellularReturnType(
        static_cast<FastNoiseSIMD::CellularReturnType>(returnType));
}

FN_API void NativeSetCellularNoiseLookupType(void* ptr, int noiseType) {
    if (ptr) as_fn(ptr)->SetCellularNoiseLookupType(
        static_cast<FastNoiseSIMD::NoiseType>(noiseType));
}

FN_API void NativeSetCellularNoiseLookupFrequency(void* ptr, float freq) {
    if (ptr) as_fn(ptr)->SetCellularNoiseLookupFrequency(freq);
}

FN_API void NativeSetCellularDistance2Indicies(void* ptr, int index0, int index1) {
    if (ptr) as_fn(ptr)->SetCellularDistance2Indicies(index0, index1);
}

FN_API void NativeSetCellularJitter(void* ptr, float jitter) {
    if (ptr) as_fn(ptr)->SetCellularJitter(jitter);
}

FN_API void NativeSetPerturbType(void* ptr, int perturbType) {
    if (ptr) as_fn(ptr)->SetPerturbType(static_cast<FastNoiseSIMD::PerturbType>(perturbType));
}

FN_API void NativeSetPerturbFrequency(void* ptr, float perturbFreq) {
    if (ptr) as_fn(ptr)->SetPerturbFrequency(perturbFreq);
}

FN_API void NativeSetPerturbAmp(void* ptr, float perturbAmp) {
    if (ptr) as_fn(ptr)->SetPerturbAmp(perturbAmp);
}

FN_API void NativeSetPerturbFractalOctaves(void* ptr, int perturbOctaves) {
    if (ptr) as_fn(ptr)->SetPerturbFractalOctaves(perturbOctaves);
}

FN_API void NativeSetPerturbFractalLacunarity(void* ptr, float perturbFractalLacunarity) {
    if (ptr) as_fn(ptr)->SetPerturbFractalLacunarity(perturbFractalLacunarity);
}

FN_API void NativeSetPerturbFractalGain(void* ptr, float perturbFractalGain) {
    if (ptr) as_fn(ptr)->SetPerturbFractalGain(perturbFractalGain);
}

FN_API void NativeSetPerturbNormaliseLength(void* ptr, float perturbNormaliseLength) {
    if (ptr) as_fn(ptr)->SetPerturbNormaliseLength(perturbNormaliseLength);
}

FN_API void NativeFillNoiseSet(void* ptr, float* noiseSet, int xStart, int yStart, int zStart,
                               int xSize, int ySize, int zSize, float scaleModifier) {
    if (ptr && noiseSet)
        as_fn(ptr)->FillNoiseSet(noiseSet, xStart, yStart, zStart, xSize, ySize, zSize, scaleModifier);
}

FN_API void NativeFillSampledNoiseSet(void* ptr, float* noiseSet, int xStart, int yStart, int zStart,
                                      int xSize, int ySize, int zSize, int sampleScale) {
    if (ptr && noiseSet)
        as_fn(ptr)->FillSampledNoiseSet(noiseSet, xStart, yStart, zStart, xSize, ySize, zSize, sampleScale);
}

FN_API void NativeFillNoiseSetVector(void* ptr, float* noiseSet, void* vectorSetPtr,
                                     float xOffset, float yOffset, float zOffset) {
    if (ptr && noiseSet && vectorSetPtr)
        as_fn(ptr)->FillNoiseSet(noiseSet, as_vs(vectorSetPtr), xOffset, yOffset, zOffset);
}

FN_API void NativeFillSampledNoiseSetVector(void* ptr, float* noiseSet, void* vectorSetPtr,
                                            float xOffset, float yOffset, float zOffset) {
    if (ptr && noiseSet && vectorSetPtr)
        as_fn(ptr)->FillSampledNoiseSet(noiseSet, as_vs(vectorSetPtr), xOffset, yOffset, zOffset);
}

FN_API void* NewVectorSet(float* vectorSetArray, int arraySize, int samplingScale,
                          int sampleSizeX, int sampleSizeY, int sampleSizeZ) {
    if (!vectorSetArray || arraySize <= 0 || (arraySize % 3) != 0)
        return nullptr;
    int count = arraySize / 3;
    auto* vs = new FastNoiseVectorSet();
    vs->sampleScale = samplingScale;
    vs->sampleSizeX = sampleSizeX;
    vs->sampleSizeY = sampleSizeY;
    vs->sampleSizeZ = sampleSizeZ;
    vs->SetSize(count);
    std::memcpy(vs->xSet, vectorSetArray, static_cast<size_t>(count) * sizeof(float));
    std::memcpy(vs->ySet, vectorSetArray + count, static_cast<size_t>(count) * sizeof(float));
    std::memcpy(vs->zSet, vectorSetArray + count * 2, static_cast<size_t>(count) * sizeof(float));
    return vs;
}

FN_API void NativeFreeVectorSet(void* ptr) {
    delete as_vs(ptr);
}
