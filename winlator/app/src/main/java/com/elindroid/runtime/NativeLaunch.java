package com.elindroid.runtime;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.res.AssetManager;
import android.util.Log;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Runs Elin's own Unity 2021.3 player as Unity's native ARM64 Android player (the unity-native/ module,
 * in its own ":unity" process) with the game's C# on ARM64 Mono through il2mono.
 *
 * Ported from StormDroid's NativeEngine (https://github.com/udarmolota/StormDroid, GPL-3.0,
 * Copyright (c) 2026 udarmolota); ElinDroid's native path is GPL-3.0 (LICENSE-native).
 *
 * Preparing builds one stored zip of the player's data (globalgamemanagers, levels, resources) that the
 * player mounts in place of its APK, and points il2mono at the game's managed assemblies, Mono config
 * and a writable user folder. The user's game files are only read, never moved or deleted.
 */
public final class NativeLaunch {
    private static final String TAG = "ElinDroid/NativeLaunch";
    private static final String ACTIVITY = "com.elindroid.nativeunity.NativeUnityActivity";
    /** Intent extras read by NativeUnityActivity (keep in sync with unity-native/). */
    public static final String EXTRA_DATA_ARCHIVE = "elindroid.dataArchive";
    public static final String EXTRA_ENV = "elindroid.env";
    public static final String EXTRA_OVERLAY = "elindroid.overlay";
    public static final String EXTRA_BOX_ASPECT = "elindroid.boxAspect";
    /** SharedPreferences keys for the native launcher UI (mirrors com.elindroid.nativeunity prefs where shared). */
    public static final String PREFS_NAME = "elindroid";
    public static final String PREFS_NATIVE_CONTROLS = "elindroid_native_controls";
    public static final String KEY_OVERLAY_VISIBLE = "overlay_visible";
    public static final String KEY_NATIVE_RESOLUTION = "nativeResolutionMode";
    public static final String KEY_NATIVE_LETTERBOX = "nativeLetterbox169";
    public static final String KEY_NATIVE_MIPMAP_LIMIT = "nativeTextureMipmapLimit";
    public static final String KEY_NATIVE_FPS_CAP = "nativeFpsCap";
    public static final String KEY_NATIVE_USE_SWAPPY = "nativeUseSwappy";
    public static final String KEY_NATIVE_GFX_DIRECT = "nativeGfxDirect";
    public static final String KEY_NATIVE_VULKAN_DRIVER_MODE = "nativeVulkanDriverMode";
    public static final String KEY_NATIVE_BC_CONVERT = "nativeBcConvertMode";
    public static final String KEY_NATIVE_BEPINEX = "nativeBepInExEnabled";
    public static final String KEY_NATIVE_DIAG = "nativeDiagLogging";
    /** Where the player finds its own files in the APK (the parsed asset folder "bin/Data"). */
    private static final String PLAYER_ASSETS = "bin/Data";
    /** Android UnityEngine modules + Unix BCL copied out of the APK, over the game's Windows copies. */
    private static final String MANAGED_OVERRIDES_ASSETS = "elindroid_native/Managed";
    private static final int TARGET_ANDROID = 13;
    private static final int TARGET_WINDOWS64 = 19;
    private static final String DATA_DIR = "Elin_Data";
    private static final String MONO_CONFIG_SOURCE = "MonoBleedingEdge/etc";
    /** Render width cap for the player surface (the screen's landscape size, shrunk to this width). */
    private static final int MAX_RENDER_WIDTH = 1600;
    private static final float ASPECT_16_9 = 16f / 9f;

    public interface Progress {
        void update(String text);
    }

    private NativeLaunch() {}

    /** True when this APK carries the native Unity module's assets (player files + managed overrides). */
    public static boolean isSupported(Context context) {
        try {
            AssetManager assets = context.getAssets();
            String[] overrides = assets.list(MANAGED_OVERRIDES_ASSETS);
            String[] player = assets.list(PLAYER_ASSETS);
            return overrides != null && overrides.length > 0 && player != null && player.length > 0;
        } catch (IOException e) {
            return false;
        }
    }

