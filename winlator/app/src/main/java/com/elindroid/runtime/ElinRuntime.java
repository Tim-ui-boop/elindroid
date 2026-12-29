package com.elindroid.runtime;

import android.content.Context;
import android.content.SharedPreferences;

import com.winlator.core.EnvVars;
import com.winlator.core.FileUtils;
import com.winlator.core.TarCompressorUtils;
import com.winlator.core.WineRegistryEditor;
import com.winlator.xconnector.UnixSocketConfig;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Installs and configures the bundled bionic Proton runtime (imagefs_bionic + Proton 11.0-3 arm64ec
 * + FEXCore + DXVK arm64ec + AdrenoTools Vulkan wrapper).
 */
public final class ElinRuntime {
    public static final String ASSET = "elindroid/runtime.txz";
    public static final String INFO_ASSET = "elindroid/runtime-info.txt";
    private static final String MARKER = ".elindroid/installed";
    private static final String PREFIX_MARKER = ".elindroid/prefix";
    private static final String PREFIX_VERSION = "4";
    public static final String GAME_EXE = "Elin.exe";

    public interface Progress {
        void update(String text);
    }

    private ElinRuntime() {}

    public static File rootDir(Context context) {
        return new File(context.getFilesDir(), "rootfs");
    }

    public static File homeDir(Context context) {
        return new File(rootDir(context), "home/xuser");
    }

    public static File prefixDir(Context context) {
        return new File(homeDir(context), ".wine");
    }

    public static File logFile(Context context, String name) {
        File dir = new File(android.os.Environment.getExternalStoragePublicDirectory(
            android.os.Environment.DIRECTORY_DOWNLOADS), "ElinDroid/logs");
        if (!dir.isDirectory() && !dir.mkdirs()) {
            dir = new File(context.getFilesDir(), "logs");
            dir.mkdirs();
        }
        return new File(dir, name);
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences("elindroid", Context.MODE_PRIVATE);
    }

    public static File gameDir(Context context) {
        String path = prefs(context).getString("gameDir", null);
        if (path == null) return null;
        File dir = new File(path);
        return new File(dir, GAME_EXE).isFile() ? dir : null;
    }

    public static void setGameDir(Context context, File dir) {
        prefs(context).edit().putString("gameDir", dir.getAbsolutePath()).apply();
    }

    public static boolean isGfxDirect(Context context) {
        return prefs(context).getBoolean("gfxDirect", false);
    }

    public static void setGfxDirect(Context context, boolean enabled) {
        prefs(context).edit().putBoolean("gfxDirect", enabled).apply();
    }

    public static boolean useGameNativeAudio(Context context) {
        return prefs(context).getBoolean("useGameNativeAudio", true);
    }

    public static void setUseGameNativeAudio(Context context, boolean enabled) {
        prefs(context).edit().putBoolean("useGameNativeAudio", enabled).apply();
    }

    public static boolean useDxvkSarek(Context context) {
        return prefs(context).getBoolean("useDxvkSarek", false);
    }

    public static void setUseDxvkSarek(Context context, boolean enabled) {
        prefs(context).edit().putBoolean("useDxvkSarek", enabled).apply();
    }

    public static boolean useTuDebugSafe(Context context) {
        return prefs(context).getBoolean("useTuDebugSafe", true);
    }

    public static void setUseTuDebugSafe(Context context, boolean enabled) {
        prefs(context).edit().putBoolean("useTuDebugSafe", enabled).apply();
    }

    public static String resolutionMode(Context context) {
        return prefs(context).getString("resolutionMode", "auto");
    }

    public static void setResolutionMode(Context context, String mode) {
        prefs(context).edit().putString("resolutionMode", mode == null ? "auto" : mode).apply();
    }

    public static boolean isWineAudioDebug(Context context) {
        return prefs(context).getBoolean("wineAudioDebug", true);
    }

    public static void setWineAudioDebug(Context context, boolean enabled) {
        prefs(context).edit().putBoolean("wineAudioDebug", enabled).apply();
    }

    private static String info(Context context, String key) {
        try (java.io.BufferedReader in = new java.io.BufferedReader(
            new java.io.InputStreamReader(context.getAssets().open(INFO_ASSET), "UTF-8"))) {
            String line;
            while ((line = in.readLine()) != null) {
                if (line.startsWith(key + "=")) return line.substring(key.length() + 1).trim();
            }
        }
        catch (IOException e) {
            return null;
        }
        return null;
    }

