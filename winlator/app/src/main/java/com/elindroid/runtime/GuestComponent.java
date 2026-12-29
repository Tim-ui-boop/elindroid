package com.elindroid.runtime;

import android.os.Handler;
import android.os.Looper;
import android.os.Process;

import com.winlator.core.Callback;
import com.winlator.core.EnvVars;
import com.winlator.core.ProcessHelper;
import com.winlator.xenvironment.EnvironmentComponent;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * Runs the guest command directly via bionic Proton/Wine (arm64ec + FEXCore, no Box64)
 * and reports when it ends.
 */
public class GuestComponent extends EnvironmentComponent {
    private final File rootDir;
    private final File workDir;
    private final String[] guestCommand;
    private final EnvVars envVars;
    private final Callback<Integer> terminationCallback;
    private final File outputFile;

    private static volatile int pid = -1;
    private static volatile boolean ended;

    public GuestComponent(File rootDir, File workDir, String[] guestCommand, EnvVars envVars, Callback<Integer> terminationCallback, File outputFile) {
        this.rootDir = rootDir;
        this.workDir = workDir != null ? workDir : rootDir;
        this.guestCommand = guestCommand;
        this.envVars = envVars;
        this.terminationCallback = terminationCallback;
        this.outputFile = outputFile;
    }

    public static boolean running() {
        return pid != -1 && !ended;
    }

    /** Kills every process still running inside the rootfs (Wine, wineserver, the game). */
    public static void endGuests(File rootfs) {
        if (rootfs == null) {
            ended = true;
            pid = -1;
            return;
        }
        String rootPath = rootfs.getPath();
        List<Integer> signaled = collectGuestPids(rootPath);
        for (int p : signaled) {
            try {
                Process.sendSignal(p, android.system.OsConstants.SIGTERM);
            }
            catch (Exception ignored) {}
        }
        if (!signaled.isEmpty()) {
            long deadline = System.currentTimeMillis() + 500L;
            while (System.currentTimeMillis() < deadline) {
                try {
                    Thread.sleep(50L);
                }
                catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
                if (collectGuestPids(rootPath).isEmpty()) break;
            }
            for (int p : collectGuestPids(rootPath)) {
                try {
                    Process.sendSignal(p, android.system.OsConstants.SIGKILL);
                }
                catch (Exception ignored) {}
            }
        }
        ended = true;
        pid = -1;
    }

    private static List<Integer> collectGuestPids(String rootPath) {
        List<Integer> result = new ArrayList<>();
        for (ProcessHelper.PStat p : ProcessHelper.getChildProcesses()) {
            String cmdline = null;
            try (BufferedReader in = new BufferedReader(new FileReader("/proc/" + p.pid + "/cmdline"))) {
                StringBuilder sb = new StringBuilder();
                int c;
                while ((c = in.read()) != -1 && c != 0) sb.append((char) c);
                cmdline = sb.toString();
            }
            catch (Exception ignored) {}
            if (cmdline != null && (cmdline.startsWith(rootPath) || cmdline.contains(".exe"))) {
                result.add(p.pid);
            }
        }
        return result;
    }

