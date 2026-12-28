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
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Installs and configures the bundled runtime (rootfs + Wine 9.2 + Box64 + DXVK + Turnip).
 * Modelled on D2Android's D2Runtime (MIT), reduced to what a single-game launcher needs.
 */
public final class ElinRuntime {
    public static final String ASSET = "elindroid/runtime.txz";
    public static final String INFO_ASSET = "elindroid/runtime-info.txt";
    private static final String MARKER = ".elindroid/installed";
    private static final String PREFIX_MARKER = ".elindroid/prefix";
    private static final String PREFIX_VERSION = "1";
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

    public static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences("elindroid", Context.MODE_PRIVATE);
    }

    /** The imported game folder, or null. */
    public static File gameDir(Context context) {
        String path = prefs(context).getString("game_dir", null);
        File dir = path == null ? null : new File(path);
        return dir != null && new File(dir, GAME_EXE).isFile() ? dir : null;
    }

    public static void setGameDir(Context context, File dir) {
        prefs(context).edit().putString("game_dir", dir == null ? null : dir.getAbsolutePath()).apply();
    }

    private static String info(Context context, String key) {
        try (java.io.InputStream in = context.getAssets().open(INFO_ASSET);
             java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(in))) {
            String line;
            while ((line = r.readLine()) != null) {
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
        return installed != null && installed.trim().equals(bundled)
            && new File(rootDir(context), "usr/local/bin/box64").isFile()
            && new File(rootDir(context), "opt/wine/bin/wine").isFile();
    }

    public static void install(final Context context, final Progress progress) throws IOException {
        final String version = bundledVersion(context);
        if (version == null) throw new IOException("runtime-info.txt missing from APK assets");
        final File root = rootDir(context);
        if (root.isDirectory()) {
            File[] entries = root.listFiles();
            if (entries != null) for (File entry : entries) if (!entry.getName().equals("home")) FileUtils.delete(entry);
        }
        else if (!root.mkdirs()) throw new IOException("cannot create " + root);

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
                progress.update("Extracting runtime… " + percent + "%");
            }
            return file;
        });
        if (!ok || !new File(root, "usr/local/bin/box64").isFile()) {
            throw new IOException("runtime extraction failed");
        }
        File marker = new File(root, MARKER);
        marker.getParentFile().mkdirs();
        FileUtils.writeString(marker, version + "\n");
        if (DriverManager.hasDriver(context)) {
            progress.update("Installing graphics driver…");
            DriverManager.install(context);
        }
        progress.update("Preparing Wine prefix… (first start takes a minute)");
        setupPrefix(context, progress);
    }

    public static boolean isPrefixReady(Context context) {
        String bundled = bundledVersion(context);
        if (bundled == null) return false;
        String marker = readText(new File(rootDir(context), PREFIX_MARKER));
        return marker != null && marker.trim().equals(PREFIX_VERSION + "/" + bundled)
            && new File(prefixDir(context), "system.reg").isFile();
    }

    /** Creates the Wine prefix on first run and configures it for DXVK + the ALSA audio path. */
    public static void setupPrefix(Context context, Progress progress) throws IOException {
        File root = rootDir(context);
        File prefix = prefixDir(context);
        EnvVars env = guestEnv(context);
        if (!new File(prefix, "system.reg").isFile()) {
            FileUtils.delete(prefix);
            progress.update("Initialising Wine (wineboot)…");
            env.put("WINEDLLOVERRIDES", "mscoree,mshtml=d");
            env.remove("DISPLAY");
            new File(root, "tmp/shm").mkdirs();
            File log = logFile(context, "wineboot.log");
            String box64 = root + "/usr/local/bin/box64";
            int status = run(env, root, log, 600, box64, root + "/opt/wine/bin/wine", "wineboot", "-i");
            run(env, root, null, 60, box64, root + "/opt/wine/bin/wineserver", "-w");
            if (status != 0 || !new File(prefix, "system.reg").isFile()) {
                throw new IOException("wineboot failed (status " + status + "), see logs/wineboot.log");
            }
        }
        progress.update("Configuring Wine…");
        configurePrefix(context);
        File marker = new File(root, PREFIX_MARKER);
        marker.getParentFile().mkdirs();
        FileUtils.writeString(marker, PREFIX_VERSION + "/" + bundledVersion(context) + "\n");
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

    static void configurePrefix(Context context) throws IOException {
        File root = rootDir(context);
        File prefix = prefixDir(context);
        File windows = new File(prefix, "drive_c/windows");

        refreshDrives(context);

        // DXVK: 64-bit for the game, 32-bit for helpers.
        File dxvk = new File(root, "opt/elindroid/dxvk");
        for (String dll : new String[]{"d3d11", "dxgi", "d3d10core"}) {
            File f = new File(dxvk, "system32/" + dll + ".dll");
            if (f.isFile()) copyFile(f, new File(windows, "system32/" + dll + ".dll"));
            File f32 = new File(dxvk, "syswow64/" + dll + ".dll");
            if (f32.isFile()) copyFile(f32, new File(windows, "syswow64/" + dll + ".dll"));
        }

        File winhandler = new File(root, "opt/elindroid/winhandler.exe");
        if (!winhandler.isFile()) throw new IOException("runtime is missing winhandler.exe");
        copyFile(winhandler, new File(windows, "winhandler.exe"));

        FileUtils.writeString(new File(prefix, ".update-timestamp"), "disable\n");

        File[] userFiles = new File(prefix, "drive_c/users/xuser").listFiles();
        if (userFiles != null) {
            for (File file : userFiles) {
                if (FileUtils.isSymlink(file)) {
                    file.delete();
                    file.mkdirs();
                }
            }
        }

        try (WineRegistryEditor user = new WineRegistryEditor(new File(prefix, "user.reg"))) {
            for (String dll : new String[]{"d3d11", "dxgi", "d3d10core"}) {
                user.setStringValue("Software\\Wine\\DllOverrides", dll, "native,builtin");
            }
            user.setStringValue("Software\\Wine\\DllOverrides", "dsound", "builtin");
            user.setStringValue("Software\\Wine\\Drivers", "Audio", "alsa");
            user.setStringValue("Software\\Wine\\Drivers", "Graphics", "x11");
            user.setStringValue("Software\\Wine\\X11 Driver", "Decorated", "N");
            user.setDwordValue("Software\\Wine\\X11 Driver", "ScreenDepth", 32);
        }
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
        android.util.DisplayMetrics metrics = new android.util.DisplayMetrics();
        activity.getWindowManager().getDefaultDisplay().getRealMetrics(metrics);
        int width = Math.max(metrics.widthPixels, metrics.heightPixels);
        int height = Math.min(metrics.widthPixels, metrics.heightPixels);
        return width + "x" + height;
    }

    public static String[] guestCommand(String screenSize, String dosDir, String program, String... args) {
        java.util.List<String> cmd = new java.util.ArrayList<>();
        cmd.add("wine");
        cmd.add("explorer");
        cmd.add("/desktop=nogui," + screenSize);
        cmd.add("C:\\windows\\winhandler.exe");
        cmd.add("/dir");
        cmd.add(dosDir);
        cmd.add(program);
        if (args != null) {
            for (String arg : args) {
                if (arg != null && !arg.isEmpty()) cmd.add(arg);
            }
        }
        return cmd.toArray(new String[0]);
    }

    /** Environment for the Box64 → Wine process. Tuned for a Unity game. */
    public static EnvVars guestEnv(Context context) {
        String root = rootDir(context).getPath();
        EnvVars env = new EnvVars();

        env.put("HOME", root + "/home/xuser");
        env.put("USER", "xuser");
        env.put("TMPDIR", root + "/tmp");
        env.put("DISPLAY", ":0");
        env.put("LC_ALL", "en_US.UTF-8");
        env.put("PATH", root + "/opt/wine/bin:" + root + "/usr/local/bin:" + root + "/usr/bin");
        env.put("LD_LIBRARY_PATH", root + "/usr/lib:" + root + "/usr/lib/aarch64-linux-gnu:" + root + "/usr/lib/x86_64-linux-gnu");

        env.put("ANDROID_SYSVSHM_SERVER", root + UnixSocketConfig.SYSVSHM_SERVER_PATH);
        env.put("ANDROID_ALSA_SERVER", root + UnixSocketConfig.ALSA_SERVER_PATH);
        env.put("ANDROID_ASERVER_USE_SHM", "true");
        env.put("ALSA_CONFIG_PATH", root + "/opt/elindroid/alsa.conf");

        // Box64: Unity games need the real x87 behaviour and strong memory emulation.
        env.put("BOX64_LD_LIBRARY_PATH", root + "/lib/x86_64-linux-gnu");
        env.put("BOX64_NOBANNER", "1");
        env.put("BOX64_DYNAREC", "1");
        env.put("BOX64_DYNAREC_SAFEFLAGS", "2");
        env.put("BOX64_DYNAREC_FASTNAN", "0");
        env.put("BOX64_DYNAREC_FASTROUND", "0");
        env.put("BOX64_DYNAREC_X87DOUBLE", "1");
        env.put("BOX64_DYNAREC_BIGBLOCK", "0");
        env.put("BOX64_DYNAREC_STRONGMEM", "2");
        env.put("BOX64_DYNAREC_WAIT", "1");
        env.put("BOX64_IGNOREGLOBALS", "0");
        env.put("BOX64_DLLMAP", "");
        env.put("BOX64_MMAP32BIT", "1");
        env.put("BOX64_JITGDB", "0");
        env.put("BOX64_UNITYPLAYER", "1");
        env.put("BOX64_EXIT", "0");
        env.put("BOX64_SSE_FLUSHTO0", "0");
        env.put("BOX64_X87_DOUBLE80", "1");
        env.put("BOX64_DLSYM_ERROR", "0");

        // Vulkan / Turnip
        env.put("VK_ICD_FILENAMES", root + "/usr/share/vulkan/icd.d/freedreno_icd.aarch64.json");
        env.put("VK_DRIVER_FILES", root + "/usr/share/vulkan/icd.d/freedreno_icd.aarch64.json");
        env.put("MESA_VK_WSI_PRESENT_MODE", "mailbox");
        env.put("MESA_VK_WSI_NATIVE_MEM_IMPORTED", "1");
        env.put("TU_DEBUG", "noconform");
        env.put("vblank_mode", "0");
        env.put("MESA_GL_VERSION_OVERRIDE", "4.6");

        // DXVK
        env.put("DXVK_LOG_LEVEL", "warn");
        env.put("DXVK_STATE_CACHE_PATH", "Z:\\home\\xuser\\.cache");
        env.put("DXVK_CONFIG_FILE", "Z:\\home\\xuser\\.config\\dxvk.conf");
        File dxvkLogDir = new File(android.os.Environment.getExternalStoragePublicDirectory(
            android.os.Environment.DIRECTORY_DOWNLOADS), "ElinDroid/logs");
        if (dxvkLogDir.isDirectory() || dxvkLogDir.mkdirs()) {
            env.put("DXVK_LOG_PATH", "D:\\ElinDroid\\logs");
        }
        else {
            env.put("DXVK_LOG_PATH", "Z:\\home\\xuser\\.config\\dxvk-logs");
        }
        env.put("WINEDEBUG", "err+module,err+vulkan,err+winediag");
        env.put("WINEPREFIX", root + "/home/xuser/.wine");
        return env;
    }

    /** Called before each launch: fresh tmp dir, the driver, and the drive letters. */
    public static void prepareSession(Context context) throws IOException {
        File root = rootDir(context);
        File tmp = new File(root, "tmp");
        FileUtils.clear(tmp);
        tmp.mkdirs();
        new File(tmp, "shm").mkdirs();
        File config = new File(root, "home/xuser/.config");
        config.mkdirs();
        new File(root, "home/xuser/.cache").mkdirs();
        FileUtils.writeString(new File(config, "dxvk.conf"), "d3d11.constantBufferRangeCheck = \"True\"\n");
        new File(config, "dxvk-logs").mkdirs();
        if (DriverManager.hasDriver(context) && !DriverManager.isInstalled(context)) DriverManager.install(context);
        refreshDrives(context);
    }
}
