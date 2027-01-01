#pragma once

#include <cstdint>
#include <cstring>
#include <string>
#include <vector>

namespace elin::shaderconv {

struct ByteReader {
    const uint8_t* data = nullptr;
    size_t size = 0;
    size_t pos = 0;

    ByteReader(const uint8_t* d, size_t s) : data(d), size(s), pos(0) {}
    bool ok(size_t n) const { return pos <= size && n <= size - pos; }
    bool atEnd() const { return pos == size; }

    bool skip(size_t n) {
        if (!ok(n)) return false;
        pos += n;
        return true;
    }

    void align4() {
        size_t a = (pos + 3u) & ~size_t(3u);
        pos = a <= size ? a : size;
    }

    bool readU8(uint8_t& v) {
        if (!ok(1)) return false;
        v = data[pos++];
        return true;
    }

    bool readI8(int8_t& v) {
        if (!ok(1)) return false;
        v = static_cast<int8_t>(data[pos++]);
        return true;
    }

    bool readU16(uint16_t& v) {
        if (!ok(2)) return false;
        std::memcpy(&v, data + pos, 2);
        pos += 2;
        return true;
    }

    bool readI32(int32_t& v) {
        if (!ok(4)) return false;
        std::memcpy(&v, data + pos, 4);
        pos += 4;
        return true;
    }

    bool readU32(uint32_t& v) {
        if (!ok(4)) return false;
        std::memcpy(&v, data + pos, 4);
        pos += 4;
        return true;
    }

    bool readI64(int64_t& v) {
        if (!ok(8)) return false;
        std::memcpy(&v, data + pos, 8);
        pos += 8;
        return true;
    }

    bool readF32(float& v) {
        if (!ok(4)) return false;
        std::memcpy(&v, data + pos, 4);
        pos += 4;
        return true;
    }

    bool readBool4(bool& v) {
        uint8_t b = 0;
        if (!readU8(b)) return false;
        if (!skip(3)) return false;
        v = b != 0;
        return true;
    }

    bool readStr(std::string& out) {
        uint32_t n = 0;
        if (!readU32(n) || !ok(n)) return false;
        out.assign(reinterpret_cast<const char*>(data + pos), n);
        pos += n;
        size_t pad = (4u - (n & 3u)) & 3u;
        return skip(pad);
    }

    bool readBytesAligned(std::vector<uint8_t>& out) {
        uint32_t n = 0;
        if (!readU32(n) || !ok(n)) return false;
        out.assign(data + pos, data + pos + n);
        pos += n;
        size_t pad = (4u - (n & 3u)) & 3u;
        return skip(pad);
    }

    bool readVecU16Aligned(std::vector<uint16_t>& out) {
        uint32_t n = 0;
        if (!readU32(n) || n > (size - pos) / 2) return false;
        out.resize(n);
        for (uint32_t i = 0; i < n; ++i) {
            if (!readU16(out[i])) return false;
        }
        align4();
        return true;
    }

    bool readVecU32(std::vector<uint32_t>& out) {
        uint32_t n = 0;
        if (!readU32(n) || n > (size - pos) / 4) return false;
        out.resize(n);
        for (uint32_t i = 0; i < n; ++i) {
            if (!readU32(out[i])) return false;
        }
        return true;
    }

    bool readRaw(void* dst, size_t n) {
        if (!ok(n)) return false;
        if (n > 0) std::memcpy(dst, data + pos, n);
        pos += n;
        return true;
    }
};

struct ByteWriter {
    std::vector<uint8_t> buf;

    void writeU8(uint8_t v) { buf.push_back(v); }
    void writeI8(int8_t v) { buf.push_back(static_cast<uint8_t>(v)); }

    void writeU16(uint16_t v) {
        size_t o = buf.size();
        buf.resize(o + 2);
        std::memcpy(buf.data() + o, &v, 2);
    }

    void writeU32(uint32_t v) {
        size_t o = buf.size();
        buf.resize(o + 4);
        std::memcpy(buf.data() + o, &v, 4);
    }

    void writeI32(int32_t v) {
        size_t o = buf.size();
        buf.resize(o + 4);
        std::memcpy(buf.data() + o, &v, 4);
    }

    void writeI64(int64_t v) {
        size_t o = buf.size();
        buf.resize(o + 8);
        std::memcpy(buf.data() + o, &v, 8);
    }

