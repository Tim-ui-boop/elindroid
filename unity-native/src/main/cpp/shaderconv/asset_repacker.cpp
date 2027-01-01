#include "elin_shaderconv.h"
#include "shader_internal.h"

#include <algorithm>
#include <array>
#include <cerrno>
#include <cstdio>
#include <cstring>
#include <fstream>
#include <map>
#include <set>
#include <sstream>
#include <string>
#include <sys/stat.h>
#include <unistd.h>
#include <unordered_map>
#include <unordered_set>
#include <utility>
#include <vector>

namespace elin::shaderconv {

namespace {

static inline uint32_t readU32BE(const uint8_t* p) {
    return (uint32_t(p[0]) << 24) | (uint32_t(p[1]) << 16) | (uint32_t(p[2]) << 8) | uint32_t(p[3]);
}

static inline uint64_t readU64BE(const uint8_t* p) {
    return (uint64_t(readU32BE(p)) << 32) | uint64_t(readU32BE(p + 4));
}

static inline void writeU64BE(uint8_t* p, uint64_t v) {
    p[0] = uint8_t((v >> 56) & 0xFFu);
    p[1] = uint8_t((v >> 48) & 0xFFu);
    p[2] = uint8_t((v >> 40) & 0xFFu);
    p[3] = uint8_t((v >> 32) & 0xFFu);
    p[4] = uint8_t((v >> 24) & 0xFFu);
    p[5] = uint8_t((v >> 16) & 0xFFu);
    p[6] = uint8_t((v >> 8) & 0xFFu);
    p[7] = uint8_t(v & 0xFFu);
}

static inline int32_t readI32LE(const uint8_t* p) {
    int32_t v = 0;
    std::memcpy(&v, p, 4);
    return v;
}

static inline uint32_t readU32LE(const uint8_t* p) {
    uint32_t v = 0;
    std::memcpy(&v, p, 4);
    return v;
}

static inline int64_t readI64LE(const uint8_t* p) {
    int64_t v = 0;
    std::memcpy(&v, p, 8);
    return v;
}

static inline void writeI64LE(uint8_t* p, int64_t v) {
    std::memcpy(p, &v, 8);
}

static inline void writeU32LE(uint8_t* p, uint32_t v) {
    std::memcpy(p, &v, 4);
}

static bool fileExists(const std::string& p) {
    struct stat st{};
    return ::stat(p.c_str(), &st) == 0 && S_ISREG(st.st_mode);
}

static uint64_t getFileSize(const std::string& p) {
    struct stat st{};
    if (::stat(p.c_str(), &st) != 0) return 0;
    return uint64_t(st.st_size);
}

static bool mkdirP(const std::string& dir) {
    if (dir.empty()) return false;
    std::string cur;
    if (dir[0] == '/') cur = "/";
    size_t i = (dir[0] == '/') ? 1 : 0;
    while (i <= dir.size()) {
        size_t next = dir.find('/', i);
        std::string part = (next == std::string::npos) ? dir.substr(i) : dir.substr(i, next - i);
        if (!part.empty()) {
            if (!cur.empty() && cur.back() != '/') cur.push_back('/');
            cur += part;
            struct stat st{};
            if (::stat(cur.c_str(), &st) != 0) {
                if (::mkdir(cur.c_str(), 0755) != 0 && errno != EEXIST) {
                    return false;
                }
            }
        }
        if (next == std::string::npos) break;
        i = next + 1;
    }
    return true;
}

static std::string parentDir(const std::string& path) {
    size_t slash = path.find_last_of('/');
    if (slash == std::string::npos) return ".";
    if (slash == 0) return "/";
    return path.substr(0, slash);
}

static std::string baseName(const std::string& path) {
    size_t slash = path.find_last_of('/');
    if (slash == std::string::npos) return path;
    return path.substr(slash + 1);
}

static bool copyFileAtomic(const std::string& src, const std::string& dst, std::string& outErr) {
    if (!mkdirP(parentDir(dst))) {
        outErr = "mkdir failed for " + parentDir(dst);
        return false;
    }
    std::string tmp = dst + ".tmp";
    FILE* fi = std::fopen(src.c_str(), "rb");
    if (!fi) {
        outErr = "cannot open " + src;
        return false;
    }
    FILE* fo = std::fopen(tmp.c_str(), "wb");
    if (!fo) {
        std::fclose(fi);
        outErr = "cannot create " + tmp;
        return false;
    }
    std::vector<uint8_t> buf(1 << 20);
    bool ok = true;
    while (true) {
        size_t n = std::fread(buf.data(), 1, buf.size(), fi);
        if (n > 0) {
            if (std::fwrite(buf.data(), 1, n, fo) != n) {
                outErr = "write failed for " + tmp;
                ok = false;
                break;
            }
        }
        if (n < buf.size()) {
            if (std::ferror(fi)) {
                outErr = "read failed for " + src;
                ok = false;
            }
            break;
        }
    }
    std::fclose(fi);
    if (std::fflush(fo) != 0) ok = false;
    if (std::fclose(fo) != 0) ok = false;
    if (!ok) {
        ::unlink(tmp.c_str());
        return false;
    }
    if (::rename(tmp.c_str(), dst.c_str()) != 0) {
        ::unlink(tmp.c_str());
        outErr = "rename failed for " + dst;
        return false;
    }
    return true;
}

static bool readFVal(ByteReader& r) {
    float f = 0;
    std::string s;
    return r.readF32(f) && r.readStr(s);
}

static bool readVVal(ByteReader& r) {
    std::string s;
    return readFVal(r) && readFVal(r) && readFVal(r) && readFVal(r) && r.readStr(s);
}

static bool skipTags(ByteReader& r) {
    uint32_t n = 0;
    if (!r.readU32(n)) return false;
    std::string k, v;
    for (uint32_t i = 0; i < n; ++i) {
        if (!r.readStr(k) || !r.readStr(v)) return false;
    }
    return true;
}

static bool skipState(ByteReader& r) {
    std::string name;
    if (!r.readStr(name)) return false;
    for (int i = 0; i < 8; ++i) {
        for (int j = 0; j < 7; ++j) {
            if (!readFVal(r)) return false;
        }
    }
    bool rtSep = false;
    if (!r.readBool4(rtSep)) return false;
    for (int i = 0; i < 8; ++i) if (!readFVal(r)) return false;
    for (int i = 0; i < 3; ++i) {
        for (int j = 0; j < 4; ++j) {
            if (!readFVal(r)) return false;
        }
    }
    for (int i = 0; i < 3; ++i) if (!readFVal(r)) return false;
    for (int i = 0; i < 3; ++i) if (!readFVal(r)) return false;
    if (!readVVal(r)) return false;
    int32_t i32 = 0;
    bool lit = false;
    return r.readI32(i32) && r.readI32(i32) && skipTags(r) && r.readI32(i32) && r.readBool4(lit);
}

static bool readVecParam(ByteReader& r, VecParam& v) {
    return r.readI32(v.nameIndex) && r.readI32(v.index) && r.readI32(v.arraySize) &&
           r.readI8(v.type) && r.readI8(v.dim) && r.readU16(v.pad);
}

static bool readMatParam(ByteReader& r, MatParam& m) {
    return r.readI32(m.nameIndex) && r.readI32(m.index) && r.readI32(m.arraySize) &&
           r.readI8(m.type) && r.readI8(m.rowCount) && r.readU16(m.pad);
}

static bool readTexParam(ByteReader& r, TexParam& t) {
    return r.readI32(t.nameIndex) && r.readI32(t.index) && r.readI32(t.samplerIndex) &&
           r.readU8(t.multisampled) && r.readI8(t.dim) && r.readU16(t.pad);
}

static bool readBufBind(ByteReader& r, BufBind& b) {
    return r.readI32(b.nameIndex) && r.readI32(b.index) && r.readI32(b.extra);
}

static bool readStructParam(ByteReader& r, StructParam& s) {
    if (!r.readI32(s.nameIndex) || !r.readI32(s.index) || !r.readI32(s.arraySize) || !r.readI32(s.structSize)) {
        return false;
    }
    uint32_t nv = 0;
    if (!r.readU32(nv)) return false;
    s.vecs.resize(nv);
    for (uint32_t i = 0; i < nv; ++i) if (!readVecParam(r, s.vecs[i])) return false;
    uint32_t nm = 0;
    if (!r.readU32(nm)) return false;
    s.mats.resize(nm);
    for (uint32_t i = 0; i < nm; ++i) if (!readMatParam(r, s.mats[i])) return false;
    return true;
}

static bool readCbParam(ByteReader& r, CbParam& c) {
    if (!r.readI32(c.nameIndex)) return false;
    uint32_t nm = 0;
    if (!r.readU32(nm)) return false;
    c.mats.resize(nm);
    for (uint32_t i = 0; i < nm; ++i) if (!readMatParam(r, c.mats[i])) return false;
    uint32_t nv = 0;
    if (!r.readU32(nv)) return false;
    c.vecs.resize(nv);
    for (uint32_t i = 0; i < nv; ++i) if (!readVecParam(r, c.vecs[i])) return false;
    uint32_t ns = 0;
    if (!r.readU32(ns)) return false;
    c.structs.resize(ns);
    for (uint32_t i = 0; i < ns; ++i) if (!readStructParam(r, c.structs[i])) return false;
    return r.readI32(c.size) && r.readBool4(c.partial);
}

static bool readProgParams(ByteReader& r, ProgParams& pp) {
    uint32_t nv = 0;
    if (!r.readU32(nv)) return false;
    pp.vecs.resize(nv);
    for (uint32_t i = 0; i < nv; ++i) if (!readVecParam(r, pp.vecs[i])) return false;
    uint32_t nm = 0;
    if (!r.readU32(nm)) return false;
    pp.mats.resize(nm);
    for (uint32_t i = 0; i < nm; ++i) if (!readMatParam(r, pp.mats[i])) return false;
    uint32_t nt = 0;
    if (!r.readU32(nt)) return false;
    pp.texs.resize(nt);
    for (uint32_t i = 0; i < nt; ++i) if (!readTexParam(r, pp.texs[i])) return false;
    uint32_t nb = 0;
    if (!r.readU32(nb)) return false;
    pp.bufs.resize(nb);
    for (uint32_t i = 0; i < nb; ++i) if (!readBufBind(r, pp.bufs[i])) return false;
    uint32_t nc = 0;
    if (!r.readU32(nc)) return false;
    pp.cbs.resize(nc);
    for (uint32_t i = 0; i < nc; ++i) if (!readCbParam(r, pp.cbs[i])) return false;
    uint32_t ncb = 0;
    if (!r.readU32(ncb)) return false;
    pp.cbbs.resize(ncb);
    for (uint32_t i = 0; i < ncb; ++i) if (!readBufBind(r, pp.cbbs[i])) return false;
    uint32_t nuav = 0;
    if (!r.readU32(nuav)) return false;
    if (!r.skip(size_t(nuav) * 12u)) return false;
    uint32_t nsamp = 0;
    if (!r.readU32(nsamp)) return false;
    if (!r.skip(size_t(nsamp) * 8u)) return false;
    return true;
}

static bool readPspEntry(ByteReader& r, PspEntry& e) {
    if (!r.readU32(e.blobIndex)) return false;
    if (!r.readVecU16Aligned(e.kwIndices)) return false;
    if (!r.readI64(e.shaderRequirements)) return false;
    if (!r.readI8(e.gpuProgramType)) return false;
    r.align4();
    return true;
}

struct ParsedProgram {
    size_t pspOff = 0;
    size_t endOff = 0;
    std::vector<std::vector<PspEntry>> psp;
    std::vector<std::vector<uint32_t>> pbi;
    ProgParams params;
};

static bool readProgramV2021(ByteReader& r, ParsedProgram& prog, std::string& err) {
    uint32_t nSub = 0;
    if (!r.readU32(nSub) || nSub != 0) {
        err = "non-empty m_SubPrograms";
        return false;
    }
    prog.pspOff = r.pos;
    uint32_t outerPsp = 0;
    if (!r.readU32(outerPsp)) return false;
    prog.psp.resize(outerPsp);
    for (uint32_t i = 0; i < outerPsp; ++i) {
        uint32_t inner = 0;
        if (!r.readU32(inner)) return false;
        prog.psp[i].resize(inner);
        for (uint32_t j = 0; j < inner; ++j) {
            if (!readPspEntry(r, prog.psp[i][j])) return false;
        }
    }
    uint32_t outerPbi = 0;
    if (!r.readU32(outerPbi)) return false;
    prog.pbi.resize(outerPbi);
    for (uint32_t i = 0; i < outerPbi; ++i) {
        if (!r.readVecU32(prog.pbi[i])) return false;
    }
    if (!readProgParams(r, prog.params)) return false;
    prog.endOff = r.pos;
    return true;
}

struct ParsedPass {
    size_t platStart = 0;
    size_t platEnd = 0;
    std::vector<int8_t> plats;
    std::vector<std::pair<std::string, int32_t>> nameIndices;
    ParsedProgram progV;
    ParsedProgram progF;
};

struct ParsedShader {
    std::vector<std::vector<ParsedPass>> subshaders;
    std::vector<std::string> kwNames;
    std::vector<uint32_t> platforms;
    std::vector<std::vector<uint32_t>> offsets;
    std::vector<std::vector<uint32_t>> clens;
    std::vector<std::vector<uint32_t>> dlens;
    std::vector<uint8_t> blob;
    size_t arrStart = 0;
    size_t arrEnd = 0;
};

static bool readShaderSpans(const uint8_t* raw, size_t len, ParsedShader& out, std::string& err) {
    ByteReader r(raw, len);
    std::string tmpStr;
    if (!r.readStr(tmpStr)) { err = "obj_name"; return false; }

    uint32_t nProps = 0;
    if (!r.readU32(nProps)) { err = "nProps"; return false; }
    for (uint32_t i = 0; i < nProps; ++i) {
        if (!r.readStr(tmpStr) || !r.readStr(tmpStr)) return false;
        uint32_t nattr = 0;
        if (!r.readU32(nattr)) return false;
        for (uint32_t j = 0; j < nattr; ++j) if (!r.readStr(tmpStr)) return false;
        if (!r.skip(24)) return false; // type, flags, 4 floats
        if (!r.readStr(tmpStr)) return false;
        int32_t dim = 0;
        if (!r.readI32(dim)) return false;
    }

    uint32_t nss = 0;
    if (!r.readU32(nss)) { err = "nss"; return false; }
    out.subshaders.resize(nss);
    for (uint32_t si = 0; si < nss; ++si) {
        uint32_t npasses = 0;
        if (!r.readU32(npasses)) { err = "npasses"; return false; }
        out.subshaders[si].resize(npasses);
        for (uint32_t pi = 0; pi < npasses; ++pi) {
            ParsedPass& pa = out.subshaders[si][pi];
            uint32_t nh = 0;
            if (!r.readU32(nh) || !r.skip(size_t(nh) * 16u)) { err = "edHash"; return false; }
            pa.platStart = r.pos;
            uint32_t npl = 0;
            if (!r.readU32(npl)) return false;
            pa.plats.resize(npl);
            for (uint32_t k = 0; k < npl; ++k) if (!r.readI8(pa.plats[k])) return false;
            r.align4();
            pa.platEnd = r.pos;

            uint32_t nni = 0;
            if (!r.readU32(nni)) return false;
            pa.nameIndices.resize(nni);
            for (uint32_t k = 0; k < nni; ++k) {
                if (!r.readStr(pa.nameIndices[k].first) || !r.readI32(pa.nameIndices[k].second)) return false;
            }
            int32_t ptype = 0;
            uint32_t pmask = 0;
            if (!r.readI32(ptype) || !skipState(r) || !r.readU32(pmask)) { err = "state"; return false; }

            ParsedProgram dummy;
            if (!readProgramV2021(r, pa.progV, err)) return false;
            if (!readProgramV2021(r, pa.progF, err)) return false;
            if (!readProgramV2021(r, dummy, err)) return false; // G
            if (!readProgramV2021(r, dummy, err)) return false; // H
            if (!readProgramV2021(r, dummy, err)) return false; // D
            if (!readProgramV2021(r, dummy, err)) return false; // RT

            uint8_t hi = 0, hp = 0;
            if (!r.readU8(hi) || !r.readU8(hp)) return false;
            r.align4();
            if (!r.readStr(tmpStr) || !r.readStr(tmpStr) || !r.readStr(tmpStr)) return false;
            if (!skipTags(r)) return false;
            std::vector<uint16_t> kwMask;
            if (!r.readVecU16Aligned(kwMask)) return false;
        }
        if (!skipTags(r)) return false;
        int32_t lod = 0;
        if (!r.readI32(lod)) return false;
    }

    uint32_t nkw = 0;
    if (!r.readU32(nkw)) return false;
    out.kwNames.resize(nkw);
    for (uint32_t i = 0; i < nkw; ++i) if (!r.readStr(out.kwNames[i])) return false;
    uint32_t nkwf = 0;
    if (!r.readU32(nkwf) || !r.skip(nkwf)) return false;
    r.align4();

    if (!r.readStr(tmpStr) || !r.readStr(tmpStr) || !r.readStr(tmpStr)) return false;
    uint32_t ndep = 0;
    if (!r.readU32(ndep)) return false;
    for (uint32_t i = 0; i < ndep; ++i) if (!r.readStr(tmpStr) || !r.readStr(tmpStr)) return false;
    uint32_t nce = 0;
    if (!r.readU32(nce)) return false;
    for (uint32_t i = 0; i < nce; ++i) if (!r.readStr(tmpStr) || !r.readStr(tmpStr)) return false;
    bool dis = false;
    if (!r.readBool4(dis)) return false;

    out.arrStart = r.pos;
    if (!r.readVecU32(out.platforms)) return false;
    auto readNestedU32 = [&](std::vector<std::vector<uint32_t>>& dst) -> bool {
        uint32_t n = 0;
        if (!r.readU32(n)) return false;
        dst.resize(n);
        for (uint32_t i = 0; i < n; ++i) if (!r.readVecU32(dst[i])) return false;
        return true;
    };
    if (!readNestedU32(out.offsets) || !readNestedU32(out.clens) || !readNestedU32(out.dlens)) return false;
    if (!r.readBytesAligned(out.blob)) return false;
    std::vector<uint32_t> stageCounts;
    if (!r.readVecU32(stageCounts)) return false;
    out.arrEnd = r.pos;
    return out.arrEnd <= len;
}

static bool extractDxbc(const std::vector<uint8_t>& blk, const uint8_t*& outPtr, size_t& outSize) {
    if (blk.size() < 32) return false;
    for (size_t i = 0; i + 4 <= blk.size(); ++i) {
        if (blk[i] == 'D' && blk[i + 1] == 'X' && blk[i + 2] == 'B' && blk[i + 3] == 'C') {
            if (i + 28 > blk.size()) return false;
            uint32_t sz = readU32LE(blk.data() + i + 24);
            if (sz < 32 || i + sz > blk.size()) return false;
            outPtr = blk.data() + i;
            outSize = sz;
            return true;
        }
    }
    return false;
}

static bool parseParamBlock(const std::vector<uint8_t>& b, ParamBlock& out, std::string& err) {
    ByteReader r(b.data(), b.size());
    uint32_t ver = 0, nSec = 0;
    if (!r.readU32(ver) || !r.readU32(nSec) || ver != 202012090u || nSec == 0) {
        err = "bad param block header";
        return false;
    }
    if (!r.readRaw(out.hdrRest, 16)) { err = "pb hdrRest"; return false; }
    out.cbufs.resize(nSec - 1u);
    for (uint32_t i = 0; i < nSec - 1u; ++i) {
        PbCbuf& cb = out.cbufs[i];
        uint32_t nVars = 0;
        if (!r.readStr(cb.name) || !r.readU32(cb.size) || !r.readU32(nVars)) return false;
        cb.vars.resize(nVars);
        for (uint32_t j = 0; j < nVars; ++j) {
            if (!r.readStr(cb.vars[j].name) || !r.readRaw(cb.vars[j].meta, 24)) return false;
        }
        uint32_t nStruct = 0;
        if (!r.readU32(nStruct)) return false;
        cb.structs.resize(nStruct);
        for (uint32_t j = 0; j < nStruct; ++j) {
            PbStruct& st = cb.structs[j];
            if (!r.readStr(st.name) || !r.readRaw(st.hdr, 16)) return false;
            uint32_t nMem = readU32LE(st.hdr + 12);
            st.members.resize(nMem);
            for (uint32_t k = 0; k < nMem; ++k) {
                if (!r.readStr(st.members[k].name) || !r.readRaw(st.members[k].meta, 24)) return false;
            }
        }
    }
    uint32_t nBind = 0;
    if (!r.readU32(nBind)) return false;
    out.binds.resize(nBind);
    for (uint32_t i = 0; i < nBind; ++i) {
        PbBind& bd = out.binds[i];
        if (!r.readStr(bd.name)) return false;
        if (r.pos + 4 > r.size) return false;
        bd.type = readU32LE(r.data + r.pos);
        if (bd.type == 0) {
            if (!r.readRaw(bd.raw, 16)) return false;
        } else {
            if (!r.readRaw(bd.raw, 12)) return false;
        }
    }
    if (!r.atEnd()) {
        err = "pb leftover bytes";
        return false;
    }
    return true;
}

static void writePspVec(ByteWriter& bw, const std::vector<std::vector<PspEntry>>& outer) {
    bw.writeU32(uint32_t(outer.size()));
    for (const auto& inner : outer) {
        bw.writeU32(uint32_t(inner.size()));
        for (const auto& e : inner) {
            bw.writeU32(e.blobIndex);
            bw.writeU32(uint32_t(e.kwIndices.size()));
            for (uint16_t kw : e.kwIndices) bw.writeU16(kw);
            bw.align4();
            bw.writeI64(e.shaderRequirements);
            bw.writeI8(e.gpuProgramType);
            bw.writeU8(0);
            bw.writeU8(0);
            bw.writeU8(0);
        }
    }
}

static void writePbiVec(ByteWriter& bw, const std::vector<std::vector<uint32_t>>& outer) {
    bw.writeU32(uint32_t(outer.size()));
    for (const auto& inner : outer) {
        bw.writeU32(uint32_t(inner.size()));
        for (uint32_t x : inner) bw.writeU32(x);
    }
}

struct ByteHash {
    size_t operator()(const std::string& s) const noexcept {
        // FNV-1a 64-bit
        size_t h = 14695981039346656037ull;
        for (unsigned char c : s) {
            h ^= c;
            h *= 1099511628211ull;
        }
        return h;
    }
};

struct SpvCache {
    std::unordered_map<std::string, std::vector<uint8_t>, ByteHash> map;
};

static bool getOrCompileDxbc(
    const uint8_t* dxbc,
    size_t size,
    SpvCache& cache,
    ConvertStats& stats,
    const std::vector<uint8_t>*& outSpv,
    std::string& outErr)
{
    std::string key(reinterpret_cast<const char*>(dxbc), size);
    auto it = cache.map.find(key);
    if (it != cache.map.end()) {
        ++stats.dxbcCacheHits;
        outSpv = &it->second;
        return true;
    }
    std::vector<uint8_t> spv;
    if (!compileDxbcToSpv(dxbc, size, spv, outErr)) {
        return false;
    }
    ++stats.dxbcCompiled;
    auto ins = cache.map.emplace(std::move(key), std::move(spv));
    outSpv = &ins.first->second;
    return true;
}

struct Patch {
    size_t start = 0;
    size_t end = 0;
    std::vector<uint8_t> repl;
};

struct PairKey {
    uint32_t vBi, fBi, vPbi, fPbi;
    std::vector<uint16_t> kws;
    bool operator<(const PairKey& o) const {
        if (vBi != o.vBi) return vBi < o.vBi;
        if (fBi != o.fBi) return fBi < o.fBi;
        if (vPbi != o.vPbi) return vPbi < o.vPbi;
        if (fPbi != o.fPbi) return fPbi < o.fPbi;
        return kws < o.kws;
    }
};

static bool repackOneShader(
    const std::vector<uint8_t>& raw,
    std::vector<uint8_t>& outRepacked,
    bool& outChanged,
    SpvCache& spvCache,
    ConvertStats& stats,
    std::string& outErr)
{
    outChanged = false;
    ParsedShader info;
    if (!readShaderSpans(raw.data(), raw.size(), info, outErr)) {
        return false;
    }

    int pidx = -1;
    for (size_t i = 0; i < info.platforms.size(); ++i) {
        if (info.platforms[i] == 4u) { pidx = int(i); break; }
    }
    if (pidx < 0) {
        return true; // No D3D11 blobs to convert
    }

    // Decompress all segments of platform 4 into segEnts
    std::vector<std::vector<uint8_t>> segEnts;
    const auto& segOffs = info.offsets[size_t(pidx)];
    const auto& segClens = info.clens[size_t(pidx)];
    const auto& segDlens = info.dlens[size_t(pidx)];
    for (size_t si = 0; si < segOffs.size(); ++si) {
        if (segOffs[si] + segClens[si] > info.blob.size()) {
            outErr = "blob segment OOB";
            return false;
        }
        std::vector<uint8_t> dec(segDlens[si]);
        if (!lz4DecompressRaw(info.blob.data() + segOffs[si], segClens[si], dec.data(), dec.size())) {
            outErr = "LZ4 decompress failed";
            return false;
        }
        if (dec.size() < 4) { outErr = "dec blob too small"; return false; }
        uint32_t nblk = readU32LE(dec.data());
        if (4u + size_t(nblk) * 12u > dec.size()) { outErr = "dec tbl OOB"; return false; }
        for (uint32_t bi = 0; bi < nblk; ++bi) {
            uint32_t bo = readU32LE(dec.data() + 4 + bi * 12);
            uint32_t bl = readU32LE(dec.data() + 4 + bi * 12 + 4);
            if (size_t(bo) + size_t(bl) > dec.size()) { outErr = "block OOB"; return false; }
            segEnts.emplace_back(dec.begin() + bo, dec.begin() + bo + bl);
        }
    }

    // Deduplicated output block pool for platform 18
    std::vector<std::vector<uint8_t>> newBlocks;
    std::unordered_map<std::string, uint32_t, ByteHash> blockCache;
    auto addBlk = [&](std::vector<uint8_t>&& data) -> uint32_t {
        std::string key(reinterpret_cast<const char*>(data.data()), data.size());
        auto it = blockCache.find(key);
        if (it != blockCache.end()) return it->second;
        uint32_t idx = uint32_t(newBlocks.size());
        blockCache.emplace(std::move(key), idx);
        newBlocks.push_back(std::move(data));
        return idx;
    };

    std::vector<Patch> patches;
    std::map<PairKey, std::pair<uint32_t, uint32_t>> pairCache;
    int totalPairsSh = 0;

    for (size_t si = 0; si < info.subshaders.size(); ++si) {
        for (size_t pi = 0; pi < info.subshaders[si].size(); ++pi) {
            const ParsedPass& pa = info.subshaders[si][pi];
            bool hasPlat4 = false;
            for (int8_t p : pa.plats) if (p == 4) { hasPlat4 = true; break; }
            if (!hasPlat4) continue;

            // Patch pass m_Platforms: [4] -> [18]
            ByteWriter pw;
            pw.writeU32(uint32_t(pa.plats.size()));
            for (int8_t p : pa.plats) pw.writeI8((p == 4) ? int8_t(18) : p);
            pw.align4();
            patches.push_back({pa.platStart, pa.platEnd, std::move(pw.buf)});

            if (pa.progV.psp.size() <= 3 || pa.progF.psp.size() <= 3) continue;
            const auto& vPsps = pa.progV.psp[3];
            const auto& fPsps = pa.progF.psp[3];
            if (pa.progV.pbi.size() <= 3 || pa.progF.pbi.size() <= 3) continue;
            const auto& vPbis = pa.progV.pbi[3];
            const auto& fPbis = pa.progF.pbi[3];
            if (vPsps.empty() || fPsps.empty()) continue;

            struct PairRef {
                size_t vi;
                size_t fi;
                std::vector<uint16_t> mergedKw;
            };
            std::vector<PairRef> pairs;

            std::set<std::vector<uint16_t>> vKwSet, fKwSet;
            for (const auto& vx : vPsps) vKwSet.insert(vx.kwIndices);
            for (const auto& fx : fPsps) fKwSet.insert(fx.kwIndices);

            if (vKwSet == fKwSet) {
                std::map<std::vector<uint16_t>, size_t> fByKw;
                for (size_t fi = 0; fi < fPsps.size(); ++fi) fByKw[fPsps[fi].kwIndices] = fi;
                for (size_t vi = 0; vi < vPsps.size(); ++vi) {
                    pairs.push_back({vi, fByKw[vPsps[vi].kwIndices], vPsps[vi].kwIndices});
                }
            } else {
                std::set<uint16_t> vAll, fAll, shared;
                for (const auto& s : vKwSet) vAll.insert(s.begin(), s.end());
                for (const auto& s : fKwSet) fAll.insert(s.begin(), s.end());
                std::set_intersection(vAll.begin(), vAll.end(), fAll.begin(), fAll.end(), std::inserter(shared, shared.begin()));

                std::map<std::vector<uint16_t>, std::vector<size_t>> fByShared;
                for (size_t fi = 0; fi < fPsps.size(); ++fi) {
                    std::vector<uint16_t> key;
                    for (uint16_t k : fPsps[fi].kwIndices) if (shared.count(k)) key.push_back(k);
                    std::sort(key.begin(), key.end());
                    fByShared[std::move(key)].push_back(fi);
                }
                for (size_t vi = 0; vi < vPsps.size(); ++vi) {
                    std::vector<uint16_t> key;
                    for (uint16_t k : vPsps[vi].kwIndices) if (shared.count(k)) key.push_back(k);
                    std::sort(key.begin(), key.end());
                    auto it = fByShared.find(key);
                    if (it == fByShared.end()) continue;
                    for (size_t fi : it->second) {
                        std::vector<uint16_t> merged = vPsps[vi].kwIndices;
                        merged.insert(merged.end(), fPsps[fi].kwIndices.begin(), fPsps[fi].kwIndices.end());
                        std::sort(merged.begin(), merged.end());
                        merged.erase(std::unique(merged.begin(), merged.end()), merged.end());
                        pairs.push_back({vi, fi, std::move(merged)});
                    }
                }
                if (pairs.size() > 512) {
                    ++stats.cappedPasses;
                    pairs.resize(512);
                }
            }

            std::vector<PspEntry> newVPsps;
            std::vector<uint32_t> newVPbis;
            newVPsps.reserve(pairs.size());
            newVPbis.reserve(pairs.size());

            for (const auto& pr : pairs) {
                const PspEntry& vx = vPsps[pr.vi];
                const PspEntry& fx = fPsps[pr.fi];
                uint32_t vPbi = vPbis[pr.vi];
                uint32_t fPbi = fPbis[pr.fi];

                PairKey ck{vx.blobIndex, fx.blobIndex, vPbi, fPbi, pr.mergedKw};
                uint32_t subIdx = 0, pbIdx = 0;
                auto pIt = pairCache.find(ck);
                if (pIt != pairCache.end()) {
                    subIdx = pIt->second.first;
                    pbIdx = pIt->second.second;
                } else {
                    if (vx.blobIndex >= segEnts.size() || fx.blobIndex >= segEnts.size() ||
                        vPbi >= segEnts.size() || fPbi >= segEnts.size()) {
                        outErr = "segEnts index OOB";
                        return false;
                    }
                    const uint8_t* vDxbc = nullptr; size_t vDxbcSz = 0;
                    const uint8_t* fDxbc = nullptr; size_t fDxbcSz = 0;
                    if (!extractDxbc(segEnts[vx.blobIndex], vDxbc, vDxbcSz) ||
                        !extractDxbc(segEnts[fx.blobIndex], fDxbc, fDxbcSz)) {
                        outErr = "missing DXBC";
                        return false;
                    }
                    const std::vector<uint8_t>* vSpv = nullptr;
                    const std::vector<uint8_t>* fSpv = nullptr;
                    if (!getOrCompileDxbc(vDxbc, vDxbcSz, spvCache, stats, vSpv, outErr) ||
                        !getOrCompileDxbc(fDxbc, fDxbcSz, spvCache, stats, fSpv, outErr)) {
                        return false;
                    }
                    ParamBlock vPb, fPb;
                    if (!parseParamBlock(segEnts[vPbi], vPb, outErr) ||
                        !parseParamBlock(segEnts[fPbi], fPb, outErr)) {
                        return false;
                    }
                    SpvPairInput pin{
                        *vSpv, *fSpv, vDxbc, vDxbcSz,
                        vPb, fPb, info.kwNames, pr.mergedKw,
                        pa.progV.params, pa.progF.params, pa.nameIndices
                    };
                    std::vector<uint8_t> subBlk, pbBlk;
                    if (!buildPairAndParam(pin, subBlk, pbBlk, outErr)) {
                        return false;
                    }
                    // Param block first (matches Unity convention), then subprogram block
                    pbIdx = addBlk(std::move(pbBlk));
                    subIdx = addBlk(std::move(subBlk));
                    pairCache.emplace(std::move(ck), std::make_pair(subIdx, pbIdx));
                    ++stats.pairsBuilt;
                }
                PspEntry outE;
                outE.blobIndex = subIdx;
                outE.kwIndices = pr.mergedKw;
                outE.shaderRequirements = vx.shaderRequirements | fx.shaderRequirements;
                outE.gpuProgramType = 25; // Vulkan combined VS+FS
                newVPsps.push_back(std::move(outE));
                newVPbis.push_back(pbIdx);
                ++totalPairsSh;
            }

            constexpr size_t kVkOuterLen = 4;
            std::vector<std::vector<PspEntry>> vPspOuter(kVkOuterLen);
            std::vector<std::vector<uint32_t>> vPbiOuter(kVkOuterLen);
            std::vector<std::vector<PspEntry>> fPspOuter(kVkOuterLen);
            std::vector<std::vector<uint32_t>> fPbiOuter(kVkOuterLen);
            for (size_t t = 0; t < 3; ++t) {
                vPspOuter[t] = newVPsps;
                vPbiOuter[t] = newVPbis;
            }

            uint8_t emptyParams[32] = {};
            ByteWriter vRepl;
            writePspVec(vRepl, vPspOuter);
            writePbiVec(vRepl, vPbiOuter);
            vRepl.writeRaw(emptyParams, 32);

            ByteWriter fRepl;
            writePspVec(fRepl, fPspOuter);
            writePbiVec(fRepl, fPbiOuter);
            fRepl.writeRaw(emptyParams, 32);

            patches.push_back({pa.progV.pspOff, pa.progV.endOff, std::move(vRepl.buf)});
            patches.push_back({pa.progF.pspOff, pa.progF.endOff, std::move(fRepl.buf)});
        }
    }

    // Build decompressed segment table: [nblk] + [(off, len, seg=0) * nblk] + blocks
    size_t hdrSz = 4u + newBlocks.size() * 12u;
    size_t totalDec = hdrSz;
    for (const auto& blk : newBlocks) totalDec += blk.size();

    std::vector<uint8_t> decBlob(totalDec);
    writeU32LE(decBlob.data(), uint32_t(newBlocks.size()));
    size_t cur = hdrSz;
    for (size_t i = 0; i < newBlocks.size(); ++i) {
        writeU32LE(decBlob.data() + 4 + i * 12, uint32_t(cur));
        writeU32LE(decBlob.data() + 4 + i * 12 + 4, uint32_t(newBlocks[i].size()));
        writeU32LE(decBlob.data() + 4 + i * 12 + 8, 0u);
        if (!newBlocks[i].empty()) {
            std::memcpy(decBlob.data() + cur, newBlocks[i].data(), newBlocks[i].size());
        }
        cur += newBlocks[i].size();
    }
    std::vector<uint8_t> compBlob = lz4CompressRaw(decBlob.data(), decBlob.size());

    ByteWriter arr;
    arr.writeU32(1u); arr.writeU32(18u); // platforms = [18]
    arr.writeU32(1u); arr.writeU32(1u); arr.writeU32(0u); // offsets = [[0]]
    arr.writeU32(1u); arr.writeU32(1u); arr.writeU32(uint32_t(compBlob.size())); // compressedLengths
    arr.writeU32(1u); arr.writeU32(1u); arr.writeU32(uint32_t(decBlob.size()));  // decompressedLengths
    arr.writeBytesAligned(compBlob);
    arr.writeU32(1u); arr.writeU32(1u); // m_StageCounts = [1]
    patches.push_back({info.arrStart, info.arrEnd, std::move(arr.buf)});

    // Apply patches from end to start so offsets stay valid
    std::sort(patches.begin(), patches.end(), [](const Patch& a, const Patch& b) {
        return a.start > b.start;
    });
    outRepacked = raw;
    for (const auto& pt : patches) {
        outRepacked.erase(outRepacked.begin() + ptrdiff_t(pt.start), outRepacked.begin() + ptrdiff_t(pt.end));
        outRepacked.insert(outRepacked.begin() + ptrdiff_t(pt.start), pt.repl.begin(), pt.repl.end());
    }

    // Self-check repacked shader parses cleanly
    ParsedShader check;
    if (!readShaderSpans(outRepacked.data(), outRepacked.size(), check, outErr)) {
        outErr = "recheck failed: " + outErr;
        return false;
    }

    outChanged = true;
    ++stats.shadersOk;
    stats.pairsTotal += totalPairsSh;
    return true;
}

struct SfObjEntry {
    int64_t pid = 0;
    int64_t bstart = 0;
    uint32_t bsz = 0;
    int32_t tidx = 0;
    int32_t cid = 0;
};

static bool parseSfHeaderAndMeta(
    FILE* fi,
    uint8_t hdr[0x30],
    uint64_t& dataOff,
    std::vector<uint8_t>& meta,
    size_t& objTableOff,
    std::vector<SfObjEntry>& objs,
    std::string& err)
{
    if (std::fread(hdr, 1, 0x30, fi) != 0x30) {
        err = "cannot read SF header";
        return false;
    }
    uint32_t ver = readU32BE(hdr + 8);
    if (ver != 22u) {
        err = "expected SF v22, got " + std::to_string(ver);
        return false;
    }
    uint32_t metaSz = readU32BE(hdr + 0x14);
    dataOff = readU64BE(hdr + 0x20);
    meta.resize(metaSz);
    if (std::fread(meta.data(), 1, metaSz, fi) != metaSz) {
        err = "cannot read SF meta";
        return false;
    }

    size_t p = 0;
    while (p < meta.size() && meta[p] != 0) ++p;
    if (p + 10 > meta.size()) { err = "SF meta truncated"; return false; }
    p += 1 + 5; // null + plat(4) + enableTypeTree(1)
    int32_t nt = readI32LE(meta.data() + p);
    p += 4;
    if (nt < 0 || nt > 100000) { err = "bad SF type count"; return false; }
    std::vector<int32_t> types;
    types.reserve(size_t(nt));
    for (int32_t i = 0; i < nt; ++i) {
        if (p + 7 > meta.size()) { err = "SF type truncated"; return false; }
        int32_t cid = readI32LE(meta.data() + p);
        p += 7;
        if (cid == 114) p += 16;
        p += 16;
        types.push_back(cid);
    }
    if (p + 4 > meta.size()) { err = "SF nobj truncated"; return false; }
    int32_t nobj = readI32LE(meta.data() + p);
    p += 4;
    p = (p + 3u) & ~size_t(3u);
    if (nobj < 0 || p + size_t(nobj) * 24u > meta.size()) { err = "SF obj table truncated"; return false; }
    objTableOff = p;
    objs.resize(size_t(nobj));
    for (int32_t i = 0; i < nobj; ++i) {
        const uint8_t* e = meta.data() + p + size_t(i) * 24u;
        int64_t pid = readI64LE(e + 0);
        int64_t bstart = readI64LE(e + 8);
        uint32_t bsz = readU32LE(e + 16);
        int32_t tidx = readI32LE(e + 20);
        int32_t cid = (tidx >= 0 && size_t(tidx) < types.size()) ? types[size_t(tidx)] : -1;
        objs[size_t(i)] = {pid, bstart, bsz, tidx, cid};
    }
    return true;
}

static bool convertAssetFileWithCache(
    const std::string& inPath,
    const std::string& outPath,
    SpvCache& spvCache,
    ConvertStats& stats,
    const ConvertOptions& opts)
{
    FILE* fi = std::fopen(inPath.c_str(), "rb");
    if (!fi) {
        stats.firstError = "cannot open " + inPath;
        ++stats.shadersError;
        return false;
    }

    uint8_t hdr[0x30] = {};
    uint64_t dataOff = 0;
    std::vector<uint8_t> meta;
    size_t objTableOff = 0;
    std::vector<SfObjEntry> objs;
    std::string err;
    if (!parseSfHeaderAndMeta(fi, hdr, dataOff, meta, objTableOff, objs, err)) {
        std::fclose(fi);
        stats.firstError = err;
        ++stats.shadersError;
        return false;
    }

    int totalShaders = 0;
    for (const auto& o : objs) if (o.cid == 48) ++totalShaders;
    std::string label = baseName(outPath);

    // Pre-pass: convert only Shader objects (classID == 48) and keep their repacked bytes.
    // Non-shader payload (e.g. 580 MB of textures/meshes in sharedassets0.assets) is streamed directly!
    std::unordered_map<size_t, std::vector<uint8_t>> newObjBytes;
    int doneShaders = 0;
    for (size_t i = 0; i < objs.size(); ++i) {
        const auto& o = objs[i];
        if (o.cid != 48) continue;

        if (fseeko(fi, off_t(dataOff + uint64_t(o.bstart)), SEEK_SET) != 0) {
            stats.firstError = "seek failed in " + inPath;
            ++stats.shadersError;
            std::fclose(fi);
            return false;
        }
        std::vector<uint8_t> raw(o.bsz);
        if (o.bsz > 0 && std::fread(raw.data(), 1, o.bsz, fi) != o.bsz) {
            stats.firstError = "read shader failed in " + inPath;
            ++stats.shadersError;
            std::fclose(fi);
            return false;
        }

        std::vector<uint8_t> rep;
        bool changed = false;
        std::string shErr;
        if (!repackOneShader(raw, rep, changed, spvCache, stats, shErr)) {
            ++stats.shadersError;
            if (stats.firstError.empty()) {
                stats.firstError = label + "#" + std::to_string(o.pid) + ": " + shErr;
            }
        } else if (changed) {
            newObjBytes.emplace(i, std::move(rep));
        } else {
            ++stats.shadersSkipped;
        }
        ++doneShaders;
        if (opts.onProgress) {
            opts.onProgress(label, doneShaders, totalShaders, "converting");
        }
    }

    if (stats.shadersError > 0 && newObjBytes.empty() && totalShaders > 0) {
        std::fclose(fi);
        return false;
    }

    // Stream rebuilt SerializedFile v22 to a temp file and atomically rename into place.
    if (!mkdirP(parentDir(outPath))) {
        std::fclose(fi);
        stats.firstError = "mkdir failed for " + parentDir(outPath);
        return false;
    }
    std::string tmpPath = outPath + ".elindroid_tmp";
    FILE* fo = std::fopen(tmpPath.c_str(), "wb");
    if (!fo) {
        std::fclose(fi);
        stats.firstError = "cannot create " + tmpPath;
        return false;
    }

    std::vector<uint8_t> prefix(0x30 + meta.size());
    std::memcpy(prefix.data(), hdr, 0x30);
    std::memcpy(prefix.data() + 0x30, meta.data(), meta.size());
    if (prefix.size() > dataOff) {
        std::fclose(fi);
        std::fclose(fo);
        ::unlink(tmpPath.c_str());
        stats.firstError = "prefix exceeds dataOff in " + inPath;
        return false;
    }
    if (prefix.size() < dataOff) prefix.resize(size_t(dataOff), 0);
    if (std::fwrite(prefix.data(), 1, prefix.size(), fo) != prefix.size()) {
        std::fclose(fi);
        std::fclose(fo);
        ::unlink(tmpPath.c_str());
        stats.firstError = "write prefix failed";
        return false;
    }

    std::vector<uint8_t> copyBuf(1 << 20);
    uint64_t newDataPos = 0;
    uint8_t zeros[8] = {};
    bool writeOk = true;

    for (size_t i = 0; i < objs.size(); ++i) {
        const auto& o = objs[i];
        uint64_t pad = (8u - (newDataPos & 7u)) & 7u;
        if (pad > 0) {
            if (std::fwrite(zeros, 1, size_t(pad), fo) != size_t(pad)) { writeOk = false; break; }
            newDataPos += pad;
        }
        uint64_t newStart = newDataPos;
        uint32_t newSz = 0;

        auto repIt = newObjBytes.find(i);
        if (repIt != newObjBytes.end()) {
            const auto& payload = repIt->second;
            newSz = uint32_t(payload.size());
            if (newSz > 0 && std::fwrite(payload.data(), 1, newSz, fo) != newSz) { writeOk = false; break; }
            newDataPos += newSz;
        } else {
            newSz = o.bsz;
            if (newSz > 0) {
                if (fseeko(fi, off_t(dataOff + uint64_t(o.bstart)), SEEK_SET) != 0) { writeOk = false; break; }
                size_t rem = newSz;
                while (rem > 0) {
                    size_t chunk = std::min(rem, copyBuf.size());
                    if (std::fread(copyBuf.data(), 1, chunk, fi) != chunk) { writeOk = false; break; }
                    if (std::fwrite(copyBuf.data(), 1, chunk, fo) != chunk) { writeOk = false; break; }
                    rem -= chunk;
                }
                if (!writeOk) break;
                newDataPos += newSz;
            }
        }

        uint8_t* ent = prefix.data() + 0x30 + objTableOff + i * 24u;
        writeI64LE(ent + 0, o.pid);
        writeI64LE(ent + 8, int64_t(newStart));
        writeU32LE(ent + 16, newSz);
        writeU32LE(ent + 20, uint32_t(o.tidx));
    }

    std::fclose(fi);
    uint64_t totalSz = dataOff + newDataPos;
    if (writeOk) {
        writeU64BE(prefix.data() + 0x18, totalSz);
        if (fseeko(fo, 0, SEEK_SET) != 0 || std::fwrite(prefix.data(), 1, prefix.size(), fo) != prefix.size()) {
            writeOk = false;
        }
    }
    if (std::fflush(fo) != 0) writeOk = false;
    if (std::fclose(fo) != 0) writeOk = false;

    if (!writeOk) {
        ::unlink(tmpPath.c_str());
        stats.firstError = "write failed for " + outPath;
        return false;
    }
    if (::rename(tmpPath.c_str(), outPath.c_str()) != 0) {
        ::unlink(tmpPath.c_str());
        stats.firstError = "rename failed for " + outPath;
        return false;
    }

    stats.outSize = totalSz;
    return true;
}

} // namespace

bool convertAssetFile(
    const std::string& inPath,
    const std::string& outPath,
    ConvertStats& stats,
    const ConvertOptions& opts)
{
    SpvCache cache;
    return convertAssetFileWithCache(inPath, outPath, cache, stats, opts);
}

bool checkFileHasVulkanShaders(const std::string& assetPath) {
    FILE* fi = std::fopen(assetPath.c_str(), "rb");
    if (!fi) return false;

    uint8_t hdr[0x30] = {};
    uint64_t dataOff = 0;
    std::vector<uint8_t> meta;
    size_t objTableOff = 0;
    std::vector<SfObjEntry> objs;
    std::string err;
    if (!parseSfHeaderAndMeta(fi, hdr, dataOff, meta, objTableOff, objs, err)) {
        std::fclose(fi);
        return false;
    }

    bool foundAnyShader = false;
    bool hasPlat18 = false;
    for (const auto& o : objs) {
        if (o.cid != 48) continue;
        if (fseeko(fi, off_t(dataOff + uint64_t(o.bstart)), SEEK_SET) != 0) break;
        std::vector<uint8_t> raw(o.bsz);
        if (o.bsz > 0 && std::fread(raw.data(), 1, o.bsz, fi) != o.bsz) break;
        ParsedShader info;
        if (!readShaderSpans(raw.data(), raw.size(), info, err)) continue;
        if (info.platforms.empty()) continue;
        foundAnyShader = true;
        bool thisHas18 = false;
        for (uint32_t p : info.platforms) {
            if (p == 18u) { thisHas18 = true; break; }
        }
        if (!thisHas18) {
            hasPlat18 = false;
            break;
        }
        hasPlat18 = true;
    }
    std::fclose(fi);
    return foundAnyShader && hasPlat18;
}

bool convertGameDir(
    const std::string& gameDir,
    ConvertStats& totalStats,
    const ConvertOptions& opts,
    std::string* outError)
{
    totalStats = {};
    std::string dataDir = gameDir;
    if (!dataDir.empty() && dataDir.back() == '/') dataDir.pop_back();
    dataDir += "/Elin_Data";
    std::string backupDir = dataDir + "/.elindroid_orig_shaders";

    static const char* kRelFiles[4] = {
        "globalgamemanagers.assets",
        "Resources/unity_builtin_extra",
        "resources.assets",
        "sharedassets0.assets",
    };

    if (!mkdirP(backupDir)) {
        if (outError) *outError = "Cannot create backup directory " + backupDir;
        return false;
    }

    SpvCache spvCache;
    for (int i = 0; i < 4; ++i) {
        std::string rel = kRelFiles[i];
        std::string livePath = dataDir + "/" + rel;
        std::string bkpName = baseName(rel);
        std::string bkpPath = backupDir + "/" + bkpName;

        if (!fileExists(livePath) && !fileExists(bkpPath)) {
            if (outError) *outError = "Missing game file: " + livePath;
            return false;
        }

        // Preserve untouched PC originals before the first conversion.
        if (!fileExists(bkpPath)) {
            if (checkFileHasVulkanShaders(livePath)) {
                // Already converted externally; skip backup/reconvert unless original exists.
                if (opts.onProgress) opts.onProgress(bkpName, 1, 1, "already converted");
                continue;
            }
            if (opts.onProgress) opts.onProgress(bkpName, 0, 1, "backing up");
            std::string cpErr;
            if (!copyFileAtomic(livePath, bkpPath, cpErr)) {
                if (outError) *outError = cpErr;
                return false;
            }
        }

        ConvertStats fileStats;
        if (!convertAssetFileWithCache(bkpPath, livePath, spvCache, fileStats, opts)) {
            totalStats.shadersOk += fileStats.shadersOk;
            totalStats.shadersSkipped += fileStats.shadersSkipped;
            totalStats.shadersError += fileStats.shadersError;
            totalStats.dxbcCompiled += fileStats.dxbcCompiled;
            totalStats.dxbcCacheHits += fileStats.dxbcCacheHits;
            if (outError) {
                *outError = fileStats.firstError.empty()
                    ? ("Failed converting " + bkpName)
                    : fileStats.firstError;
            }
            return false;
        }

        totalStats.shadersOk += fileStats.shadersOk;
        totalStats.shadersSkipped += fileStats.shadersSkipped;
        totalStats.shadersError += fileStats.shadersError;
        totalStats.pairsBuilt += fileStats.pairsBuilt;
        totalStats.pairsTotal += fileStats.pairsTotal;
        totalStats.cappedPasses += fileStats.cappedPasses;
        totalStats.dxbcCompiled += fileStats.dxbcCompiled;
        totalStats.dxbcCacheHits += fileStats.dxbcCacheHits;
        totalStats.outSize += fileStats.outSize;
        if (totalStats.firstError.empty() && !fileStats.firstError.empty()) {
            totalStats.firstError = fileStats.firstError;
        }
        (void)getFileSize;
    }

    return totalStats.shadersError == 0;
}

} // namespace elin::shaderconv