    /**
     * Prepares the native engine (only what changed) and returns the intent that starts the player.
     * Safe to call from a background thread; the first run packs the game data, which takes a while.
     */
    public static Intent prepare(Context context, File gameDir, Progress progress) throws IOException {
        File dataDir = new File(gameDir, DATA_DIR);
        if (!new File(dataDir, "globalgamemanagers").isFile())
            throw new IOException("Elin_Data not found in " + gameDir);
        File workDir = new File(context.getFilesDir(), "native_engine");
        if (!workDir.isDirectory() && !workDir.mkdirs()) throw new IOException("cannot create " + workDir);

        long apkStamp = apkStamp(context);
        File overrides = extractManagedOverrides(context, apkStamp, workDir);
        File archive = buildDataArchive(context, dataDir, workDir, apkStamp, progress);
        File etc = prepareMonoConfig(new File(gameDir, MONO_CONFIG_SOURCE), workDir);
        File userData = new File(workDir, "userdata");
        if (!userData.isDirectory() && !userData.mkdirs()) throw new IOException("cannot create " + userData);

        List<String> env = new ArrayList<>();
        env.add("ELINDROID_IL2MONO_MANAGED=" + overrides.getAbsolutePath() + ":"
                + new File(dataDir, "Managed").getAbsolutePath());
        env.add("ELINDROID_IL2MONO_ETC=" + etc.getAbsolutePath());
        env.add("ELINDROID_IL2MONO_CWD=" + gameDir.getAbsolutePath());
        env.add("ELINDROID_IL2MONO_STREAMING_ASSETS=" + new File(dataDir, "StreamingAssets").getAbsolutePath());
        env.add("ELINDROID_IL2MONO_PERSISTENT_DATA=" + userData.getAbsolutePath());
        env.add("ELINDROID_IL2MONO_DATA_PATH=" + dataDir.getAbsolutePath());
        // The game's managed code sees the desktop player it was built for (2 = WindowsPlayer).
        env.add("ELINDROID_RUNTIME_PLATFORM=2");
        env.add("ELINDROID_IL2MONO_EXE_CONFIG=Elin.exe.config");
        android.content.SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        int[] size = renderSize(context, prefs);
        env.add("ELINDROID_RENDER_SIZE=" + size[0] + "x" + size[1]);

        int fpsCap = prefs.getInt(KEY_NATIVE_FPS_CAP, 60);
        if (fpsCap > 0) env.add("ELINDROID_FPS_CAP=" + fpsCap);

        int mipmapLimit = prefs.getInt(KEY_NATIVE_MIPMAP_LIMIT, 0);
        if (mipmapLimit > 0) env.add("ELINDROID_TEXTURE_MIPMAP_LIMIT=" + mipmapLimit);

        // Note: swappy_switch.cpp is currently not linked in unity-native/CMakeLists.txt; still
        // export the env var so it takes effect immediately once Swappy is enabled.
        if (!prefs.getBoolean(KEY_NATIVE_USE_SWAPPY, true)) {
            env.add("ELINDROID_NO_SWAPPY=1");
        }

        String bcMode = prefs.getString(KEY_NATIVE_BC_CONVERT, "auto");
        if ("on".equals(bcMode)) env.add("ELINDROID_BC_CONVERT=1");
        else if ("off".equals(bcMode)) env.add("ELINDROID_BC_CONVERT=0");

        if (prefs.getBoolean(KEY_NATIVE_DIAG, false)) {
            env.add("ELINDROID_DIAG=1");
        }

        // Custom Turnip driver HAL (if selected and installed with an HMI entry point).
        if ("custom".equals(prefs.getString(KEY_NATIVE_VULKAN_DRIVER_MODE, "system"))) {
            File customSo = resolveCustomDriverSo(context);
            if (customSo != null && customSo.isFile()) {
                env.add("ELINDROID_VULKAN_DRIVER=" + customSo.getAbsolutePath());
                Log.i(TAG, "using custom Vulkan driver: " + customSo);
            } else {
                Log.w(TAG, "custom Vulkan driver selected but not found on disk; falling back to system driver");
            }
        }

        // Optional BepInEx preloader (only when enabled AND the DLL is actually present).
        if (prefs.getBoolean(KEY_NATIVE_BEPINEX, false)) {
            File preloader = findBepInExPreloader(gameDir);
            if (preloader != null) {
                env.add("ELINDROID_BEPINEX_PRELOADER=" + preloader.getAbsolutePath());
                env.add("DOORSTOP_PROCESS_PATH=" + new File(gameDir, ElinRuntime.GAME_EXE).getAbsolutePath());
                Log.i(TAG, "BepInEx preloader enabled: " + preloader);
            } else {
                Log.w(TAG, "BepInEx enabled but no Doorstop preloader DLL found under " + gameDir);
            }
        }

        String version = gameVersion(gameDir);
        if (version != null) env.add("ELINDROID_GAME_VERSION=" + version);

        Log.i(TAG, "native launch: archive=" + archive + " env=" + env);
        Intent intent = new Intent();
        intent.setClassName(context.getPackageName(), ACTIVITY);
        intent.putExtra(EXTRA_DATA_ARCHIVE, archive.getAbsolutePath());
        intent.putExtra(EXTRA_ENV, env.toArray(new String[0]));
        if (prefs.getBoolean(KEY_NATIVE_LETTERBOX, false)) {
            intent.putExtra(EXTRA_BOX_ASPECT, ASPECT_16_9);
        }
        // Unity reads its command line from the "unity" extra. Elin's PC data contains no GLES
        // shaders and BuildSettings lists Direct3D11 (2) instead of Vulkan (21), so pass both
        // -force-vulkan and -force-gfx-without-build (otherwise Unity logs
        // "Forced GfxDevice 'Vulkan' was not built from editor" and refuses to create it).
        // Optional test arguments use commas for spaces, e.g.
        // ELINDROID_UNITY_ARGS=-force-gfx-direct,-vulkan-disable-secondary-commandbuffers
        StringBuilder unityArgs = new StringBuilder("-force-vulkan -force-gfx-without-build");
        if (prefs.getBoolean(KEY_NATIVE_GFX_DIRECT, false)) {
            unityArgs.append(" -force-gfx-direct");
        }
        for (String e : env) {
            if (e.startsWith("ELINDROID_UNITY_ARGS=")) {
                String args = e.substring("ELINDROID_UNITY_ARGS=".length()).replace(',', ' ').trim();
                if (!args.isEmpty()) unityArgs.append(' ').append(args);
            }
        }
        // Pass our Winlator-style touch-to-mouse overlay so Elin's legacy mouse UI is clickable.
        intent.putExtra(EXTRA_OVERLAY, "com.elindroid.nativeunity.NativeTouchOverlay");
        intent.putExtra("unity", unityArgs.toString());
        Log.i(TAG, "Unity arguments: " + unityArgs);
        return intent;
    }