    void writeRaw(const void* data, size_t n) {
        if (n == 0) return;
        size_t o = buf.size();
        buf.resize(o + n);
        std::memcpy(buf.data() + o, data, n);
    }

    void align4() {
        size_t pad = (4u - (buf.size() & 3u)) & 3u;
        for (size_t i = 0; i < pad; ++i) buf.push_back(0);
    }

    void writeStr(const std::string& s) {
        writeU32(static_cast<uint32_t>(s.size()));
        writeRaw(s.data(), s.size());
        align4();
    }

    void writeBytesAligned(const uint8_t* data, size_t n) {
        writeU32(static_cast<uint32_t>(n));
        writeRaw(data, n);
        align4();
    }

    void writeBytesAligned(const std::vector<uint8_t>& v) {
        writeBytesAligned(v.data(), v.size());
    }
};

// Unity 2021.3 SerializedShader parameter structures
struct VecParam {
    int32_t nameIndex = 0;
    int32_t index = 0;
    int32_t arraySize = 0;
    int8_t type = 0; // 0=float, 1=int, 2=bool
    int8_t dim = 0;
    uint16_t pad = 0;
};

struct MatParam {
    int32_t nameIndex = 0;
    int32_t index = 0;
    int32_t arraySize = 0;
    int8_t type = 0;
    int8_t rowCount = 0;
    uint16_t pad = 0;
};

struct TexParam {
    int32_t nameIndex = 0;
    int32_t index = 0;
    int32_t samplerIndex = -1;
    uint8_t multisampled = 0;
    int8_t dim = 0;
    uint16_t pad = 0;
};

struct BufBind {
    int32_t nameIndex = 0;
    int32_t index = 0;
    int32_t extra = 0;
};

struct StructParam {
    int32_t nameIndex = 0;
    int32_t index = 0;
    int32_t arraySize = 0;
    int32_t structSize = 0;
    std::vector<VecParam> vecs;
    std::vector<MatParam> mats;
};

struct CbParam {
    int32_t nameIndex = 0;
    int32_t size = 0;
    std::vector<VecParam> vecs;
    std::vector<MatParam> mats;
    std::vector<StructParam> structs;
    bool partial = false;
};

struct ProgParams {
    std::vector<VecParam> vecs;
    std::vector<MatParam> mats;
    std::vector<TexParam> texs;
    std::vector<BufBind> bufs;
    std::vector<CbParam> cbs;
    std::vector<BufBind> cbbs;
};

struct PspEntry {
    uint32_t blobIndex = 0;
    std::vector<uint16_t> kwIndices;
    int64_t shaderRequirements = 0;
    int8_t gpuProgramType = 0;
};

struct PbVar {
    std::string name;
    uint8_t meta[24] = {};
};

struct PbStruct {
    std::string name;
    uint8_t hdr[16] = {};
    std::vector<PbVar> members;
};

struct PbCbuf {
    std::string name;
    uint32_t size = 0;
    std::vector<PbVar> vars;
    std::vector<PbStruct> structs;
};

struct PbBind {
    std::string name;
    uint32_t type = 0; // 0=TEX(4 u32), 1=CB(3 u32), 2=BUF(3 u32)
    uint32_t raw[4] = {};
};

struct ParamBlock {
    uint8_t hdrRest[16] = {};
    std::vector<PbCbuf> cbufs;
    std::vector<PbBind> binds;
};

// Implemented in spv_rewrite.cpp
struct SpvPairInput {
    const std::vector<uint8_t>& vsSpvRaw;
    const std::vector<uint8_t>& fsSpvRaw;
    const uint8_t* vsDxbc = nullptr;
    size_t vsDxbcSize = 0;
    const ParamBlock& vsPb;
    const ParamBlock& fsPb;
    const std::vector<std::string>& kwNames;
    const std::vector<uint16_t>& kwIdxs;
    const ProgParams& vsParams;
    const ProgParams& fsParams;
    const std::vector<std::pair<std::string, int32_t>>& nameIndices;
};

bool buildPairAndParam(
    const SpvPairInput& in,
    std::vector<uint8_t>& outSubprogBlk,
    std::vector<uint8_t>& outPbBytes,
    std::string& outErr);

} // namespace elin::shaderconv
