#include "elin_shaderconv.h"

#include <android/log.h>
#include <jni.h>

#include <string>

#define TAG "ElinShaderConv"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

namespace {

std::string jstringToUtf8(JNIEnv* env, jstring s) {
    if (!s) return {};
    const char* chars = env->GetStringUTFChars(s, nullptr);
    if (!chars) return {};
    std::string out(chars);
    env->ReleaseStringUTFChars(s, chars);
    return out;
}

} // namespace

extern "C" JNIEXPORT jboolean JNICALL
Java_com_elindroid_nativeunity_NativeShaderConverter_nativeHasVulkanShaders(
    JNIEnv* env,
    jclass /*cls*/,
    jstring assetPath)
{
    std::string path = jstringToUtf8(env, assetPath);
    if (path.empty()) return JNI_FALSE;
    return elin::shaderconv::checkFileHasVulkanShaders(path) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_elindroid_nativeunity_NativeShaderConverter_nativeConvertGameDir(
    JNIEnv* env,
    jclass /*cls*/,
    jstring gameDir,
    jobject callback)
{
    std::string dir = jstringToUtf8(env, gameDir);
    if (dir.empty()) {
        return env->NewStringUTF("Empty game directory");
    }

    jmethodID onProgressMid = nullptr;
    if (callback != nullptr) {
        jclass cbCls = env->GetObjectClass(callback);
        if (cbCls) {
            onProgressMid = env->GetMethodID(cbCls, "onProgress", "(Ljava/lang/String;IILjava/lang/String;)V");
            env->DeleteLocalRef(cbCls);
        }
        if (env->ExceptionCheck()) env->ExceptionClear();
    }

    elin::shaderconv::ConvertOptions opts;
    if (callback != nullptr && onProgressMid != nullptr) {
        opts.onProgress = [env, callback, onProgressMid](
            const std::string& fileLabel, int done, int total, const std::string& status)
        {
            jstring jFile = env->NewStringUTF(fileLabel.c_str());
            jstring jStatus = env->NewStringUTF(status.c_str());
            env->CallVoidMethod(callback, onProgressMid, jFile, done, total, jStatus);
            if (env->ExceptionCheck()) env->ExceptionClear();
            if (jFile) env->DeleteLocalRef(jFile);
            if (jStatus) env->DeleteLocalRef(jStatus);
        };
    }

    LOGI("Starting native shader conversion for %s", dir.c_str());
    elin::shaderconv::ConvertStats stats;
    std::string err;
    bool ok = elin::shaderconv::convertGameDir(dir, stats, opts, &err);
    LOGI("Finished native shader conversion: ok=%d shOk=%d shSkip=%d shErr=%d pairs=%d/%d dxbc=%d cache=%d err=%s",
         ok ? 1 : 0, stats.shadersOk, stats.shadersSkipped, stats.shadersError,
         stats.pairsBuilt, stats.pairsTotal, stats.dxbcCompiled, stats.dxbcCacheHits, err.c_str());

    if (ok) {
        return nullptr;
    }
    return env->NewStringUTF(err.empty() ? "Shader conversion failed" : err.c_str());
}