    // ---- environment helpers ------------------------------------------------------------------

    /** The configured render size, or the screen's landscape size shrunk to MAX_RENDER_WIDTH. */
    private static int[] renderSize(Context context, android.content.SharedPreferences prefs) {
        String mode = prefs.getString(KEY_NATIVE_RESOLUTION, "balanced");
        if ("720p".equals(mode)) return new int[] { 1280, 720 };
        android.util.DisplayMetrics dm = context.getResources().getDisplayMetrics();
        int w = Math.max(dm.widthPixels, dm.heightPixels);
        int h = Math.min(dm.widthPixels, dm.heightPixels);
        if ("native".equals(mode)) return new int[] { w, h };
        if (w > MAX_RENDER_WIDTH) {
            h = Math.round(h * (MAX_RENDER_WIDTH / (float) w));
            w = MAX_RENDER_WIDTH;
        }
        return new int[] { w, h };
    }

    /** Returns the custom Vulkan driver .so if one has been imported and extracted. */
    private static File resolveCustomDriverSo(Context context) {
        try {
            if (DriverManager.hasDriver(context) && !DriverManager.isInstalled(context)) {
                DriverManager.install(context);
            }
            File dir = DriverManager.driverDir(context);
            String libName = DriverManager.driverLibraryName(context);
            File so = new File(dir, libName);
            return so.isFile() ? so : null;
        } catch (Exception e) {
            Log.w(TAG, "could not prepare custom Vulkan driver", e);
            return null;
        }
    }

