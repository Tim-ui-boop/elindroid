#include "shader_internal.h"
#include "elin_shaderconv.h"
#include "third_party/dxbc-spirv/util/util_md5.h"
#include "third_party/smolv/smolv.h"

#include <algorithm>
#include <array>
#include <cctype>
#include <cstring>
#include <map>
#include <set>
#include <string>
#include <unordered_map>
#include <unordered_set>
#include <utility>
#include <vector>

namespace elin::shaderconv {

namespace {

constexpr uint32_t kStageVS = 0x04000000u;
constexpr uint32_t kStageFS = 0x08000000u;
constexpr uint32_t kSet1Bit = 0x00010000u;

static inline uint32_t readU32LE(const uint8_t* p) {
    uint32_t v = 0;
    std::memcpy(&v, p, 4);
    return v;
}

static inline uint16_t readU16LE(const uint8_t* p) {
    uint16_t v = 0;
    std::memcpy(&v, p, 2);
    return v;
}

static inline void writeU32LE(uint8_t* p, uint32_t v) {
    std::memcpy(p, &v, 4);
}

static inline void appendEnc(std::vector<uint32_t>& out, uint16_t op, std::initializer_list<uint32_t> args) {
    out.push_back((uint32_t(args.size() + 1u) << 16) | uint32_t(op));
    for (uint32_t a : args) out.push_back(a);
}

static inline void appendWords(std::vector<uint32_t>& out, const uint32_t* data, size_t n) {
    out.insert(out.end(), data, data + n);
}

static std::string decodeSpvString(const uint32_t* words, size_t nWords) {
    if (nWords == 0) return {};
    std::string raw(nWords * 4, '\0');
    std::memcpy(raw.data(), words, nWords * 4);
    size_t z = raw.find('\0');
    if (z != std::string::npos) raw.resize(z);
    return raw;
}

static void appendSpvStringWords(std::vector<uint32_t>& out, uint16_t op, std::initializer_list<uint32_t> prefix, const std::string& str) {
    size_t strBytes = str.size() + 1u;
    size_t strWords = (strBytes + 3u) / 4u;
    uint32_t wc = uint32_t(1u + prefix.size() + strWords);
    out.push_back((wc << 16) | uint32_t(op));
    for (uint32_t a : prefix) out.push_back(a);
    size_t off = out.size();
    out.resize(off + strWords, 0u);
    std::memcpy(out.data() + off, str.data(), str.size());
}

static bool isAllDigits(const char* s) {
    if (!s || *s == '\0') return false;
    for (; *s; ++s) {
        if (*s < '0' || *s > '9') return false;
    }
    return true;
}

// Parse DXBC ISGN chunk and return ordered (reg, channel) pairs for non-SV_ inputs.
static std::vector<std::pair<uint32_t, uint32_t>> parseIsgnVs(const uint8_t* dxbc, size_t sz) {
    std::vector<std::pair<uint32_t, uint32_t>> res;
    if (!dxbc || sz < 32) return res;
    uint32_t total = readU32LE(dxbc + 24);
    uint32_t nch = readU32LE(dxbc + 28);
    if (total > sz || 32u + size_t(nch) * 4u > total) return res;

    const uint8_t* isgn = nullptr;
    uint32_t isgnSz = 0;
    for (uint32_t i = 0; i < nch; ++i) {
        uint32_t o = readU32LE(dxbc + 32 + i * 4);
        if (o + 8u > total) continue;
        if (std::memcmp(dxbc + o, "ISGN", 4) == 0) {
            uint32_t csz = readU32LE(dxbc + o + 4);
            if (o + 8u + csz <= total) {
                isgn = dxbc + o + 8;
                isgnSz = csz;
            }
            break;
        }
    }
    if (!isgn || isgnSz < 8) return res;

    uint32_t n = readU32LE(isgn);
    if (8u + size_t(n) * 24u > isgnSz) return res;

    for (uint32_t i = 0; i < n; ++i) {
        const uint8_t* e = isgn + 8 + i * 24;
        uint32_t noff = readU32LE(e + 0);
        uint32_t si = readU32LE(e + 4);
        uint32_t reg = readU32LE(e + 16);
        if (noff >= isgnSz) continue;
        const char* nm = reinterpret_cast<const char*>(isgn + noff);
        size_t maxLen = isgnSz - noff;
        size_t len = strnlen(nm, maxLen);
        std::string sem(nm, len);
        if (sem.rfind("SV_", 0) == 0) continue;

        int ch = -1;
        if (si == 0 && sem == "POSITION") ch = 0;
        else if (si == 0 && sem == "NORMAL") ch = 1;
        else if (si == 0 && sem == "TANGENT") ch = 2;
        else if (si == 0 && sem == "COLOR") ch = 3;
        else if (sem == "TEXCOORD" && si <= 3) ch = int(4 + si);
        if (ch >= 0) {
            res.emplace_back(reg, uint32_t(ch));
        }
    }
    std::sort(res.begin(), res.end(), [](const auto& a, const auto& b) { return a.first < b.first; });
    return res;
}

struct SpvBindings {
    std::vector<std::pair<uint32_t, uint32_t>> cbs;        // (varId, slot)
    std::vector<std::pair<uint32_t, uint32_t>> samplers;   // (varId, slot)
    std::vector<std::pair<uint32_t, uint32_t>> images;     // (varId, slot)
    std::vector<std::pair<uint32_t, uint32_t>> sbufs;      // (varId, slot)
    std::vector<std::pair<uint32_t, uint32_t>> vsInputLocs;// (origLoc, varId)
};

static SpvBindings readSpvBindings(const std::vector<uint8_t>& spv) {
    SpvBindings out;
    size_t nWords = spv.size() / 4;
    if (nWords < 5) return out;
    std::vector<uint32_t> w(nWords);
    std::memcpy(w.data(), spv.data(), nWords * 4);

    std::unordered_map<uint32_t, std::string> names;
    std::unordered_map<uint32_t, std::unordered_map<uint32_t, uint32_t>> decs;
    std::unordered_map<uint32_t, std::pair<uint32_t, uint32_t>> varSc; // id -> (ptrTy, sc)
    enum class TyKind : uint8_t { None, Img, Samp, Ptr };
    struct TyInfo {
        TyKind kind = TyKind::None;
        uint32_t sc = 0;
        uint32_t pointee = 0;
    };
    std::unordered_map<uint32_t, TyInfo> types;

    size_t p = 5;
    while (p < nWords) {
        uint32_t wc = w[p] >> 16;
        uint32_t op = w[p] & 0xFFFFu;
        if (wc == 0 || p + wc > nWords) break;
        const uint32_t* inst = &w[p];
        if (op == 5 && wc >= 3) { // OpName
            names[inst[1]] = decodeSpvString(inst + 2, wc - 2);
        } else if (op == 71 && wc >= 3) { // OpDecorate
            decs[inst[1]][inst[2]] = (wc > 3) ? inst[3] : 1u;
        } else if (op == 25 && wc >= 2) { // OpTypeImage
            types[inst[1]] = {TyKind::Img, 0, 0};
        } else if (op == 26 && wc >= 2) { // OpTypeSampler
            types[inst[1]] = {TyKind::Samp, 0, 0};
        } else if (op == 32 && wc >= 4) { // OpTypePointer
            types[inst[1]] = {TyKind::Ptr, inst[2], inst[3]};
        } else if (op == 59 && wc >= 4) { // OpVariable
            varSc[inst[2]] = {inst[1], inst[3]};
        }
        p += wc;
    }

    for (const auto& [vid, tySc] : varSc) {
        uint32_t ty = tySc.first;
        uint32_t sc = tySc.second;
        auto nmIt = names.find(vid);
        const std::string& nm = (nmIt != names.end()) ? nmIt->second : std::string();
        if (sc == 2 && nm.size() > 2 && nm[0] == 'c' && nm[1] == 'b' && isAllDigits(nm.c_str() + 2)) {
            out.cbs.emplace_back(vid, uint32_t(std::stoul(nm.substr(2))));
        } else if (sc == 12 && nm.size() > 1 && nm[0] == 't' && isAllDigits(nm.c_str() + 1)) {
            out.sbufs.emplace_back(vid, uint32_t(std::stoul(nm.substr(1))));
        } else if (sc == 0) { // UniformConstant
            auto ptIt = types.find(ty);
            if (ptIt != types.end() && ptIt->second.kind == TyKind::Ptr) {
                auto baseIt = types.find(ptIt->second.pointee);
                if (baseIt != types.end()) {
                    if (baseIt->second.kind == TyKind::Samp && nm.size() > 1 && nm[0] == 's' && isAllDigits(nm.c_str() + 1)) {
                        out.samplers.emplace_back(vid, uint32_t(std::stoul(nm.substr(1))));
                    } else if (baseIt->second.kind == TyKind::Img && nm.size() > 1 && nm[0] == 't' && isAllDigits(nm.c_str() + 1)) {
                        out.images.emplace_back(vid, uint32_t(std::stoul(nm.substr(1))));
                    }
                }
            }
        } else if (sc == 1) { // Input with Location, not BuiltIn
            auto dIt = decs.find(vid);
            if (dIt != decs.end() && dIt->second.count(30) && !dIt->second.count(11)) {
                out.vsInputLocs.emplace_back(dIt->second.at(30), vid);
            }
        }
    }

    auto bySecond = [](const auto& a, const auto& b) { return a.second < b.second; };
    std::sort(out.cbs.begin(), out.cbs.end(), bySecond);
    std::sort(out.samplers.begin(), out.samplers.end(), bySecond);
    std::sort(out.images.begin(), out.images.end(), bySecond);
    std::sort(out.sbufs.begin(), out.sbufs.end(), bySecond);
    std::sort(out.vsInputLocs.begin(), out.vsInputLocs.end(), [](const auto& a, const auto& b) { return a.first < b.first; });
    return out;
}

static std::vector<uint8_t> rewriteSpv(
    const std::vector<uint8_t>& spvBytes,
    const std::unordered_map<uint32_t, std::pair<uint32_t, uint32_t>>& setBindMap,
    bool isVs,
    const std::unordered_map<uint32_t, uint32_t>* vsLocRemap,
    bool flipY)
{
    size_t nWords = spvBytes.size() / 4;
    std::vector<uint32_t> w(nWords);
    std::memcpy(w.data(), spvBytes.data(), nWords * 4);
    if (nWords < 5) return spvBytes;

    uint32_t origBound = w[3];
    uint32_t nextBound = origBound;

    std::unordered_map<uint32_t, uint32_t> varSc;
    std::unordered_map<uint32_t, uint32_t> varTy;
    std::unordered_set<uint32_t> baseInstIds;
    uint32_t posVarId = 0;
    bool hasPosVar = false;
    bool hasSb = false;
    uint32_t typeInt = 0, typeUint = 0, typeFloat = 0;
    bool hasTypeInt = false, hasTypeUint = false, hasTypeFloat = false;
    uint32_t constInt0 = 0, constUint1 = 0;
    bool hasConstInt0 = false, hasConstUint1 = false;

    enum class RKind : uint8_t { None, Img, Ptr };
    struct RType { RKind kind = RKind::None; uint32_t sc = 0; uint32_t pointee = 0; };
    std::unordered_map<uint32_t, RType> typesRaw;

    size_t p = 5;
    while (p < nWords) {
        uint32_t wc = w[p] >> 16;
        uint32_t op = w[p] & 0xFFFFu;
        if (wc == 0 || p + wc > nWords) break;
        const uint32_t* inst = &w[p];
        if (op == 21 && wc >= 4) {
            if (inst[2] == 32 && inst[3] == 1) { typeInt = inst[1]; hasTypeInt = true; }
            else if (inst[2] == 32 && inst[3] == 0) { typeUint = inst[1]; hasTypeUint = true; }
        } else if (op == 22 && wc >= 3 && inst[2] == 32) {
            typeFloat = inst[1]; hasTypeFloat = true;
        } else if (op == 25 && wc >= 2) {
            typesRaw[inst[1]] = {RKind::Img, 0, 0};
        } else if (op == 32 && wc >= 4) {
            typesRaw[inst[1]] = {RKind::Ptr, inst[2], inst[3]};
            if (inst[2] == 12) hasSb = true;
        } else if (op == 43 && wc >= 4) {
            if (hasTypeInt && inst[1] == typeInt && inst[3] == 0) { constInt0 = inst[2]; hasConstInt0 = true; }
            else if (hasTypeUint && inst[1] == typeUint && inst[3] == 1) { constUint1 = inst[2]; hasConstUint1 = true; }
        } else if (op == 59 && wc >= 4) {
            varTy[inst[2]] = inst[1];
            varSc[inst[2]] = inst[3];
            if (inst[3] == 12) hasSb = true;
        } else if (op == 71 && wc >= 4) {
            if (inst[2] == 11 && inst[3] == 4425) baseInstIds.insert(inst[1]);
            else if (inst[2] == 11 && inst[3] == 0) { posVarId = inst[1]; hasPosVar = true; }
        }
        p += wc;
    }

    bool needIntType = !baseInstIds.empty() && !hasTypeInt;
    bool needInt0 = !baseInstIds.empty() && !hasConstInt0;
    bool needFlip = isVs && flipY && hasPosVar;

    if (needIntType) typeInt = nextBound++;
    if (needInt0) constInt0 = nextBound++;

    uint32_t ptrOutFloat = 0;
    bool hasPtrOutFloat = false;
    if (needFlip) {
        if (!hasTypeUint) typeUint = nextBound++;
        if (!hasConstUint1) constUint1 = nextBound++;
        if (!hasTypeFloat) typeFloat = nextBound++;
        for (const auto& [tid, rt] : typesRaw) {
            if (rt.kind == RKind::Ptr && rt.sc == 3 && rt.pointee == typeFloat) {
                ptrOutFloat = tid;
                hasPtrOutFloat = true;
                break;
            }
        }
        if (!hasPtrOutFloat) ptrOutFloat = nextBound++;
    }

    std::unordered_map<uint32_t, uint32_t> biLoadMap;
    if (!baseInstIds.empty()) {
        p = 5;
        while (p < nWords) {
            uint32_t wc = w[p] >> 16;
            uint32_t op = w[p] & 0xFFFFu;
            if (wc == 0 || p + wc > nWords) break;
            if (op == 61 && wc >= 4 && baseInstIds.count(w[p + 3])) {
                biLoadMap[w[p + 2]] = constInt0;
            }
            p += wc;
        }
    }

    bool hasExtSb = false;
    p = 5;
    while (p < nWords) {
        uint32_t wc = w[p] >> 16;
        uint32_t op = w[p] & 0xFFFFu;
        if (wc == 0 || p + wc > nWords) break;
        if (op == 10 && wc >= 2) {
            if (decodeSpvString(&w[p + 1], wc - 1) == "SPV_KHR_storage_buffer_storage_class") {
                hasExtSb = true;
            }
        }
        p += wc;
    }

    // Build guaranteed-unique resource OpNames (map ordered so output is deterministic)
    std::map<uint32_t, std::string> resOpNames;
    const char* stageTag = isVs ? "vs" : "fs";
    for (const auto& [vid, sb] : setBindMap) {
        char buf[64];
        std::snprintf(buf, sizeof(buf), "el_%s_s%u_b%u", stageTag, sb.first, sb.second);
        resOpNames[vid] = buf;
        auto vtIt = varTy.find(vid);
        auto scIt = varSc.find(vid);
        if (vtIt != varTy.end() && scIt != varSc.end() && (scIt->second == 2 || scIt->second == 12)) {
            auto ptIt = typesRaw.find(vtIt->second);
            if (ptIt != typesRaw.end() && ptIt->second.kind == RKind::Ptr) {
                uint32_t stId = ptIt->second.pointee;
                if (!resOpNames.count(stId)) {
                    std::snprintf(buf, sizeof(buf), "el_%s_s%u_b%u_t", stageTag, sb.first, sb.second);
                    resOpNames[stId] = buf;
                }
            }
        }
    }

    std::vector<uint32_t> out;
    out.reserve(nWords + 64);
    out.push_back(w[0]);
    out.push_back(0x00010000u); // SPIR-V 1.0
    out.push_back(w[2]);
    out.push_back(nextBound);
    out.push_back(w[4]);

    std::unordered_set<uint32_t> emittedSb;
    std::unordered_set<uint32_t> emittedLoc;
    bool insertedConsts = false;
    bool addedSpvSb = false;
    bool emittedResNames = false;

    auto isDropCap = [&](uint32_t cap) -> bool {
        if (cap == 5347 || cap == 5345 || cap == 4467 || cap == 4465 || cap == 5379) return true;
        if (!baseInstIds.empty() && cap == 4427) return true;
        return false;
    };

    p = 5;
    while (p < nWords) {
        uint32_t wc = w[p] >> 16;
        uint32_t op = w[p] & 0xFFFFu;
        if (wc == 0 || p + wc > nWords) break;
        const uint32_t* inst = &w[p];
        p += wc;

        if (op == 17 && wc >= 2 && isDropCap(inst[1])) continue;
        if (op == 10 && wc >= 2) {
            std::string ext = decodeSpvString(inst + 1, wc - 1);
            if (ext == "SPV_EXT_descriptor_indexing" ||
                ext == "SPV_KHR_physical_storage_buffer" ||
                ext == "SPV_KHR_vulkan_memory_model" ||
                ext == "SPV_KHR_shader_draw_parameters" ||
                ext == "SPV_EXT_demote_to_helper_invocation") {
                continue;
            }
        }
        if (hasSb && !hasExtSb && !addedSpvSb && (op == 11 || op == 14)) {
            appendSpvStringWords(out, 10, {}, "SPV_KHR_storage_buffer_storage_class");
            addedSpvSb = true;
        }
        if (op == 14) {
            appendEnc(out, 14, {0u, 1u}); // Logical GLSL450
            continue;
        }
        if (op == 16 && wc >= 3 && (inst[2] == 4462 || inst[2] == 4460)) continue;
        if (op == 5380) { // OpDemoteToHelperInvocation -> OpKill (+ dead OpLabel)
            uint32_t nextOp = (p < nWords) ? (w[p] & 0xFFFFu) : 0u;
            out.push_back((1u << 16) | 252u);
            if (nextOp != 248u && nextOp != 56u) {
                uint32_t lbl = nextBound++;
                appendEnc(out, 248, {lbl});
            }
            continue;
        }
        if (op == 15 && wc >= 4) { // OpEntryPoint: filter interface to Input/Output, drop BaseInstance
            uint32_t k = 3;
            while (k < wc) {
                uint32_t word = inst[k++];
                if ((word & 0xFFu) == 0 || ((word >> 8) & 0xFFu) == 0 ||
                    ((word >> 16) & 0xFFu) == 0 || ((word >> 24) & 0xFFu) == 0) {
                    break;
                }
            }
            std::vector<uint32_t> entry;
            entry.reserve(wc);
            entry.push_back(0);
            for (uint32_t j = 1; j < k; ++j) entry.push_back(inst[j]);
            for (uint32_t j = k; j < wc; ++j) {
                uint32_t x = inst[j];
                auto scIt = varSc.find(x);
                if (scIt != varSc.end() && (scIt->second == 1 || scIt->second == 3) && !baseInstIds.count(x)) {
                    entry.push_back(x);
                }
            }
            entry[0] = (uint32_t(entry.size()) << 16) | 15u;
            appendWords(out, entry.data(), entry.size());
            continue;
        }
        if (op == 6) continue; // Strip all OpMemberName
        if (op == 5 && wc >= 3) {
            if (decodeSpvString(inst + 2, wc - 2) != "main") continue;
        }
        if (!emittedResNames && !resOpNames.empty() &&
            (op == 71 || op == 72 || op == 20 || op == 21 || op == 22 || op == 23 ||
             op == 25 || op == 27 || op == 28 || op == 30 || op == 32 || op == 59)) {
            for (const auto& [rvid, rname] : resOpNames) {
                appendSpvStringWords(out, 5, {rvid}, rname);
            }
            emittedResNames = true;
        }
        if (op == 71 && wc >= 3) {
            uint32_t tgt = inst[1];
            uint32_t dec = inst[2];
            if (baseInstIds.count(tgt)) continue;
            if (dec == 24) {
                auto scIt = varSc.find(tgt);
                uint32_t sc = (scIt != varSc.end()) ? scIt->second : 0xFFFFFFFFu;
                if (sc != 12 && sc != 2) continue;
            }
            if ((dec == 33 || dec == 34) && setBindMap.count(tgt)) {
                if (!emittedSb.count(tgt)) {
                    const auto& sb = setBindMap.at(tgt);
                    appendEnc(out, 71, {tgt, 34u, sb.first});
                    appendEnc(out, 71, {tgt, 33u, sb.second});
                    emittedSb.insert(tgt);
                }
                continue;
            }
            if (isVs && vsLocRemap && dec == 30 && vsLocRemap->count(tgt)) {
                if (!emittedLoc.count(tgt)) {
                    appendEnc(out, 71, {tgt, 30u, vsLocRemap->at(tgt)});
                    emittedLoc.insert(tgt);
                }
                continue;
            }
        }
        if (op == 59 && wc >= 3 && baseInstIds.count(inst[2])) continue;
        if (op == 61 && wc >= 4 && baseInstIds.count(inst[3])) continue;

        if (!insertedConsts && op == 54) {
            if (needIntType && typeInt >= origBound) appendEnc(out, 21, {typeInt, 32u, 1u});
            if (needFlip) {
                if (typeUint >= origBound) appendEnc(out, 21, {typeUint, 32u, 0u});
                if (typeFloat >= origBound) appendEnc(out, 22, {typeFloat, 32u});
                if (ptrOutFloat >= origBound) appendEnc(out, 32, {ptrOutFloat, 3u, typeFloat});
            }
            if (needInt0 && constInt0 >= origBound) appendEnc(out, 43, {typeInt, constInt0, 0u});
            if (needFlip && constUint1 >= origBound) appendEnc(out, 43, {typeUint, constUint1, 1u});
            insertedConsts = true;
        }

        if (needFlip && op == 253) { // OpReturn: negate gl_Position.y
            uint32_t ac1 = nextBound++;
            uint32_t ld = nextBound++;
            uint32_t neg = nextBound++;
            appendEnc(out, 65, {ptrOutFloat, ac1, posVarId, constUint1});
            appendEnc(out, 61, {typeFloat, ld, ac1});
            appendEnc(out, 127, {typeFloat, neg, ld});
            appendEnc(out, 62, {ac1, neg});
            appendWords(out, inst, wc);
            continue;
        }

        if (!biLoadMap.empty() &&
            op != 43 && op != 44 && op != 17 && op != 16 && op != 14 &&
            op != 11 && op != 10 && op != 5 && op != 6 && op != 71 && op != 72) {
            uint32_t start = (op != 62 && op != 248) ? 3u : 1u;
            size_t base = out.size();
            appendWords(out, inst, wc);
            for (uint32_t k = start; k < wc; ++k) {
                auto it = biLoadMap.find(out[base + k]);
                if (it != biLoadMap.end()) out[base + k] = it->second;
            }
        } else {
            appendWords(out, inst, wc);
        }
    }

    out[3] = nextBound;
    std::vector<uint8_t> res(out.size() * 4);
    std::memcpy(res.data(), out.data(), res.size());
    return res;
}

struct IoSig {
    uint32_t vid = 0;
    uint32_t elemOp = 0;
    uint32_t width = 0;
};

static std::map<std::pair<uint32_t, uint32_t>, IoSig> spvIoSigs(const std::vector<uint8_t>& spv, uint32_t targetSc) {
    std::map<std::pair<uint32_t, uint32_t>, IoSig> out;
    size_t nWords = spv.size() / 4;
    if (nWords < 5) return out;
    std::vector<uint32_t> w(nWords);
    std::memcpy(w.data(), spv.data(), nWords * 4);

    std::unordered_map<uint32_t, std::unordered_map<uint32_t, uint32_t>> decs;
    std::unordered_map<uint32_t, std::vector<uint32_t>> typeArgs;
    std::unordered_map<uint32_t, uint32_t> typeOps;
    std::unordered_map<uint32_t, std::pair<uint32_t, uint32_t>> vars;

    size_t p = 5;
    while (p < nWords) {
        uint32_t wc = w[p] >> 16;
        uint32_t op = w[p] & 0xFFFFu;
        if (wc == 0 || p + wc > nWords) break;
        if (op == 71 && wc >= 3) {
            decs[w[p + 1]][w[p + 2]] = (wc > 3) ? w[p + 3] : 1u;
        } else if (op == 21 || op == 22 || op == 23 || op == 32) {
            typeOps[w[p + 1]] = op;
            typeArgs[w[p + 1]].assign(w.data() + p + 2, w.data() + p + wc);
        } else if (op == 59 && wc >= 4) {
            vars[w[p + 2]] = {w[p + 1], w[p + 3]};
        }
        p += wc;
    }

    for (const auto& [vid, ptSc] : vars) {
        if (ptSc.second != targetSc) continue;
        auto dIt = decs.find(vid);
        if (dIt == decs.end() || dIt->second.count(11) || !dIt->second.count(30)) continue;
        uint32_t loc = dIt->second.at(30);
        uint32_t comp = dIt->second.count(31) ? dIt->second.at(31) : 0u;
        auto ptOpIt = typeOps.find(ptSc.first);
        if (ptOpIt == typeOps.end() || ptOpIt->second != 32) continue;
        const auto& ptArgs = typeArgs[ptSc.first];
        if (ptArgs.size() < 2) continue;
        auto tyOpIt = typeOps.find(ptArgs[1]);
        if (tyOpIt == typeOps.end()) continue;
        if (tyOpIt->second == 23) {
            const auto& vArgs = typeArgs[ptArgs[1]];
            if (vArgs.size() < 2) continue;
            auto eOpIt = typeOps.find(vArgs[0]);
            if (eOpIt != typeOps.end()) {
                out[{loc, comp}] = {vid, eOpIt->second, vArgs[1]};
            }
        } else {
            out[{loc, comp}] = {vid, tyOpIt->second, 1u};
        }
    }
    return out;
}

static std::vector<uint8_t> widenFsInputsToMatchVs(const std::vector<uint8_t>& fsSpv, const std::vector<uint8_t>& vsSpv) {
    auto vo = spvIoSigs(vsSpv, 3);
    auto fi = spvIoSigs(fsSpv, 1);

    struct NeedInfo { uint32_t elemOp; uint32_t fw; uint32_t vw; };
    std::unordered_map<uint32_t, NeedInfo> need;
    for (const auto& [lc, fsig] : fi) {
        auto vIt = vo.find(lc);
        if (vIt == vo.end()) continue;
        const auto& vsig = vIt->second;
        if (fsig.elemOp == vsig.elemOp && fsig.width < vsig.width && vsig.width >= 2 && vsig.width <= 4) {
            need[fsig.vid] = {fsig.elemOp, fsig.width, vsig.width};
        }
    }
    if (need.empty()) return fsSpv;

    size_t nWords = fsSpv.size() / 4;
    std::vector<uint32_t> w(nWords);
    std::memcpy(w.data(), fsSpv.data(), nWords * 4);
    uint32_t nextBound = w[3];

    struct TEntry { uint32_t op = 0; std::vector<uint32_t> args; };
    std::unordered_map<uint32_t, TEntry> types;
    uint32_t typeUint = 0, constUint0 = 0;
    bool hasTypeUint = false, hasConstUint0 = false;
    std::map<std::pair<uint32_t, uint32_t>, uint32_t> vecTy;
    std::unordered_map<uint32_t, uint32_t> ptrInTy;
    std::unordered_map<uint32_t, std::pair<uint32_t, uint32_t>> varInfo;

    size_t p = 5;
    while (p < nWords) {
        uint32_t wc = w[p] >> 16;
        uint32_t op = w[p] & 0xFFFFu;
        if (wc == 0 || p + wc > nWords) break;
        const uint32_t* inst = &w[p];
        if (op == 21 && wc >= 4) {
            if (inst[2] == 32 && inst[3] == 0) { typeUint = inst[1]; hasTypeUint = true; }
            types[inst[1]] = {op, std::vector<uint32_t>(inst + 2, inst + wc)};
        } else if (op == 22 && wc >= 3) {
            types[inst[1]] = {op, std::vector<uint32_t>(inst + 2, inst + wc)};
        } else if (op == 23 && wc >= 4) {
            vecTy[{inst[2], inst[3]}] = inst[1];
            types[inst[1]] = {op, std::vector<uint32_t>(inst + 2, inst + wc)};
        } else if (op == 32 && wc >= 4) {
            if (inst[2] == 1) ptrInTy[inst[3]] = inst[1];
            types[inst[1]] = {op, std::vector<uint32_t>(inst + 2, inst + wc)};
        } else if (op == 43 && wc >= 4 && hasTypeUint && inst[1] == typeUint && inst[3] == 0) {
            constUint0 = inst[2]; hasConstUint0 = true;
        } else if (op == 59 && wc >= 4) {
            varInfo[inst[2]] = {inst[1], inst[3]};
        }
        p += wc;
    }

    struct Pending {
        uint32_t resultId;
        std::vector<uint32_t> deps;
        std::vector<uint32_t> inst;
    };
    std::vector<Pending> pendingItems;
    std::unordered_set<uint32_t> earlyIds;

    struct RemapEntry {
        uint32_t origVal;
        uint32_t origPt;
        uint32_t newVec;
        uint32_t newPt;
        uint32_t fw;
    };
    std::unordered_map<uint32_t, RemapEntry> remap;
    bool needScalarAc = false;

    for (const auto& [fvid, ni] : need) {
        uint32_t origPt = varInfo[fvid].first;
        uint32_t origVal = types[origPt].args[1];
        uint32_t elemTy = (types[origVal].op == 23) ? types[origVal].args[0] : origVal;
        if (types[origVal].op != 23) needScalarAc = true;

        auto vKey = std::make_pair(elemTy, ni.vw);
        if (!vecTy.count(vKey)) {
            uint32_t vidT = nextBound++;
            vecTy[vKey] = vidT;
            std::vector<uint32_t> tinst;
            appendEnc(tinst, 23, {vidT, elemTy, ni.vw});
            pendingItems.push_back({vidT, {elemTy}, std::move(tinst)});
        }
        uint32_t newVec = vecTy[vKey];
        if (!ptrInTy.count(newVec)) {
            uint32_t pidT = nextBound++;
            ptrInTy[newVec] = pidT;
            std::vector<uint32_t> tinst;
            appendEnc(tinst, 32, {pidT, 1u, newVec});
            pendingItems.push_back({pidT, {newVec}, std::move(tinst)});
        }
        uint32_t newPt = ptrInTy[newVec];
        earlyIds.insert(newVec);
        earlyIds.insert(newPt);
        remap[fvid] = {origVal, origPt, newVec, newPt, ni.fw};
    }

    if (needScalarAc) {
        if (!hasTypeUint) {
            typeUint = nextBound++;
            hasTypeUint = true;
            std::vector<uint32_t> tinst;
            appendEnc(tinst, 21, {typeUint, 32u, 0u});
            pendingItems.push_back({typeUint, {}, std::move(tinst)});
        }
        if (!hasConstUint0) {
            constUint0 = nextBound++;
            hasConstUint0 = true;
            std::vector<uint32_t> cinst;
            appendEnc(cinst, 43, {typeUint, constUint0, 0u});
            pendingItems.push_back({constUint0, {typeUint}, std::move(cinst)});
        }
    }

    // Hoist any existing type/ptr in earlyIds so it appears before the widened OpVariable.
    std::unordered_set<uint32_t> skipOrigTypeIds;
    p = 5;
    while (p < nWords) {
        uint32_t wc = w[p] >> 16;
        uint32_t op = w[p] & 0xFFFFu;
        if (wc == 0 || p + wc > nWords) break;
        const uint32_t* inst = &w[p];
        p += wc;
        if ((op == 21 || op == 22 || op == 23 || op == 32) && earlyIds.count(inst[1])) {
            std::vector<uint32_t> deps;
            if (op == 23 && wc >= 3) deps.push_back(inst[2]);
            else if (op == 32 && wc >= 4) deps.push_back(inst[3]);
            pendingItems.push_back({inst[1], std::move(deps), std::vector<uint32_t>(inst, inst + wc)});
            skipOrigTypeIds.insert(inst[1]);
        }
    }

    std::unordered_set<uint32_t> definedIds;
    std::vector<uint32_t> out(w.begin(), w.begin() + 5);
    out.reserve(nWords + 64);

    auto flushReady = [&]() {
        bool progressed = true;
        while (progressed) {
            progressed = false;
            std::vector<Pending> nxt;
            for (auto& item : pendingItems) {
                bool ready = true;
                for (uint32_t d : item.deps) {
                    if (!definedIds.count(d)) { ready = false; break; }
                }
                if (ready) {
                    appendWords(out, item.inst.data(), item.inst.size());
                    definedIds.insert(item.resultId);
                    progressed = true;
                } else {
                    nxt.push_back(std::move(item));
                }
            }
            pendingItems = std::move(nxt);
        }
    };

    p = 5;
    while (p < nWords) {
        uint32_t wc = w[p] >> 16;
        uint32_t op = w[p] & 0xFFFFu;
        if (wc == 0 || p + wc > nWords) break;
        const uint32_t* inst = &w[p];
        p += wc;

        if ((op == 21 || op == 22 || op == 23 || op == 32) && skipOrigTypeIds.count(inst[1])) continue;
        if (op == 59 && wc >= 4 && remap.count(inst[2])) {
            flushReady();
            std::vector<uint32_t> vinst(inst, inst + wc);
            vinst[1] = remap[inst[2]].newPt;
            appendWords(out, vinst.data(), vinst.size());
            definedIds.insert(inst[2]);
            continue;
        }
        if (op == 54) flushReady();
        if (op == 61 && wc >= 4 && remap.count(inst[3])) {
            const auto& r = remap[inst[3]];
            if (r.fw == 1) {
                uint32_t ac = nextBound++;
                appendEnc(out, 65, {r.origPt, ac, inst[3], constUint0});
                std::vector<uint32_t> ld(inst, inst + wc);
                ld[1] = r.origVal;
                ld[3] = ac;
                appendWords(out, ld.data(), ld.size());
            } else {
                uint32_t tmp = nextBound++;
                std::vector<uint32_t> ld(inst, inst + wc);
                ld[1] = r.newVec;
                ld[2] = tmp;
                appendWords(out, ld.data(), ld.size());
                std::vector<uint32_t> shuf;
                shuf.reserve(5 + r.fw);
                shuf.push_back((uint32_t(5u + r.fw) << 16) | 79u); // OpVectorShuffle
                shuf.push_back(r.origVal);
                shuf.push_back(inst[2]);
                shuf.push_back(tmp);
                shuf.push_back(tmp);
                for (uint32_t k = 0; k < r.fw; ++k) shuf.push_back(k);
                appendWords(out, shuf.data(), shuf.size());
            }
            definedIds.insert(inst[2]);
            continue;
        }

        appendWords(out, inst, wc);
        if ((op >= 20 && op <= 33) || op == 41 || op == 42 || op == 43 || op == 44 || op == 46) {
            uint32_t rid = (op == 41 || op == 42 || op == 43 || op == 44 || op == 46) ? inst[2] : inst[1];
            definedIds.insert(rid);
            flushReady();
        } else if (op == 59 && wc >= 3) {
            definedIds.insert(inst[2]);
        }
    }

    out[3] = nextBound;
    std::vector<uint8_t> res(out.size() * 4);
    std::memcpy(res.data(), out.data(), res.size());
    return res;
}

static std::vector<uint8_t> serializeParamBlock(
    const uint8_t hdrRest[16],
    const std::vector<PbCbuf>& cbufs,
    const std::vector<PbBind>& binds)
{
    ByteWriter bw;
    bw.writeU32(202012090u);
    bw.writeU32(uint32_t(cbufs.size() + 1u));
    bw.writeRaw(hdrRest, 16);
    for (const auto& cb : cbufs) {
        bw.writeStr(cb.name);
        bw.writeU32(cb.size);
        bw.writeU32(uint32_t(cb.vars.size()));
        for (const auto& v : cb.vars) {
            bw.writeStr(v.name);
            bw.writeRaw(v.meta, 24);
        }
        bw.writeU32(uint32_t(cb.structs.size()));
        for (const auto& st : cb.structs) {
            bw.writeStr(st.name);
            bw.writeRaw(st.hdr, 16);
            for (const auto& m : st.members) {
                bw.writeStr(m.name);
                bw.writeRaw(m.meta, 24);
            }
        }
    }
    bw.writeU32(uint32_t(binds.size()));
    for (const auto& b : binds) {
        bw.writeStr(b.name);
        if (b.type == 0) {
            bw.writeRaw(b.raw, 16);
        } else {
            bw.writeRaw(b.raw, 12);
        }
    }
    return bw.buf;
}

static PbVar makePbVar(const std::string& name, uint32_t type, uint32_t rows, uint32_t cols, uint32_t isMatrix, uint32_t arraySz, uint32_t offset) {
    PbVar v;
    v.name = name;
    writeU32LE(v.meta + 0, type);
    writeU32LE(v.meta + 4, rows);
    writeU32LE(v.meta + 8, cols);
    writeU32LE(v.meta + 12, isMatrix);
    writeU32LE(v.meta + 16, arraySz);
    writeU32LE(v.meta + 20, offset);
    return v;
}

static uint32_t pbVarOffset(const PbVar& v) {
    return readU32LE(v.meta + 20);
}

static void sortVarsByOffsetDesc(std::vector<PbVar>& vars) {
    std::stable_sort(vars.begin(), vars.end(), [](const PbVar& a, const PbVar& b) {
        return pbVarOffset(a) > pbVarOffset(b);
    });
}

static std::string lookupName(const std::unordered_map<int32_t, std::string>& nameByIdx, int32_t ni, const char* pfx, int32_t idx) {
    auto it = nameByIdx.find(ni);
    if (it != nameByIdx.end()) return it->second;
    char buf[32];
    std::snprintf(buf, sizeof(buf), "%s%d", pfx, idx);
    return buf;
}

static uint32_t unityDimToVkFlags(int8_t dim, uint8_t multisampled) {
    uint32_t f = 4u;
    switch (dim) {
        case 1: f = 2u; break;
        case 2: f = 4u; break;
        case 3: f = 6u; break;
        case 4: f = 8u; break;
        case 5: f = 10u; break;
        case 6: f = 12u; break;
        default: f = 4u; break;
    }
    if (multisampled) f |= 1u;
    return f;
}

} // namespace

bool buildPairAndParam(
    const SpvPairInput& in,
    std::vector<uint8_t>& outSubprogBlk,
    std::vector<uint8_t>& outPbBytes,
    std::string& outErr)
{
    outSubprogBlk.clear();
    outPbBytes.clear();
    outErr.clear();

    std::unordered_map<int32_t, std::string> nameByIdx;
    nameByIdx.reserve(in.nameIndices.size());
    for (const auto& [nm, idx] : in.nameIndices) {
        nameByIdx[idx] = nm;
    }

    SpvBindings vi = readSpvBindings(in.vsSpvRaw);
    SpvBindings fi = readSpvBindings(in.fsSpvRaw);

    uint32_t nextS0 = 0;
    uint32_t nextS1 = 0;
    std::unordered_map<uint32_t, std::pair<uint32_t, uint32_t>> vsMap;
    std::unordered_map<uint32_t, std::pair<uint32_t, uint32_t>> fsMap;
    std::vector<PbCbuf> newCbufs;
    std::vector<PbBind> newBinds;

    auto addStageResources = [&](
        const SpvBindings& info,
        const ParamBlock& pb,
        uint32_t stageBit,
        std::unordered_map<uint32_t, std::pair<uint32_t, uint32_t>>& targetMap,
        const ProgParams& passParams)
    {
        std::unordered_map<uint32_t, std::pair<std::string, PbBind>> pbCbBySlot;
        std::unordered_map<uint32_t, std::pair<std::string, PbBind>> pbTexBySlot;
        std::unordered_map<std::string, const PbCbuf*> cbufByName;
        for (const auto& c : pb.cbufs) cbufByName[c.name] = &c;

        for (const auto& b : pb.binds) {
            if (b.type == 1) {
                pbCbBySlot[b.raw[1]] = {b.name, b};
            } else if (b.type == 0) {
                pbTexBySlot[b.raw[1]] = {b.name, b};
            } else if (b.type == 2) {
                pbTexBySlot[b.raw[1]] = {b.name, b};
            }
        }

        // Fill CB/BUF slots from passParams when pb.binds omitted them.
        for (const auto& bb : passParams.cbbs) {
            uint32_t slot = uint32_t(bb.index);
            auto nmIt = nameByIdx.find(bb.nameIndex);
            if (!pbCbBySlot.count(slot) && nmIt != nameByIdx.end()) {
                PbBind syn;
                syn.name = nmIt->second;
                syn.type = 1;
                syn.raw[0] = 1; syn.raw[1] = slot; syn.raw[2] = 0;
                pbCbBySlot[slot] = {nmIt->second, syn};
            }
        }
        for (const auto& bb : passParams.bufs) {
            uint32_t slot = uint32_t(bb.index);
            auto nmIt = nameByIdx.find(bb.nameIndex);
            if (!pbTexBySlot.count(slot) && nmIt != nameByIdx.end()) {
                PbBind syn;
                syn.name = nmIt->second;
                syn.type = 2;
                syn.raw[0] = 2; syn.raw[1] = slot; syn.raw[2] = 0;
                pbTexBySlot[slot] = {nmIt->second, syn};
            }
        }
        if (pbCbBySlot.empty()) {
            for (uint32_t ci = 0; ci < pb.cbufs.size(); ++ci) {
                PbBind syn;
                syn.name = pb.cbufs[ci].name;
                syn.type = 1;
                syn.raw[0] = 1; syn.raw[1] = ci; syn.raw[2] = 0;
                pbCbBySlot[ci] = {pb.cbufs[ci].name, syn};
            }
        } else if (!pbCbBySlot.count(0) && cbufByName.count("$Globals")) {
            PbBind syn;
            syn.name = "$Globals";
            syn.type = 1;
            syn.raw[0] = 1; syn.raw[1] = 0; syn.raw[2] = 0;
            pbCbBySlot[0] = {"$Globals", syn};
        }

        std::unordered_map<std::string, const CbParam*> paramsCbByName;
        for (const auto& c : passParams.cbs) {
            auto nmIt = nameByIdx.find(c.nameIndex);
            if (nmIt != nameByIdx.end()) paramsCbByName[nmIt->second] = &c;
        }

        auto fillCbMembers = [&](const std::string& origName, const PbCbuf& cinfo) -> PbCbuf {
            PbCbuf outCb;
            outCb.name = origName;
            outCb.size = cinfo.size;
            outCb.vars = cinfo.vars;
            outCb.structs = cinfo.structs;

            auto pIt = paramsCbByName.find(origName);
            if (pIt == paramsCbByName.end()) return outCb;
            const CbParam& pc = *pIt->second;

            std::unordered_set<std::string> seen;
            seen.reserve(outCb.vars.size() + pc.vecs.size() + pc.mats.size());
            for (const auto& v : outCb.vars) seen.insert(v.name);

            for (const auto& vp : pc.vecs) {
                std::string vnm = lookupName(nameByIdx, vp.nameIndex, "_v", vp.index);
                if (seen.count(vnm)) continue;
                uint32_t cols = (vp.dim > 1) ? uint32_t(vp.dim) : 1u;
                outCb.vars.push_back(makePbVar(vnm, uint32_t(uint8_t(vp.type)), 1u, cols, 0u, vp.arraySize ? uint32_t(vp.arraySize) : 0u, uint32_t(vp.index)));
                seen.insert(vnm);
            }
            for (const auto& mp : pc.mats) {
                std::string vnm = lookupName(nameByIdx, mp.nameIndex, "_m", mp.index);
                if (seen.count(vnm)) continue;
                uint32_t rows = (mp.rowCount > 1) ? uint32_t(mp.rowCount) : 1u;
                outCb.vars.push_back(makePbVar(vnm, uint32_t(uint8_t(mp.type)), rows, 4u, 1u, mp.arraySize ? uint32_t(mp.arraySize) : 0u, uint32_t(mp.index)));
                seen.insert(vnm);
            }
            sortVarsByOffsetDesc(outCb.vars);
            if (pc.size > 0 && uint32_t(pc.size) > outCb.size) outCb.size = uint32_t(pc.size);
            return outCb;
        };

        std::unordered_map<std::string, size_t> cbufIdxByName;
        for (size_t i = 0; i < newCbufs.size(); ++i) cbufIdxByName[newCbufs[i].name] = i;

        struct BindRef { size_t pos; uint32_t bindIdx; uint32_t stages; };
        std::unordered_map<std::string, BindRef> bindIdxByCbName;
        for (size_t i = 0; i < newBinds.size(); ++i) {
            if (newBinds[i].type == 1) {
                bindIdxByCbName[newBinds[i].name] = {i, newBinds[i].raw[1] & 0xFFFFu, newBinds[i].raw[1] & 0xFF000000u};
            }
        }

        for (const auto& [vid, slot] : info.cbs) {
            auto cbEntIt = pbCbBySlot.find(slot);
            if (cbEntIt != pbCbBySlot.end()) {
                const std::string& origName = cbEntIt->second.first;
                auto cinfoIt = cbufByName.find(origName);
                if (origName == "$Globals") {
                    uint32_t bindIdx = nextS1++;
                    targetMap[vid] = {1u, bindIdx};
                    std::string outName = std::string((stageBit == kStageVS) ? "VGlobals_" : "PGlobals_") + std::to_string(bindIdx);
                    if (cinfoIt != cbufByName.end()) {
                        PbCbuf filled = fillCbMembers(origName, *cinfoIt->second);
                        filled.name = outName;
                        cbufIdxByName[outName] = newCbufs.size();
                        newCbufs.push_back(std::move(filled));
                    }
                    PbBind b;
                    b.name = outName;
                    b.type = 1;
                    b.raw[0] = 1; b.raw[1] = stageBit | kSet1Bit | bindIdx; b.raw[2] = 0;
                    newBinds.push_back(std::move(b));
                } else if (bindIdxByCbName.count(origName)) {
                    // Share existing Set 1 binding & merge members across VS+FS!
                    BindRef& ref = bindIdxByCbName[origName];
                    targetMap[vid] = {1u, ref.bindIdx};
                    ref.stages |= stageBit;
                    newBinds[ref.pos].raw[1] = ref.stages | kSet1Bit | ref.bindIdx;
                    if (cinfoIt != cbufByName.end()) {
                        PbCbuf filled = fillCbMembers(origName, *cinfoIt->second);
                        auto ciIt = cbufIdxByName.find(origName);
                        if (ciIt != cbufIdxByName.end()) {
                            PbCbuf& dst = newCbufs[ciIt->second];
                            if (filled.size > dst.size) dst.size = filled.size;
                            std::unordered_set<std::string> seenV;
                            for (const auto& v : dst.vars) seenV.insert(v.name);
                            for (const auto& v : filled.vars) {
                                if (!seenV.count(v.name)) {
                                    dst.vars.push_back(v);
                                    seenV.insert(v.name);
                                }
                            }
                            sortVarsByOffsetDesc(dst.vars);
                            std::unordered_set<std::string> seenS;
                            for (const auto& st : dst.structs) seenS.insert(st.name);
                            for (const auto& st : filled.structs) {
                                if (!seenS.count(st.name)) {
                                    dst.structs.push_back(st);
                                    seenS.insert(st.name);
                                }
                            }
                        } else {
                            cbufIdxByName[origName] = newCbufs.size();
                            newCbufs.push_back(std::move(filled));
                        }
                    }
                } else {
                    uint32_t bindIdx = nextS1++;
                    targetMap[vid] = {1u, bindIdx};
                    if (cinfoIt != cbufByName.end()) {
                        PbCbuf filled = fillCbMembers(origName, *cinfoIt->second);
                        cbufIdxByName[origName] = newCbufs.size();
                        newCbufs.push_back(std::move(filled));
                    }
                    PbBind b;
                    b.name = origName;
                    b.type = 1;
                    b.raw[0] = 1; b.raw[1] = stageBit | kSet1Bit | bindIdx; b.raw[2] = 0;
                    bindIdxByCbName[origName] = {newBinds.size(), bindIdx, stageBit};
                    newBinds.push_back(std::move(b));
                }
            } else {
                uint32_t bindIdx = nextS1++;
                targetMap[vid] = {1u, bindIdx};
            }
        }

        // Set 0: samplers, images, storage buffers
        std::unordered_map<uint32_t, uint32_t> sampBindBySlot;
        for (const auto& [vid, slot] : info.samplers) {
            uint32_t bidx = nextS0++;
            targetMap[vid] = {0u, bidx};
            sampBindBySlot[slot] = bidx;
        }
        std::unordered_map<uint32_t, uint32_t> imgBindBySlot;
        for (const auto& [vid, slot] : info.images) {
            uint32_t bidx = nextS0++;
            targetMap[vid] = {0u, bidx};
            imgBindBySlot[slot] = bidx;
        }
        for (const auto& [vid, slot] : info.sbufs) {
            uint32_t bidx = nextS0++;
            targetMap[vid] = {0u, bidx};
            auto entIt = pbTexBySlot.find(slot);
            if (entIt != pbTexBySlot.end()) {
                PbBind b;
                b.name = entIt->second.first;
                b.type = 2;
                b.raw[0] = 2; b.raw[1] = stageBit | bidx; b.raw[2] = entIt->second.second.raw[2];
                newBinds.push_back(std::move(b));
            }
        }

        std::unordered_set<uint32_t> emittedImgSlots;
        for (const auto& b : pb.binds) {
            if (b.type != 0) continue;
            uint32_t tSlot = b.raw[1];
            uint32_t sSlot = b.raw[2];
            uint32_t dimFlags = b.raw[3];
            auto ibIt = imgBindBySlot.find(tSlot);
            if (ibIt == imgBindBySlot.end()) continue;
            auto sbIt = sampBindBySlot.find(sSlot);
            uint32_t imgWord = stageBit | ibIt->second;
            uint32_t sampWord = (sbIt != sampBindBySlot.end()) ? (stageBit | sbIt->second) : 0xFFFFFFFFu;
            PbBind nb;
            nb.name = b.name;
            nb.type = 0;
            nb.raw[0] = 0; nb.raw[1] = imgWord; nb.raw[2] = sampWord; nb.raw[3] = dimFlags;
            newBinds.push_back(std::move(nb));
            emittedImgSlots.insert(tSlot);
        }

        for (const auto& tp : passParams.texs) {
            uint32_t tSlot = uint32_t(tp.index);
            if (emittedImgSlots.count(tSlot)) continue;
            auto ibIt = imgBindBySlot.find(tSlot);
            if (ibIt == imgBindBySlot.end()) continue;
            std::string bn = lookupName(nameByIdx, tp.nameIndex, "_Tex", tp.index);
            uint32_t sSlot = uint32_t(tp.samplerIndex);
            auto sbIt = (tp.samplerIndex >= 0) ? sampBindBySlot.find(sSlot) : sampBindBySlot.end();
            uint32_t imgWord = stageBit | ibIt->second;
            uint32_t sampWord = (sbIt != sampBindBySlot.end()) ? (stageBit | sbIt->second) : 0xFFFFFFFFu;
            PbBind nb;
            nb.name = std::move(bn);
            nb.type = 0;
            nb.raw[0] = 0; nb.raw[1] = imgWord; nb.raw[2] = sampWord; nb.raw[3] = unityDimToVkFlags(tp.dim, tp.multisampled);
            newBinds.push_back(std::move(nb));
            emittedImgSlots.insert(tSlot);
        }
    };

    addStageResources(vi, in.vsPb, kStageVS, vsMap, in.vsParams);
    addStageResources(fi, in.fsPb, kStageFS, fsMap, in.fsParams);

    // Compute vertex input remap (dense 0..N-1) & tail
    auto isgn = parseIsgnVs(in.vsDxbc, in.vsDxbcSize);
    std::unordered_map<uint32_t, uint32_t> isgnByReg;
    for (const auto& [reg, sc] : isgn) isgnByReg[reg] = sc;

    std::unordered_map<uint32_t, uint32_t> vsLocRemap;
    std::vector<std::pair<uint32_t, uint32_t>> tailPairs;
    uint32_t mask = 0;
    for (uint32_t denseIdx = 0; denseIdx < vi.vsInputLocs.size(); ++denseIdx) {
        uint32_t origLoc = vi.vsInputLocs[denseIdx].first;
        uint32_t vid = vi.vsInputLocs[denseIdx].second;
        vsLocRemap[vid] = denseIdx;
        uint32_t ch = isgnByReg.count(origLoc) ? isgnByReg[origLoc] : origLoc;
        tailPairs.emplace_back(ch, 13u + denseIdx);
        if (ch < 32u) mask |= (1u << ch);
    }

    // Rewrite VS and FS SPIR-V modules, then widen FS inputs to match VS output widths.
    std::vector<uint8_t> vsRw = rewriteSpv(in.vsSpvRaw, vsMap, true, &vsLocRemap, true);
    std::vector<uint8_t> fsRw = rewriteSpv(in.fsSpvRaw, fsMap, false, nullptr, false);
    fsRw = widenFsInputsToMatchVs(fsRw, vsRw);

    // SMOL-V encode (preserve our unique el_{vs,fs}_* OpNames!)
    smolv::ByteArray vsSmolv;
    smolv::ByteArray fsSmolv;
    if (!smolv::Encode(vsRw.data(), vsRw.size(), vsSmolv, smolv::kEncodeFlagNone)) {
        outErr = "SMOL-V encode VS failed";
        return false;
    }
    if (!smolv::Encode(fsRw.data(), fsRw.size(), fsSmolv, smolv::kEncodeFlagNone)) {
        outErr = "SMOL-V encode FS failed";
        return false;
    }

    // Build 176-byte body header + fsSmolv + vsSmolv
    uint32_t fsOff = 176u;
    uint32_t fsLen = uint32_t(fsSmolv.size());
    uint32_t vsOff = fsOff + fsLen;
    uint32_t vsLen = uint32_t(vsSmolv.size());

    uint32_t hdr[44] = {};
    hdr[0] = 0x02000020u;
    hdr[1] = vsOff;
    hdr[2] = vsLen;
    hdr[3] = fsOff;
    hdr[4] = fsLen;
    hdr[19] = 1u;

    auto hVs = dxbc_spv::util::md5::Hasher::compute(vsRw.data(), vsRw.size());
    auto hFs = dxbc_spv::util::md5::Hasher::compute(fsRw.data(), fsRw.size());
    std::memcpy(&hdr[20], hVs.data.data(), 16);
    std::memcpy(&hdr[24], hFs.data.data(), 16);

    ByteWriter body;
    body.buf.reserve(176 + fsSmolv.size() + vsSmolv.size());
    body.writeRaw(hdr, sizeof(hdr));
    body.writeRaw(fsSmolv.data(), fsSmolv.size());
    body.writeRaw(vsSmolv.data(), vsSmolv.size());

    // Serialize ptype=25 subprogram block
    ByteWriter sub;
    sub.writeU32(202012090u);
    sub.writeU32(25u);
    sub.writeU32(0u);
    sub.writeU32(0u);
    sub.writeU32(0u);
    sub.writeU32(0u);
    sub.writeU32(uint32_t(in.kwIdxs.size()));
    for (uint16_t ki : in.kwIdxs) {
        if (ki < in.kwNames.size()) sub.writeStr(in.kwNames[ki]);
        else sub.writeStr("");
    }
    sub.writeBytesAligned(body.buf);
    sub.writeU32(mask);
    sub.writeU32(uint32_t(tailPairs.size()));
    for (const auto& [ch, attr] : tailPairs) {
        sub.writeU32(ch);
        sub.writeU32(attr);
    }

    // Sort binds: TEX(0) first, CB(1) second, BUF(2) last (matches UDR plat-18)
    std::stable_sort(newBinds.begin(), newBinds.end(), [](const PbBind& a, const PbBind& b) {
        return a.type < b.type;
    });

    outSubprogBlk = std::move(sub.buf);
    outPbBytes = serializeParamBlock(in.vsPb.hdrRest, newCbufs, newBinds);
    return true;
}

} // namespace elin::shaderconv
