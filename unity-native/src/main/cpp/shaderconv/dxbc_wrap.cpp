#include "elin_shaderconv.h"

#include <sstream>
#include <string>
#include <vector>

#include "dxbc/dxbc_api.h"
#include "dxbc/dxbc_container.h"
#include "dxbc/dxbc_converter.h"
#include "ir/ir.h"
#include "ir/ir_builder.h"
#include "ir/ir_legalize.h"
#include "ir/passes/ir_pass_lower_io.h"
#include "spirv/spirv_builder.h"
#include "spirv/spirv_mapping.h"
#include "util/util_byte_stream.h"
#include "util/util_log.h"

namespace elin::shaderconv {

namespace {

class SilentLogger : public dxbc_spv::util::Logger {
public:
    explicit SilentLogger(std::string& errOut) : m_errOut(errOut) {}
    dxbc_spv::util::LogLevel getMinimumSeverity() override { return dxbc_spv::util::LogLevel::eError; }
    void message(dxbc_spv::util::LogLevel severity, const char* message) override {
        if (severity >= dxbc_spv::util::LogLevel::eError && m_errOut.empty() && message) {
            m_errOut = message;
        }
    }
private:
    std::string& m_errOut;
};

} // namespace

bool compileDxbcToSpv(const uint8_t* dxbc, size_t size, std::vector<uint8_t>& outSpv, std::string& outErr) {
    outSpv.clear();
    outErr.clear();
    if (!dxbc || size < 32) {
        outErr = "DXBC buffer too small";
        return false;
    }

    SilentLogger logger(outErr);
    dxbc_spv::util::ByteReader reader(dxbc, size);
    dxbc_spv::dxbc::Container container(reader);
    if (!container) {
        if (outErr.empty()) outErr = "Invalid DXBC container";
        return false;
    }

    std::ostringstream nameStream;
    nameStream << container.getHash();
    std::string name = nameStream.str();

    dxbc_spv::dxbc::Converter::Options dxbcOpts = {};
    dxbcOpts.includeDebugNames = true; // Needed for cb#/t#/s# binding discovery before OpName strip
    dxbcOpts.name = name.c_str();

    dxbc_spv::ir::Builder builder;
    dxbc_spv::dxbc::Converter converter(std::move(container), dxbcOpts);
    if (!converter.convertShader(builder)) {
        if (outErr.empty()) outErr = "DXBC convertShader failed";
        return false;
    }

    dxbc_spv::ir::CompileOptions compileOpts = {};
    compileOpts.bufferOptions.useTypedForSparseFeedback = true;
    compileOpts.bufferIndexing.allowDynamicIndexing = true;
    compileOpts.syncOptions.insertLdsBarriers = false;
    compileOpts.syncOptions.insertUavBarriers = false;
    compileOpts.cseOptions.relocateDescriptorLoad = true;
    compileOpts.cseOptions.resolveOverlappingLoads = true;
    compileOpts.descriptorIndexing.optimizeDescriptorIndexing = true;
    dxbc_spv::ir::legalizeIr(builder, compileOpts);

    {
        dxbc_spv::ir::LowerIoPass pass(builder);
        pass.lowerSampleCountToSpecConstant(0u);
        uint32_t cbv = 0u;
        pass.lowerLegacyBuiltInToCbv(dxbc_spv::ir::BuiltIn::eLegacyConstFloat, 0u, cbv++);
        pass.lowerLegacyBuiltInToCbv(dxbc_spv::ir::BuiltIn::eLegacyConstInt, 0u, cbv++);
        pass.lowerLegacyBuiltInToCbv(dxbc_spv::ir::BuiltIn::eLegacyConstBool, 0u, cbv++);
        pass.lowerLegacyBuiltInToCbv(dxbc_spv::ir::BuiltIn::eLegacyAlphaTest, 0u, cbv++);
        pass.lowerLegacyBuiltInToCbv(dxbc_spv::ir::BuiltIn::eLegacyFog, 0u, cbv++);
        pass.lowerLegacyBuiltInToCbv(dxbc_spv::ir::BuiltIn::eLegacyClipPlanes, 0u, cbv++);
        pass.lowerLegacyBuiltInToCbv(dxbc_spv::ir::BuiltIn::eLegacyPointArgs, 0u, cbv++);
        pass.lowerLegacyBuiltInToCbv(dxbc_spv::ir::BuiltIn::eLegacySamplerState, 0u, cbv++);
        pass.lowerLegacyBuiltInToCbv(dxbc_spv::ir::BuiltIn::eLegacyTextureStage, 0u, cbv++);
    }

    dxbc_spv::spirv::BasicResourceMapping mapping = {};
    dxbc_spv::spirv::SpirvBuilder::Options spvOpts = {};
    spvOpts.includeDebugNames = true;
    spvOpts.floatControls2 = false;
    spvOpts.supportedRoundModesF16 =
    spvOpts.supportedRoundModesF32 =
    spvOpts.supportedRoundModesF64 = dxbc_spv::ir::RoundMode::eNearestEven | dxbc_spv::ir::RoundMode::eZero;
    spvOpts.supportedDenormModesF16 =
    spvOpts.supportedDenormModesF32 =
    spvOpts.supportedDenormModesF64 = dxbc_spv::ir::DenormMode::eFlush | dxbc_spv::ir::DenormMode::ePreserve;

    dxbc_spv::spirv::SpirvBuilder spirvBuilder(builder, mapping, spvOpts);
    spirvBuilder.buildSpirvBinary();

    size_t spvSize = 0;
    spirvBuilder.getSpirvBinary(spvSize, nullptr);
    if (spvSize == 0 || (spvSize & 3) != 0) {
        outErr = "SPIR-V output empty or unaligned";
        return false;
    }
    outSpv.resize(spvSize);
    spirvBuilder.getSpirvBinary(spvSize, outSpv.data());
    return true;
}

} // namespace elin::shaderconv