    /** Finds a BepInEx Doorstop preloader DLL if installed in the game folder. */
    public static File findBepInExPreloader(File gameDir) {
        if (gameDir == null) return null;
        File[] candidates = new File[] {
            new File(gameDir, "BepInEx/core/BepInEx.Unity.Mono.Preloader.dll"),
            new File(gameDir, "BepInEx/core/BepInEx.Preloader.Unity.dll"),
            new File(gameDir, "BepInEx/core/BepInEx.Preloader.dll"),
            new File(gameDir, "BepInEx/core/BepInEx.Preloader.Core.dll")
        };
        for (File c : candidates) {
            if (c.isFile()) return c;
        }
        return null;
    }

    /** Public helper for the launcher UI to show the game's version string. */
    public static String readGameVersion(File gameDir) {
        return gameDir == null ? null : gameVersion(gameDir);
    }

    /** Deletes data.zip.stamp so the next Play rebuilds the uncompressed Unity data archive. */
    public static boolean invalidateDataCache(Context context) {
        File stamp = new File(new File(context.getFilesDir(), "native_engine"), "data.zip.stamp");
        return !stamp.exists() || stamp.delete();
    }

    /** Returns the approximate size of the cached data.zip archive in MB, or 0 if missing. */
    public static long dataCacheSizeMb(Context context) {
        File archive = new File(new File(context.getFilesDir(), "native_engine"), "data.zip");
        return archive.isFile() ? (archive.length() >> 20) : 0L;
    }

    /** Quick header scan checking whether globalgamemanagers.assets appears to hold Vulkan (18) shaders. */
    public static boolean hasVulkanShaders(File gameDir) {
        if (gameDir == null) return false;
        File assets = new File(new File(gameDir, DATA_DIR), "globalgamemanagers.assets");
        if (!assets.isFile() || assets.length() > 4 * 1024 * 1024) return false;
        try {
            byte[] data = readFile(assets);
            // Unity serialized platform id 18 (Vulkan) pair pattern (count=1, platform=18, offsets=1).
            byte[] pat = new byte[] { 1, 0, 0, 0, 18, 0, 0, 0, 1, 0, 0, 0 };
            for (int i = 0; i <= data.length - pat.length; i++) {
                boolean match = true;
                for (int j = 0; j < pat.length; j++) {
                    if (data[i + j] != pat[j]) { match = false; break; }
                }
                if (match) return true;
            }
        } catch (Exception ignored) {}
        return false;
    }

    /** True when the Wine runtime is bundled inside this APK (false on native-only CI builds). */
    public static boolean hasWineRuntime(Context context) {
        return ElinRuntime.bundledVersion(context) != null;
    }

    /** Resets all native launcher preferences to recommended defaults. */
    public static void resetNativeDefaults(Context context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                .putString(KEY_NATIVE_RESOLUTION, "balanced")
                .putBoolean(KEY_NATIVE_LETTERBOX, false)
                .putInt(KEY_NATIVE_MIPMAP_LIMIT, 0)
                .putInt(KEY_NATIVE_FPS_CAP, 60)
                .putBoolean(KEY_NATIVE_USE_SWAPPY, true)
                .putBoolean(KEY_NATIVE_GFX_DIRECT, false)
                .putString(KEY_NATIVE_VULKAN_DRIVER_MODE, "system")
                .putString(KEY_NATIVE_BC_CONVERT, "auto")
                .putBoolean(KEY_NATIVE_BEPINEX, false)
                .putBoolean(KEY_NATIVE_DIAG, false)
                .apply();
        context.getSharedPreferences(PREFS_NATIVE_CONTROLS, Context.MODE_PRIVATE).edit()
                .putBoolean(KEY_OVERLAY_VISIBLE, true)
                .apply();
    }

    /** The game's own version (version.json "version"), for Application.version. */
    private static String gameVersion(File gameDir) {
        File f = new File(gameDir, "version.json");
        if (!f.isFile()) return null;
        try {
            JSONObject o = new JSONObject(new String(readFile(f), StandardCharsets.UTF_8));
            String v = o.optString("version", "");
            return v.isEmpty() ? null : v;
        } catch (Exception e) {
            return null;
        }
    }

    private static long apkStamp(Context context) {
        try {
            PackageInfo info = context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
            return info.lastUpdateTime;
        } catch (Exception e) {
            return 0;
        }
    }

    // ---- managed overrides: copied out of the APK once per install -----------------------------