    public static String bundledVersion(Context context) {
        return info(context, "version");
    }

    private static String readText(File file) {
        return file.isFile() ? FileUtils.readString(file) : null;
    }

    public static boolean isInstalled(Context context) {
        String bundled = bundledVersion(context);
        if (bundled == null) return false;
        String installed = readText(new File(rootDir(context), MARKER));
        File root = rootDir(context);
        return installed != null && installed.trim().equals(bundled)
            && new File(root, "opt/wine/bin/wine").isFile()
            && new File(root, "usr/lib/libvulkan_wrapper.so").isFile()
            && new File(root, "opt/elindroid/fex/libarm64ecfex.dll").isFile()
            && new File(root, "opt/elindroid/dxvk-sarek/system32/d3d11.dll").isFile()
            && new File(root, "usr/lib/alsa-lib/libasound_module_pcm_gamenative.so").isFile();
    }

    public static void install(final Context context, final Progress progress) throws IOException {
        final String version = bundledVersion(context);
        if (version == null) throw new IOException("runtime-info.txt missing from APK assets");
        final File root = rootDir(context);
        if (root.isDirectory()) {
            File[] entries = root.listFiles();
            if (entries != null) {
                for (File entry : entries) {
                    if (!entry.getName().equals("home")) FileUtils.delete(entry);
                }
            }
        }
        else if (!root.mkdirs()) throw new IOException("cannot create " + root);

        // If the previous runtime left an incomplete or stale prefix behind, drop it so the
        // pre-baked prefix inside runtime.txz unpacks cleanly in one pass.
        File oldPrefix = prefixDir(context);
        if (oldPrefix.isDirectory()) {
            String marker = readText(new File(root, PREFIX_MARKER));
            if (marker == null || !marker.startsWith(PREFIX_VERSION + "/")) {
                FileUtils.delete(oldPrefix);
            }
        }

        long total = 1;
        try {
            total = Math.max(1, Long.parseLong(info(context, "bytes")));
        }
        catch (NumberFormatException ignored) {}

        final long finalTotal = total;
        final long[] done = {0};
        final int[] lastPercent = {-1};
        boolean ok = TarCompressorUtils.extract(TarCompressorUtils.Type.XZ, context, ASSET, root, (file, size) -> {
            done[0] += size;
            int percent = (int) Math.min(100, done[0] * 100 / finalTotal);
            if (percent != lastPercent[0]) {
                lastPercent[0] = percent;
                progress.update("Extracting Proton runtime… " + percent + "%");
            }
            return file;
        });
        if (!ok || !new File(root, "opt/wine/bin/wine").isFile()
            || !new File(root, "usr/lib/libvulkan_wrapper.so").isFile()) {
            throw new IOException("runtime extraction failed");
        }
        // Ensure executables remain executable after extraction.
        File wineBin = new File(root, "opt/wine/bin");
        File[] bins = wineBin.listFiles();
        if (bins != null) for (File b : bins) if (b.isFile()) FileUtils.chmod(b, 0755);
        File winePreloader = new File(root, "opt/wine/lib/wine/aarch64-unix/wine-preloader");
        if (winePreloader.isFile()) FileUtils.chmod(winePreloader, 0755);
        // Ensure wine-preloader and unixlibs are executable.
        File wineUnixDir = new File(root, "opt/wine/lib/wine/aarch64-unix");
        File[] unixFiles = wineUnixDir.listFiles();
        if (unixFiles != null) for (File u : unixFiles) if (u.isFile()) FileUtils.chmod(u, 0755);
        File alsaPlugin = new File(root, "usr/lib/alsa-lib/libasound_module_pcm_android_aserver.so");
        if (alsaPlugin.isFile()) FileUtils.chmod(alsaPlugin, 0755);
        File gnAudioPlugin = new File(root, "usr/lib/alsa-lib/libasound_module_pcm_gamenative.so");
        if (gnAudioPlugin.isFile()) FileUtils.chmod(gnAudioPlugin, 0755);
        File usrLib = new File(root, "usr/lib");
        File[] libs = usrLib.listFiles();
        if (libs != null) for (File l : libs) if (l.isFile() && l.getName().contains(".so")) FileUtils.chmod(l, 0755);

        File marker = new File(root, MARKER);
        marker.getParentFile().mkdirs();
        FileUtils.writeString(marker, version + "\n");
        if (DriverManager.hasDriver(context)) {
            progress.update("Installing graphics driver…");
            DriverManager.install(context);
        }
        progress.update("Preparing Proton prefix… (first start takes a minute)");
        setupPrefix(context, progress);
    }

