package com.elindroid.nativeunity;

import java.io.File;

/**
 * JNI bridge for the embedded native D3D11 -> Vulkan shader converter (libelinshader.so).
 * Converts Elin's 4 PC shader assets in place (backing up untouched originals under
 * Elin_Data/.elindroid_orig_shaders/) so users can copy a PC Elin folder and tap Play.
 */
public final class NativeShaderConverter {
    private static final boolean LOADED;
    private static final Throwable LOAD_ERROR;

    static {
        boolean ok = false;
        Throwable err = null;
        try {
            System.loadLibrary("elinshader");
            ok = true;
        } catch (Throwable t) {
            err = t;
        }
        LOADED = ok;
        LOAD_ERROR = err;
    }

    public interface ProgressCallback {
        void onProgress(String fileLabel, int done, int total, String status);
    }

    private NativeShaderConverter() {}

    public static boolean isAvailable() {
        return LOADED;
    }

    public static Throwable getLoadError() {
        return LOAD_ERROR;
    }

    public static boolean hasVulkanShaders(File gameDir) {
        if (!LOADED || gameDir == null) return false;
        File ggm = new File(new File(gameDir, "Elin_Data"), "globalgamemanagers.assets");
        if (!ggm.isFile()) return false;
        return nativeHasVulkanShaders(ggm.getAbsolutePath());
    }

    /**
     * Converts PC D3D11 shaders in gameDir to Vulkan (platform 18).
     * Returns null on success, or an error message on failure.
     */
    public static String convertGameDir(File gameDir, ProgressCallback callback) {
        if (!LOADED) {
            return "Native shader converter unavailable: " + (LOAD_ERROR != null ? LOAD_ERROR.getMessage() : "load failed");
        }
        if (gameDir == null || !gameDir.isDirectory()) {
            return "Invalid Elin folder";
        }
        return nativeConvertGameDir(gameDir.getAbsolutePath(), callback);
    }

    private static native boolean nativeHasVulkanShaders(String assetPath);
    private static native String nativeConvertGameDir(String gameDir, ProgressCallback callback);
}
