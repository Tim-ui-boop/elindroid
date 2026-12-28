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
import java.util.ArrayList;
import java.util.List;

/**
 * Runs the guest command (Box64 → Wine → Elin) as part of the X environment and reports
 * when it ends. Reduced from D2Android's D2GuestComponent (MIT): no mod link, no exit guard.
 */
public class GuestComponent extends EnvironmentComponent {
    private final File rootDir;
    private final String guestCommand;
    private final EnvVars envVars;
    private final Callback<Integer> terminationCallback;
    private final File outputFile;

    private static volatile int pid = -1;
    private static volatile boolean ended;

    public GuestComponent(File rootDir, String guestCommand, EnvVars envVars, Callback<Integer> terminationCallback, File outputFile) {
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
        String command = rootDir.getPath() + "/usr/local/bin/box64 " + guestCommand;
        pid = ProcessHelper.exec(command, envVars, rootDir, status -> {
            pid = -1;
            ended = true;
            handler.post(() -> {
                if (terminationCallback != null) terminationCallback.call(status);
            });
        }, null, outputFile);
        ended = false;
    }

    @Override
    public void stop() {
        endGuests(rootDir);
    }
}