    public static boolean isPrefixReady(Context context) {
        String bundled = bundledVersion(context);
        if (bundled == null) return false;
        String marker = readText(new File(rootDir(context), PREFIX_MARKER));
        File prefix = prefixDir(context);
        return marker != null && marker.trim().equals(PREFIX_VERSION + "/" + bundled)
            && isPrefixValid(prefix);
    }

    /** Configures the pre-baked Wine prefix (or falls back to wineboot -i if missing). */
    public static void setupPrefix(Context context, Progress progress) throws IOException {
        File root = rootDir(context);
        File prefix = prefixDir(context);
        if (!isPrefixValid(prefix)) {
            FileUtils.delete(prefix);
            prefix.mkdirs();
            progress.update("Initialising Proton (wineboot)…");
            EnvVars env = guestEnv(context);
            env.put("WINEDLLOVERRIDES", "mscoree,mshtml=d");
            env.remove("DISPLAY");
            new File(root, "tmp/shm").mkdirs();
            new File(root, "usr/tmp").mkdirs();
            File log = logFile(context, "wineboot.log");
            String wine = root + "/opt/wine/bin/wine";
            String wineserver = root + "/opt/wine/bin/wineserver";
            int status = run(env, root, log, 300, wine, "wineboot", "-i");
            run(env, root, null, 60, wineserver, "-w");
            if (status != 0 || !new File(prefix, "system.reg").isFile()) {
                throw new IOException("wineboot failed (status " + status + "), see Download/ElinDroid/logs/wineboot.log");
            }
        }
        // Pre-seed DOS device symlinks and drive configuration right after unpack.
        // Only fall back to wineboot -i if the pre-baked prefix is somehow missing.
        progress.update("Configuring Proton, FEXCore & DXVK…");
        configurePrefix(context);
        File marker = new File(root, PREFIX_MARKER);
        marker.getParentFile().mkdirs();
        FileUtils.writeString(marker, PREFIX_VERSION + "/" + bundledVersion(context) + "\n");
    }

    private static boolean isPrefixValid(File prefix) {
        return new File(prefix, "system.reg").isFile()
            && new File(prefix, "drive_c/windows/system32").isDirectory()
            && new File(prefix, "drive_c/windows/system32/kernel32.dll").exists()
            && new File(prefix, "drive_c/windows/system32/winedevice.exe").exists();
    }

