#include "elin_shaderconv.h"

#include <algorithm>
#include <cstring>
#include <unordered_map>

namespace elin::shaderconv {

bool lz4DecompressRaw(const uint8_t* src, size_t srcLen, uint8_t* dst, size_t dstLen) {
    if (dstLen == 0) return true;
    if (!src || !dst) return false;

    size_t i = 0;
    size_t o = 0;
    while (i < srcLen) {
        uint8_t token = src[i++];
        size_t litLen = token >> 4;
        if (litLen == 15) {
            while (i < srcLen) {
                uint8_t b = src[i++];
                litLen += b;
                if (b != 255) break;
            }
        }
        if (litLen > srcLen - i || litLen > dstLen - o) return false;
        if (litLen > 0) {
            std::memcpy(dst + o, src + i, litLen);
            i += litLen;
            o += litLen;
        }
        if (i >= srcLen) break;
        if (srcLen - i < 2) return false;
        uint32_t offset = uint32_t(src[i]) | (uint32_t(src[i + 1]) << 8);
        i += 2;
        if (offset == 0 || offset > o) return false;

        size_t matchLen = token & 15;
        if (matchLen == 15) {
            while (i < srcLen) {
                uint8_t b = src[i++];
                matchLen += b;
                if (b != 255) break;
            }
        }
        matchLen += 4;
        if (matchLen > dstLen - o) return false;

        size_t srcPos = o - offset;
        if (offset >= matchLen) {
            std::memcpy(dst + o, dst + srcPos, matchLen);
            o += matchLen;
        } else {
            for (size_t k = 0; k < matchLen; ++k) {
                dst[o++] = dst[srcPos++];
            }
        }
    }
    return o == dstLen;
}

static inline void emitLz4Len(std::vector<uint8_t>& out, size_t val) {
    while (val >= 255) {
        out.push_back(255);
        val -= 255;
    }
    out.push_back(uint8_t(val));
}

static inline uint32_t readU32Raw(const uint8_t* p) {
    uint32_t v;
    std::memcpy(&v, p, 4);
    return v;
}

static inline uint32_t hash4(uint32_t x) {
    return (x * 2654435761u) >> (32 - 16);
}

std::vector<uint8_t> lz4CompressRaw(const uint8_t* src, size_t srcLen) {
    std::vector<uint8_t> out;
    if (srcLen == 0) return out;
    out.reserve(srcLen / 2 + 64);

    if (srcLen < 13) {
        if (srcLen < 15) {
            out.push_back(uint8_t(srcLen << 4));
        } else {
            out.push_back(0xF0);
            emitLz4Len(out, srcLen - 15);
        }
        out.insert(out.end(), src, src + srcLen);
        return out;
    }

    // 64K-entry hash table (stores 1-based position so 0 means empty).
    constexpr size_t kTableSize = 1u << 16;
    std::vector<uint32_t> ht(kTableSize, 0);

    size_t anchor = 0;
    size_t i = 0;
    const size_t limit = srcLen - 12;
    const size_t mlLimit = srcLen - 5;

    while (i < limit) {
        uint32_t seq = readU32Raw(src + i);
        uint32_t h = hash4(seq);
        uint32_t prev1 = ht[h];
        ht[h] = uint32_t(i + 1);

        if (prev1 != 0) {
            size_t prev = size_t(prev1 - 1);
            if (i > prev && (i - prev) < 65535 && readU32Raw(src + prev) == seq) {
                size_t litLen = i - anchor;
                size_t matchLen = 4;
                while (i + matchLen < mlLimit && src[prev + matchLen] == src[i + matchLen]) {
                    ++matchLen;
                }
                uint8_t tokLit = uint8_t(litLen < 15 ? litLen : 15);
                uint8_t tokMl = uint8_t((matchLen - 4) < 15 ? (matchLen - 4) : 15);
                out.push_back(uint8_t((tokLit << 4) | tokMl));
                if (litLen >= 15) emitLz4Len(out, litLen - 15);
                if (litLen > 0) out.insert(out.end(), src + anchor, src + i);
                uint16_t off = uint16_t(i - prev);
                out.push_back(uint8_t(off & 0xFF));
                out.push_back(uint8_t((off >> 8) & 0xFF));
                if (matchLen - 4 >= 15) emitLz4Len(out, matchLen - 4 - 15);
                i += matchLen;
                anchor = i;
                if (i < limit && i >= 2) {
                    ht[hash4(readU32Raw(src + i - 2))] = uint32_t(i - 2 + 1);
                }
                continue;
            }
        }
        ++i;
    }

    size_t litLen = srcLen - anchor;
    uint8_t tokLit = uint8_t(litLen < 15 ? litLen : 15);
    out.push_back(uint8_t(tokLit << 4));
    if (litLen >= 15) emitLz4Len(out, litLen - 15);
    if (litLen > 0) out.insert(out.end(), src + anchor, src + srcLen);
    return out;
}

} // namespace elin::shaderconv