    @Override
    public void start() {
        final Handler handler = new Handler(Looper.getMainLooper());
        new File(rootDir, "tmp/shm").mkdirs();
        new File(rootDir, "usr/tmp").mkdirs();
        List<String> argv = new ArrayList<>(Arrays.asList(guestCommand));
        if (!argv.isEmpty() && !argv.get(0).startsWith("/")) {
            argv.set(0, rootDir.getPath() + "/opt/wine/bin/" + argv.get(0));
        }
        if (outputFile != null) {
            String ts = new java.text.SimpleDateFormat("HH:mm:ss.SSS", java.util.Locale.ROOT).format(new java.util.Date());
            try (FileWriter w = new FileWriter(outputFile, true)) {
                w.write("[elindroid " + ts + "] start " + new java.util.Date() + "\n");
                w.write("[elindroid " + ts + "] argv: " + argv + "\n");
                w.write("[elindroid " + ts + "] VK_ICD_FILENAMES=" + envVars.get("VK_ICD_FILENAMES") + "\n");
                w.write("[elindroid " + ts + "] ADRENOTOOLS_DRIVER_PATH=" + envVars.get("ADRENOTOOLS_DRIVER_PATH") + "\n");
                w.write("[elindroid " + ts + "] ADRENOTOOLS_DRIVER_NAME=" + envVars.get("ADRENOTOOLS_DRIVER_NAME") + "\n");
                w.write("[elindroid " + ts + "] ADRENOTOOLS_HOOKS_PATH=" + envVars.get("ADRENOTOOLS_HOOKS_PATH") + "\n");
                w.write("[elindroid " + ts + "] PROTON_NO_NTSYNC=" + envVars.get("PROTON_NO_NTSYNC")
                    + " TU_DEBUG=" + envVars.get("TU_DEBUG")
                    + " WRAPPER_BLIT=" + envVars.get("WRAPPER_BLIT")
                    + " DXVK_LOG_LEVEL=" + envVars.get("DXVK_LOG_LEVEL")
                    + " DXVK_LOG_PATH=" + envVars.get("DXVK_LOG_PATH")
                    + " WINEDEBUG=" + envVars.get("WINEDEBUG") + "\n");
                w.write("[elindroid " + ts + "] LD_PRELOAD=" + envVars.get("LD_PRELOAD")
                    + " ANDROID_ALSA_SERVER=" + envVars.get("ANDROID_ALSA_SERVER")
                    + " ANDROID_ASERVER_USE_SHM=" + envVars.get("ANDROID_ASERVER_USE_SHM")
                    + " ALSA_CONFIG_PATH=" + envVars.get("ALSA_CONFIG_PATH")
                    + " ALSA_PLUGIN_DIR=" + envVars.get("ALSA_PLUGIN_DIR")
                    + " GNAUDIO_ALSA_DEBUG=" + envVars.get("GNAUDIO_ALSA_DEBUG")
                    + " WINEDLLOVERRIDES=" + envVars.get("WINEDLLOVERRIDES") + "\n");
            }
            catch (Exception ignored) {}
        }
        try {
            ProcessBuilder pb = new ProcessBuilder(argv).directory(workDir).redirectErrorStream(true);
            pb.redirectOutput(outputFile != null ? ProcessBuilder.Redirect.appendTo(outputFile)
                : ProcessBuilder.Redirect.to(new File("/dev/null")));
            Map<String, String> environment = pb.environment();
            for (String name : envVars) environment.put(name, envVars.get(name));
            java.lang.Process process = pb.start();
            try {
                Field pidField = process.getClass().getDeclaredField("pid");
                pidField.setAccessible(true);
                pid = pidField.getInt(process);
                pidField.setAccessible(false);
            }
            catch (Exception ignored) {
                pid = -1;
            }
            ended = false;
            new Thread(() -> {
                int status = -1;
                try {
                    status = process.waitFor();
                }
                catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                pid = -1;
                ended = true;
                final int finalStatus = status;
                if (outputFile != null) {
                    String ts = new java.text.SimpleDateFormat("HH:mm:ss.SSS", java.util.Locale.ROOT).format(new java.util.Date());
                    try (FileWriter w = new FileWriter(outputFile, true)) {
                        w.write("[elindroid " + ts + "] guest exited with status=" + finalStatus + "\n");
                    }
                    catch (Exception ignored) {}
                }
                handler.post(() -> {
                    if (terminationCallback != null) terminationCallback.call(finalStatus);
                });
            }, "GuestWait").start();
        }
        catch (Exception e) {
            if (outputFile != null) {
            String ts = new java.text.SimpleDateFormat("HH:mm:ss.SSS", java.util.Locale.ROOT).format(new java.util.Date());
            try (FileWriter w = new FileWriter(outputFile, true)) {
                w.write("[elindroid " + ts + "] failed to start: " + e + "\n");
            }
            catch (Exception ignored) {}
        }
            pid = -1;
            ended = true;
            handler.post(() -> {
                if (terminationCallback != null) terminationCallback.call(-1);
            });
        }
    }

    @Override
    public void stop() {
        endGuests(rootDir);
    }
}