    private static File extractManagedOverrides(Context context, long apkStamp, File workDir) throws IOException {
        File dir = new File(workDir, "Managed");
        File stamp = new File(dir, ".stamp");
        if (readStamp(stamp) == apkStamp && apkStamp != 0) return dir;
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("cannot create " + dir);
        // Start empty: an assembly a newer APK no longer carries must not stay behind and shadow the
        // game's own copy.
        File[] old = dir.listFiles();
        if (old != null) for (File f : old) if (f.isFile() && !f.delete()) throw new IOException("cannot delete " + f);
        AssetManager assets = context.getAssets();
        String[] names = assets.list(MANAGED_OVERRIDES_ASSETS);
        if (names == null || names.length == 0) throw new IOException("no managed overrides in the APK");
        for (String name : names) {
            try (InputStream in = assets.open(MANAGED_OVERRIDES_ASSETS + "/" + name);
                 OutputStream out = new FileOutputStream(new File(dir, name))) {
                copy(in, out);
            }
        }
        writeStamp(stamp, apkStamp);
        Log.i(TAG, "extracted " + names.length + " managed overrides");
        return dir;
    }

    // ---- data archive -------------------------------------------------------------------------

    /** Folders and files of the data dir the player must not see (or that come from the APK). */
    private static boolean isExcluded(String relative) {
        return relative.startsWith("Managed/") || relative.startsWith("MonoBleedingEdge/")
                || relative.startsWith("Plugins/") || relative.startsWith("StreamingAssets/")
                || relative.equals("boot.config") || relative.equals("Resources/unity default resources")
                || relative.equals(".shaderdroid");
    }