    private static int run(EnvVars env, File workDir, File log, int timeoutSeconds, String... command) throws IOException {
        ProcessBuilder builder = new ProcessBuilder(command).directory(workDir).redirectErrorStream(true);
        if (log != null) builder.redirectOutput(log);
        else builder.redirectOutput(new File("/dev/null"));
        Map<String, String> environment = builder.environment();
        for (String name : env) environment.put(name, env.get(name));
        Process process = builder.start();
        try {
            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                return -1;
            }
            return process.exitValue();
        }
        catch (InterruptedException e) {
            process.destroyForcibly();
            Thread.currentThread().interrupt();
            return -1;
        }
    }

    private static void copyFile(File src, File dst) throws IOException {
        dst.getParentFile().mkdirs();
        if (FileUtils.isSymlink(dst) || dst.isFile()) dst.delete();
        if (!FileUtils.copy(src, dst)) throw new IOException("cannot copy " + src.getName());
    }

    private static void syncDxvkDlls(File root, File prefix, boolean useSarek) throws IOException {
        File windows = new File(prefix, "drive_c/windows");
        File sys32 = new File(windows, "system32");
        File syswow64 = new File(windows, "syswow64");
        sys32.mkdirs();
        syswow64.mkdirs();
        File dxvk = new File(root, useSarek ? "opt/elindroid/dxvk-sarek" : "opt/elindroid/dxvk");
        if (!dxvk.isDirectory()) dxvk = new File(root, "opt/elindroid/dxvk");
        for (String dll : new String[]{"d3d11", "dxgi", "d3d10core", "d3d9", "d3d8"}) {
            File f = new File(dxvk, "system32/" + dll + ".dll");
            File dst = new File(sys32, dll + ".dll");
            if (f.isFile() && (!dst.isFile() || dst.length() != f.length())) copyFile(f, dst);
            File f32 = new File(dxvk, "syswow64/" + dll + ".dll");
            File dst32 = new File(syswow64, dll + ".dll");
            if (f32.isFile() && (!dst32.isFile() || dst32.length() != f32.length())) copyFile(f32, dst32);
        }
    }

    static void configurePrefix(Context context) throws IOException {
        File root = rootDir(context);
        File prefix = prefixDir(context);
        File windows = new File(prefix, "drive_c/windows");
        File sys32 = new File(windows, "system32");
        File syswow64 = new File(windows, "syswow64");
        sys32.mkdirs();
        syswow64.mkdirs();

        // Ensure proton/ntsync shm files from older layouts don't linger.
        File shm = new File(root, "tmp/shm");
        if (shm.isDirectory()) FileUtils.clear(shm);

        refreshDrives(context);

        // Ensure symlinks/directories exist for Wine; pre-check wine.inf timestamp is disabled.
        File prebakedFex = new File(sys32, "libarm64ecfex.dll");
        if (!prebakedFex.isFile()) {
            // FEXCore arm64ec emulator DLLs.
            File fexDir = new File(root, "opt/elindroid/fex");
            for (String dll : new String[]{"libarm64ecfex.dll", "libwow64fex.dll"}) {
                File f = new File(fexDir, dll);
                if (!f.isFile()) throw new IOException("runtime is missing " + dll);
                copyFile(f, new File(sys32, dll));
            }
        }

        // DXVK arm64ec: 64-bit for Elin, 32-bit for helpers (skip copying if already pre-baked and same size).
        syncDxvkDlls(root, prefix, useDxvkSarek(context));

        FileUtils.writeString(new File(prefix, ".update-timestamp"), "disable\n");

        File[] userDirs = new File(prefix, "drive_c/users").listFiles();
        if (userDirs != null) {
            for (File u : userDirs) {
                if (!u.isDirectory()) continue;
                File[] entries = u.listFiles();
                if (entries != null) {
                    for (File file : entries) {
                        if (FileUtils.isSymlink(file)) {
                            file.delete();
                            file.mkdirs();
                        }
                    }
                }
            }
        }

        applyRegistryOverrides(prefix);
    }

    private static void applyRegistryOverrides(File prefix) {
        File userReg = new File(prefix, "user.reg");
        try (WineRegistryEditor user = new WineRegistryEditor(userReg)) {
            for (String dll : new String[]{"d3d11", "dxgi", "d3d10core", "d3d9", "d3d8"}) {
                user.setStringValue("Software\\Wine\\DllOverrides", dll, "native,builtin");
            }
            user.setStringValue("Software\\Wine\\DllOverrides", "dsound", "builtin");
            user.setStringValue("Software\\Wine\\DllOverrides", "mmdevapi", "builtin");
            user.setStringValue("Software\\Wine\\DllOverrides", "winepulse", "");
            user.setStringValue("Software\\Wine\\Drivers", "Audio", "alsa");
            user.setStringValue("Software\\Wine\\Drivers", "Graphics", "x11");
            user.setStringValue("Software\\Wine\\X11 Driver", "Decorated", "N");
            user.setDwordValue("Software\\Wine\\X11 Driver", "ScreenDepth", 32);
            user.setStringValue("Software\\Wine\\DllOverrides", "libarm64ecfex", "native,builtin");
            user.setStringValue("Software\\Wine\\DllOverrides", "libwow64fex", "native,builtin");
        }
        catch (Exception ignored) {}

        // Note: Wine 11 reads the ARM64EC/WoW64 emulator DLL name from HODLL /
        // Software\Microsoft\Wow64\amd64|x86 (already baked in prefixPack; ensure it stays set).
        File systemReg = new File(prefix, "system.reg");
        try (WineRegistryEditor sys = new WineRegistryEditor(systemReg)) {
            sys.setStringValue("Software\\Microsoft\\Wow64\\amd64", null, "libarm64ecfex.dll");
            sys.setStringValue("Software\\Microsoft\\Wow64\\x86", null, "libwow64fex.dll");
            sys.setStringValue("Software\\Wine\\Drivers", "Audio", "alsa");
            sys.setStringValue("Software\\Wine\\Drivers", "Graphics", "x11");
            sys.setStringValue("Software\\Wine\\DllOverrides", "dsound", "builtin");
            sys.setStringValue("Software\\Wine\\DllOverrides", "mmdevapi", "builtin");
            sys.setStringValue("Software\\Wine\\DllOverrides", "winepulse", "");
        }
        catch (Exception ignored) {}
    }

    /** Drive letters: C: prefix, Z: rootfs, D: Downloads, E: game folder. */
    public static void refreshDrives(Context context) {
        File dosdevices = new File(prefixDir(context), "dosdevices");
        dosdevices.mkdirs();
        File[] files = dosdevices.listFiles();
        if (files != null) for (File file : files) if (file.getName().matches("[a-z]:{1,2}")) file.delete();
        FileUtils.symlink("../drive_c", dosdevices.getPath() + "/c:");
        FileUtils.symlink("../../../../", dosdevices.getPath() + "/z:");
        FileUtils.symlink("/storage/emulated/0/Download", dosdevices.getPath() + "/d:");
        File game = gameDir(context);
        if (game != null) FileUtils.symlink(game.getAbsolutePath(), dosdevices.getPath() + "/e:");
    }

    /** Where the game writes saves/config. Elin uses its own folder next to Elin.exe. */
    public static File gameSaveDir(Context context) {
        File game = gameDir(context);
        return game == null ? null : new File(game, "User");
    }

    public static String screenSize(android.app.Activity activity) {
        String mode = resolutionMode(activity);
        if ("1280x720".equals(mode) || "1600x900".equals(mode) || "1600x720".equals(mode) || "1920x1080".equals(mode)) {
            return mode;
        }
        android.util.DisplayMetrics metrics = new android.util.DisplayMetrics();
        activity.getWindowManager().getDefaultDisplay().getRealMetrics(metrics);
        int nativeW = Math.max(metrics.widthPixels, metrics.heightPixels);
        int nativeH = Math.min(metrics.widthPixels, metrics.heightPixels);
        // Cap height at 720p while keeping the phone's aspect ratio (e.g. 2408x1080 -> 1600x720)
        // Rounding down ensures the virtual screen never exceeds the physical aspect after cutout inset.
        if (nativeH > 720) {
            int h = 720;
            int w = (int) (nativeW * (720f / nativeH));
            w = w & ~7;
            if (w < 1280) w = 1280;
            return w + "x" + h;
        }
        return nativeW + "x" + nativeH;
    }

    public static boolean isGameNativeAudioAvailable(Context context) {
        File root = rootDir(context);
        return new File(root, "usr/lib/alsa-lib/libasound_module_pcm_gamenative.so").isFile()
            && new File(root, "usr/share/alsa/gamenative.conf").isFile();
    }

    public static String[] guestCommand(String screenSize, String dosDir, String program, String... args) {
        List<String> cmd = new ArrayList<>();
        cmd.add("wine");
        cmd.add("explorer");
        cmd.add("/desktop=nogui," + screenSize);
        cmd.add(program);
        if (args != null) {
            for (String arg : args) {
                if (arg != null && !arg.isEmpty()) cmd.add(arg);
            }
        }
        return cmd.toArray(new String[0]);
    }

    /** Environment for bionic Proton 11.0-3 (arm64ec) + FEXCore + AdrenoTools Vulkan wrapper. */
    public static EnvVars guestEnv(Context context) {
        String root = rootDir(context).getPath();
        String wineDir = root + "/opt/wine";
        String driverPath = DriverManager.driverDir(context).getPath() + "/";
        String driverName = DriverManager.driverLibraryName(context);
        EnvVars env = new EnvVars();

        env.put("HOME", root + "/home/xuser");
        env.put("USER", "xuser");
        env.put("TMPDIR", root + "/usr/tmp");
        env.put("DISPLAY", ":0");
        env.put("LC_ALL", "C.UTF-8");
        env.put("PREFIX", root + "/usr");
        env.put("PATH", wineDir + "/bin:" + root + "/usr/bin:/system/bin");
        env.put("LD_LIBRARY_PATH", root + "/usr/lib:/system/lib64:" + wineDir + "/lib");

        // Preload libandroid-sysvshm.so so X11 MIT-SHM works across bionic processes.
        File sysvShm = new File(root, "usr/lib/libandroid-sysvshm.so");
        if (sysvShm.isFile()) {
            env.put("LD_PRELOAD", sysvShm.getPath());
        }

        // X11 / SysVSHM / ALSA IPC sockets.
        env.put("ANDROID_SYSVSHM_SERVER", root + UnixSocketConfig.SYSVSHM_SERVER_PATH);
        boolean gnAudio = useGameNativeAudio(context) && isGameNativeAudioAvailable(context);
        if (gnAudio) {
            // Direct AAudio ALSA ioplug plugin (no daemon, no socket, no android_aserver).
            env.put("ALSA_CONFIG_PATH", root + "/usr/share/alsa/alsa.conf:" + root + "/usr/share/alsa/gamenative.conf");
            // Disable per-write shim stdout logging (GNAUDIO_ALSA_DEBUG=1 flooded elin.log with
            // 35,000+ lines at ~100/s) and disable Wine trace+mmdevapi spam for smooth audio.
            // Use default AAudio usage/buffer (GNAUDIO_LOW_LATENCY off) for stability on Adreno 710.
        }
        else {
            env.put("ANDROID_ALSA_SERVER", root + UnixSocketConfig.ALSA_SERVER_PATH);
            env.put("ANDROID_ASERVER_USE_SHM", "true");
            env.put("ALSA_CONFIG_PATH", root + "/usr/share/alsa/alsa.conf:" + root + "/usr/etc/alsa/conf.d/android_aserver.conf");
        }
        env.put("ALSA_PLUGIN_DIR", root + "/usr/lib/alsa-lib");

        // Fonts, XDG, and TLS certs (Android 14 APEX cert store isn't scanned by Wine).
        env.put("FONTCONFIG_PATH", root + "/usr/etc/fonts");
        env.put("XDG_DATA_DIRS", root + "/usr/share");
        env.put("XDG_CONFIG_DIRS", root + "/usr/etc/xdg");
        env.put("SSL_CERT_DIR", root + "/usr/etc/tls/certs");
        env.put("WINE_ADDITIONAL_CERTS_DIR", root + "/usr/etc/tls/cert.pem");

        // Proton / Wine 11.0-3 arm64ec settings.
        env.put("WINEPREFIX", root + "/home/xuser/.wine");
        env.put("WINEDLLPATH", wineDir + "/lib/wine");
        env.put("WINE_NO_DUPLICATE_EXPLORER", "1");
        env.put("WINE_DISABLE_FULLSCREEN_HACK", "1");
        env.put("WINE_X11FORCEGLX", "1");
        env.put("WINE_GST_NO_GL", "1");
        env.put("WINE_NEW_NDIS", "1");
        // Disabled ntsync for A/B stability test (userspace ntsync-android v0.2.0 is experimental
        // and may deadlock during Unity/DXVK init). Also removed WINEVMEMMAXSIZE=100 (100 MB single-alloc cap).
        env.put("PROTON_NO_NTSYNC", "1");

        // Also tell Proton/Wine which ARM64EC/WoW64 emulator DLLs to load.
        env.put("HODLL", "libarm64ecfex.dll");
        env.put("HODLL64", "libarm64ecfex.dll");

        // FEXCore tuning for Unity/Mono games.
        env.put("FEX_TSOENABLED", "1");
        env.put("FEX_HALFBARRIERTSOENABLED", "1");
        env.put("FEX_VECTORTSOENABLED", "0");
        env.put("FEX_MEMCPYSETTSOENABLED", "0");
        env.put("FEX_X87REDUCEDPRECISION", "0");
        env.put("FEX_MULTIBLOCK", "1");
        env.put("FEX_MAXINST", "5000");
        env.put("FEX_SMALLTSCSCALE", "1");
        env.put("FEX_SMCCHECKS", "mtrack");
        env.put("FEX_VOLATILEMETADATA", "1");
        env.put("FEX_MONOHACKS", "1");

        // Bionic Vulkan wrapper + AdrenoTools Turnip driver.
        String wrapperIcd = root + "/usr/share/vulkan/icd.d/wrapper_icd.aarch64.json";
        env.put("VK_ICD_FILENAMES", wrapperIcd);
        env.put("VK_DRIVER_FILES", wrapperIcd);
        env.put("VK_LAYER_PATH", root + "/usr/share/vulkan/implicit_layer.d");
        env.put("ADRENOTOOLS_DRIVER_PATH", driverPath);
        env.put("ADRENOTOOLS_HOOKS_PATH", root + "/usr/lib");
        env.put("ADRENOTOOLS_DRIVER_NAME", driverName);
        env.put("MESA_VK_WSI_PRESENT_MODE", "mailbox");
        // Adreno 710/720/722 Turnip (Vauzi) recommends sysmem + nolrz + WRAPPER_BLIT=1.
        // Allow toggling off sysmem/nolrz to A/B test UI stencil/mask rendering on the Title menu.
        env.put("TU_DEBUG", useTuDebugSafe(context) ? "sysmem,noconform,nolrz" : "noconform");
        env.put("WRAPPER_BLIT", "1");

        // DXVK
        env.put("DXVK_LOG_LEVEL", "info");
        // Leave DXVK_HUD unset: Turnip A710/A8xx notes warn HUD overlays can cause black artifacts.
        // Frame counts are logged by GuestScreen's heartbeat instead.
        env.put("DXVK_STATE_CACHE_PATH", "Z:\\home\\xuser\\.cache");
        env.put("DXVK_CONFIG_FILE", "Z:\\home\\xuser\\.config\\dxvk.conf");
        // Prevent Wine from loading winepulse.so (no PulseAudio daemon runs).
        env.put("WINEDLLOVERRIDES", "winepulse=d");
        File dxvkLogDir = new File(android.os.Environment.getExternalStoragePublicDirectory(
            android.os.Environment.DIRECTORY_DOWNLOADS), "ElinDroid/logs");
        if (dxvkLogDir.isDirectory() || dxvkLogDir.mkdirs()) {
            env.put("DXVK_LOG_PATH", "D:\\ElinDroid\\logs");
        }
        else {
            env.put("DXVK_LOG_PATH", "Z:\\home\\xuser\\.config\\dxvk-logs");
        }
        // Keep diagnostics focused on Vulkan/X11/errors without flooding external storage.
        // Do NOT enable trace+mmdevapi: it prints ~100 lines/s on the audio thread and starves
        // gamenative-audio's 20 ms AAudio buffer (causing crackling/slowness).
        String wineDebug = "err+module,err+file,err+seh,err+vulkan,err+winediag,warn+vulkan";
        if (isWineAudioDebug(context)) {
            wineDebug += ",warn+alsa,err+alsa,err+mmdevapi,err+dsound";
        }
        env.put("WINEDEBUG", wineDebug);
        return env;
    }

    /** Called before each launch: fresh tmp dir, driver check, drive letters, and FEX/DXVK DLLs. */
    public static void prepareSession(Context context) throws IOException {
        File root = rootDir(context);
        File tmp = new File(root, "tmp");
        FileUtils.clear(tmp);
        tmp.mkdirs();
        new File(tmp, "shm").mkdirs();
        File usrTmp = new File(root, "usr/tmp");
        FileUtils.clear(usrTmp);
        usrTmp.mkdirs();
        File config = new File(root, "home/xuser/.config");
        config.mkdirs();
        new File(root, "home/xuser/.cache").mkdirs();
        // Tune DXVK for 8-core Snapdragon 6 Gen 1 (4x A78 + 4x A55) and avoid GPL linking stalls on Turnip A710/wrapper.
        String dxvkConf = "d3d11.constantBufferRangeCheck = True\n"
            + "dxvk.numCompilerThreads = 4\n"
            + "dxvk.enableGraphicsPipelineLibrary = False\n";
        FileUtils.writeString(new File(config, "dxvk.conf"), dxvkConf);
        new File(config, "dxvk-logs").mkdirs();
        if (DriverManager.hasDriver(context) && !DriverManager.isInstalled(context)) DriverManager.install(context);
        refreshDrives(context);
        syncDxvkDlls(root, prefixDir(context), useDxvkSarek(context));
        // Ensure existing prefixes pick up audio/DLL registry fixes without requiring a prefix reset.
        applyRegistryOverrides(prefixDir(context));
    }
}
