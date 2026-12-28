package com.elindroid.runtime;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;

import com.winlator.core.Callback;
import com.winlator.core.EnvVars;
import com.winlator.core.ProcessHelper;
import com.winlator.xenvironment.EnvironmentComponent;
import com.winlator.xserver.XServer;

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
 * Runs the guest command (Box64 → Wine → Elin) as part of the X environment and reports
 * when it ends. Reduced from D2Android's D2GuestComponent (MIT): no mod link, no exit guard.
 */
public class GuestComponent extends EnvironmentComponent {
    private final File rootDir;
    private final String[] guestCommand;
    private final EnvVars envVars;
    private final Callback<Integer> terminationCallback;
    private final File outputFile;

    private static volatile int pid = -1;
    private static volatile boolean ended;

    public GuestComponent(File rootDir, String[] guestCommand, EnvVars envVars, Callback<Integer> terminationCallback, File outputFile) {
        this.rootDir = rootDir;
        this.guestCommand = guestCommand;
        this.envVars = envVars;
        this.terminationCallback = terminationCallback;
        this.outputFile = outputFile;
    }

    public static boolean running() {
        return pid != -1 && !ended;
    }

    /** Kills every process still running inside the rootfs (Wine, Box64, the game). */
    public static void endGuests(File rootfs) {
        int myUid = Process.myUid();
        for (ProcessHelper.PStat p : ProcessHelper.getChildProcesses()) {
            String cwd = null;
            try (BufferedReader in = new BufferedReader(new FileReader("/proc/" + p.pid + "/cmdline"))) {
                StringBuilder sb = new StringBuilder();
                int c;
                while ((c = in.read()) != -1 && c != 0) sb.append((char) c);
                cwd = sb.toString();
            }
            catch (Exception ignored) {}
            if (cwd != null && cwd.startsWith(rootfs.getPath())) {
                try {
                    Process.sendSignal(p.pid, android.system.OsConstants.SIGTERM);
                }
                catch (Exception ignored) {}
            }
        }
        ended = true;
        pid = -1;
    }

    @Override
    public void start() {
        final Handler handler = new Handler(Looper.getMainLooper());
        new File(rootDir, "tmp/shm").mkdirs();
        List<String> argv = new ArrayList<>();
        argv.add(rootDir.getPath() + "/usr/local/bin/box64");
        argv.addAll(Arrays.asList(guestCommand));
        if (outputFile != null) {
            try (FileWriter w = new FileWriter(outputFile, true)) {
                w.write("[elindroid] start " + new java.util.Date() + "\n");
                w.write("[elindroid] argv: " + argv + "\n");
            }
            catch (Exception ignored) {}
        }
        try {
            ProcessBuilder pb = new ProcessBuilder(argv).directory(rootDir).redirectErrorStream(true);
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
                handler.post(() -> {
                    if (terminationCallback != null) terminationCallback.call(finalStatus);
                });
            }, "GuestWait").start();
        }
        catch (Exception e) {
            if (outputFile != null) {
                try (FileWriter w = new FileWriter(outputFile, true)) {
                    w.write("[elindroid] failed to start: " + e + "\n");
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