    /**
     * The player's data archive: the APK's player files and the game's data folder (serialized files
     * retagged for Android), stored uncompressed so the player reads them in place.
     */
    private static File buildDataArchive(Context context, File dataDir, File workDir, long apkStamp,
                                         Progress progress) throws IOException {
        File archive = new File(workDir, "data.zip");
        File stampFile = new File(workDir, "data.zip.stamp");
        List<String> files = new ArrayList<>();
        listFiles(dataDir, "", files);
        long stamp = apkStamp;
        for (String rel : files) {
            if (isExcluded(rel)) continue;
            File f = new File(dataDir, rel);
            stamp = stamp * 31 + f.length() * 7 + f.lastModified() + (rel.contains("/") ? 1 : 0);
        }
        if (archive.isFile() && readStamp(stampFile) == stamp) {
            if (progress != null) progress.update("Game data archive is up to date.");
            return archive;
        }
        if (!new File(dataDir, "ScriptingAssemblies.json").isFile()
                || !new File(dataDir, "RuntimeInitializeOnLoads.json").isFile())
            throw new IOException("Elin_Data is missing its Unity assembly manifests");

        long total = 0;
        for (String rel : files) if (!isExcluded(rel)) total += new File(dataDir, rel).length();
        File tmp = new File(workDir, "data.zip.tmp");
        AssetManager assets = context.getAssets();
        try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(tmp))) {
            List<String> playerFiles = new ArrayList<>();
            listAssets(assets, PLAYER_ASSETS, "", playerFiles);
            for (String rel : playerFiles) {
                byte[] bytes;
                try (InputStream in = assets.open(PLAYER_ASSETS + "/" + rel)) {
                    bytes = readAll(in);
                }
                putStored(zip, "assets/bin/Data/" + rel, bytes);
            }
            long done = 0;
            for (String rel : files) {
                if (isExcluded(rel)) continue;
                File f = new File(dataDir, rel);
                putStoredFile(zip, "assets/bin/Data/" + rel, f);
                done += f.length();
                if (progress != null)
                    progress.update("Packing game data… " + (done >> 20) + " / " + (total >> 20) + " MB");
            }
        } catch (IOException e) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            throw e;
        }
        if (archive.exists() && !archive.delete()) throw new IOException("cannot replace " + archive);
        if (!tmp.renameTo(archive)) throw new IOException("cannot rename " + tmp);
        writeStamp(stampFile, stamp);
        Log.i(TAG, "built " + archive + " (" + archive.length() / (1024 * 1024) + " MB)");
        return archive;
    }

    /**
     * Offset of the target-platform int in a Unity SerializedFile header (format v22+), or -1 when the
     * file is not one: 48-byte header, then the unityVersion C string, then int32 target.
     */
    static int targetPlatformOffset(byte[] head, int length) {
        if (length < 64) return -1;
        int version = ((head[8] & 0xff) << 24) | ((head[9] & 0xff) << 16) | ((head[10] & 0xff) << 8) | (head[11] & 0xff);
        if (version < 22 || version > 64) return -1;
        int end = 48;
        while (end < length && end < 120 && head[end] != 0) {
            if (head[end] < 0x20 || head[end] > 0x7e) return -1; // printable, e.g. "2021.3.45f2"
            end++;
        }
        if (end == 48 || end + 5 > length || head[end] != 0) return -1;
        boolean littleEndian = head[16] == 0;
        int off = end + 1;
        int target = littleEndian
                ? (head[off] & 0xff) | ((head[off + 1] & 0xff) << 8) | ((head[off + 2] & 0xff) << 16) | ((head[off + 3] & 0xff) << 24)
                : ((head[off] & 0xff) << 24) | ((head[off + 1] & 0xff) << 16) | ((head[off + 2] & 0xff) << 8) | (head[off + 3] & 0xff);
        return target == TARGET_WINDOWS64 ? off : -1;
    }

    // Writes a file as a STORED entry; a Windows-tagged serialized file gets its target set to Android
    // on the way (the Android player refuses any other target, "created for another build target").
    private static void putStoredFile(ZipOutputStream zip, String name, File file) throws IOException {
        byte[] head = new byte[256];
        int headLen;
        try (InputStream in = new FileInputStream(file)) {
            headLen = Math.max(0, in.read(head));
        }
        int targetOff = targetPlatformOffset(head, headLen);
        if (targetOff >= 0) {
            boolean le = head[16] == 0;
            head[targetOff] = (byte) (le ? TARGET_ANDROID : 0);
            head[targetOff + 1] = 0;
            head[targetOff + 2] = 0;
            head[targetOff + 3] = (byte) (le ? 0 : TARGET_ANDROID);
        }
        // STORED needs size and CRC before the data: one pass to checksum, one to write.
        CRC32 crc = new CRC32();
        byte[] buf = new byte[1 << 16];
        try (InputStream in = new FileInputStream(file)) {
            long pos = 0;
            int n;
            while ((n = in.read(buf)) > 0) {
                patchHead(buf, n, pos, head, headLen);
                crc.update(buf, 0, n);
                pos += n;
            }
        }
        ZipEntry entry = new ZipEntry(name);
        entry.setMethod(ZipEntry.STORED);
        entry.setSize(file.length());
        entry.setCompressedSize(file.length());
        entry.setCrc(crc.getValue());
        zip.putNextEntry(entry);
        try (InputStream in = new FileInputStream(file)) {
            long pos = 0;
            int n;
            while ((n = in.read(buf)) > 0) {
                patchHead(buf, n, pos, head, headLen);
                zip.write(buf, 0, n);
                pos += n;
            }
        }
        zip.closeEntry();
    }

    private static void patchHead(byte[] buf, int n, long pos, byte[] head, int headLen) {
        for (int i = 0; i < n && pos + i < headLen; i++) buf[i] = head[(int) (pos + i)];
    }

    private static void putStored(ZipOutputStream zip, String name, byte[] bytes) throws IOException {
        CRC32 crc = new CRC32();
        crc.update(bytes);
        ZipEntry entry = new ZipEntry(name);
        entry.setMethod(ZipEntry.STORED);
        entry.setSize(bytes.length);
        entry.setCompressedSize(bytes.length);
        entry.setCrc(crc.getValue());
        zip.putNextEntry(entry);
        zip.write(bytes);
        zip.closeEntry();
    }

    // ---- Mono config --------------------------------------------------------------------------

    /** Sends a library's dlopen to il2mono (libil2cpp.so); its other functions stay where they were. */
    private static final String DLOPEN_ENTRY =
            "<dllentry dll=\"libil2cpp.so\" name=\"dlopen\" target=\"il2mono_dlopen\"/>";

    /**
     * System.Native goes by a name no library has: Mono's dlopen fails and its fallback in il2mono
     * (bepinex.c) serves the real libmono-native.so with /system/build.prop hidden from MonoMod.
     */
    private static final String NATIVE_ALIAS = "il2mono-native";
    /** libc the same way: bionic's, with MonoMod's glibc-only imports (__errno_location...) shimmed. */
    private static final String LIBC_ALIAS = "il2mono-libc";

    /**
     * The Windows build's etc/mono made usable on Android: its dllmaps name macOS libraries (.dylib),
     * so System.Native and libc get the il2mono aliases above, every other .dylib its .so name, and maps
     * for the glibc sonames (libc.so.6, libdl, libm, libpthread) are added; dlopen() itself goes to
     * il2mono_dlopen, which translates the names.
     */
    private static File prepareMonoConfig(File src, File workDir) throws IOException {
        File dst = new File(workDir, "etc");
        copyTree(src, dst);
        File config = new File(dst, "mono/config");
        if (!config.isFile()) throw new IOException("Mono configuration not found in " + src);
        String text = new String(readFile(config), StandardCharsets.UTF_8)
                .replace("dll=\"System.Native\" target=\"$mono_libdir/libmono-native.dylib\"",
                        "dll=\"System.Native\" target=\"" + NATIVE_ALIAS + "\"")
                .replace("$mono_libdir/libmono-native.dylib", "libmono-native.so")
                .replace("target=\"libc.dylib\"", "target=\"" + LIBC_ALIAS + "\"")
                .replace(".dylib\"", ".so\"")
                .replace("</configuration>",
                        "\t<dllmap dll=\"libc.so.6\" target=\"" + LIBC_ALIAS + "\"/>\n"
                        + "\t<dllmap dll=\"libdl.so.2\" target=\"libdl.so\">" + DLOPEN_ENTRY + "</dllmap>\n"
                        + "\t<dllmap dll=\"dl\">" + DLOPEN_ENTRY + "</dllmap>\n"
                        + "\t<dllmap dll=\"libdl\">" + DLOPEN_ENTRY + "</dllmap>\n"
                        + "\t<dllmap dll=\"libm.so.6\" target=\"libm.so\"/>\n"
                        + "\t<dllmap dll=\"libpthread.so.0\" target=\"libc.so\"/>\n"
                        + "</configuration>");
        try (OutputStream out = new FileOutputStream(config)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
        }
        return dst;
    }

    // ---- small file helpers -------------------------------------------------------------------

    private static void listFiles(File dir, String prefix, List<String> out) {
        File[] kids = dir.listFiles();
        if (kids == null) return;
        for (File k : kids) {
            String rel = prefix + k.getName();
            if (k.isDirectory()) listFiles(k, rel + "/", out);
            else out.add(rel);
        }
    }

    private static void listAssets(AssetManager assets, String root, String prefix, List<String> out) throws IOException {
        String path = prefix.isEmpty() ? root : root + "/" + prefix.substring(0, prefix.length() - 1);
        String[] names = assets.list(path);
        if (names == null) return;
        for (String name : names) {
            String rel = prefix + name;
            String[] sub = assets.list(root + "/" + rel);
            if (sub != null && sub.length > 0) listAssets(assets, root, rel + "/", out);
            else out.add(rel);
        }
    }

    private static void copyTree(File src, File dst) throws IOException {
        if (src.isDirectory()) {
            if (!dst.isDirectory() && !dst.mkdirs()) throw new IOException("cannot create " + dst);
            File[] kids = src.listFiles();
            if (kids != null) for (File k : kids) copyTree(k, new File(dst, k.getName()));
        } else if (src.isFile()) {
            try (InputStream in = new FileInputStream(src); OutputStream out = new FileOutputStream(dst)) {
                copy(in, out);
            }
        }
    }

    private static byte[] readFile(File f) throws IOException {
        try (InputStream in = new FileInputStream(f)) {
            return readAll(in);
        }
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        copy(in, out);
        return out.toByteArray();
    }

    private static void copy(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[1 << 16];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
    }

    private static long readStamp(File f) {
        try {
            return Long.parseLong(new String(readFile(f), StandardCharsets.UTF_8).trim());
        } catch (Exception e) {
            return Long.MIN_VALUE;
        }
    }

    private static void writeStamp(File f, long value) throws IOException {
        try (OutputStream out = new FileOutputStream(f)) {
            out.write(Long.toString(value).getBytes(StandardCharsets.UTF_8));
        }
    }
}
