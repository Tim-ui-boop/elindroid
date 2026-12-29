package com.elindroid.runtime;

import android.app.Activity;
import android.content.SharedPreferences;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;

import androidx.preference.PreferenceManager;

import com.winlator.XServerHost;
import com.winlator.alsaserver.ALSAClient;
import com.winlator.core.Callback;
import com.winlator.core.EnvVars;
import com.winlator.widget.XServerView;
import com.winlator.winhandler.WinHandler;
import com.winlator.xconnector.UnixSocketConfig;
import com.winlator.xenvironment.RootFS;
import com.winlator.xenvironment.XEnvironment;
import com.winlator.xenvironment.components.ALSAServerComponent;
import com.winlator.xenvironment.components.NetworkInfoUpdateComponent;
import com.winlator.xenvironment.components.SysVSharedMemoryComponent;
import com.winlator.xenvironment.components.XServerComponent;
import com.winlator.xserver.ScreenInfo;
import com.winlator.xserver.Window;
import com.winlator.xserver.XServer;

import java.io.File;
import java.io.FileWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Owns the X server, the view that draws it, the ALSA audio bridge and the guest process.
 * Reduced from D2Android's D2GuestScreen (MIT): no Vortek/Mali, no exit guard, no pause watchdog.
 */
public class GuestScreen implements XServerHost {
    private final Activity activity;
    private final SharedPreferences preferences;
    private final FrameLayout root;
    private final WinHandler winHandler = new WinHandler(this);
    private final XServer xServer;
    private final XServerView xServerView;
    private final TextView loadingView;
    private volatile File logFile;
    private volatile XEnvironment environment;
    private GuestComponent guest;
    private long startTimeMs;
    private ScheduledExecutorService heartbeat;
    private final SimpleDateFormat timeFmt = new SimpleDateFormat("HH:mm:ss.SSS", Locale.ROOT);

    private synchronized void logEvent(String msg) {
        File f = logFile;
        if (f == null) return;
        String now = timeFmt.format(new Date());
        long elapsed = startTimeMs > 0 ? (System.currentTimeMillis() - startTimeMs) : 0;
        String elapsedStr = String.format(Locale.ROOT, "+%.1fs", elapsed / 1000.0);
        try (FileWriter w = new FileWriter(f, true)) {
            w.write("[elindroid " + now + " " + elapsedStr + "] " + msg + "\n");
        }
        catch (Exception ignored) {}
    }

    private void dumpTraceSummary() {
        String snap = com.winlator.d2.D2Trace.snapshot();
        if (snap == null || snap.isEmpty()) return;
        String[] lines = snap.split("\n");
        int dumped = 0;
        for (int i = Math.max(0, lines.length - 12); i < lines.length; i++) {
            if (!lines[i].isEmpty()) {
                logEvent("trace: " + lines[i]);
                dumped++;
            }
        }
        if (dumped == 0) logEvent("trace: (empty)");
    }

    private String describeWindow(Window window) {
        Window parent = window.getParent();
        return "id=" + window.id
            + " class=\"" + window.getClassName() + "\""
            + " name=\"" + window.getName() + "\""
            + " size=" + window.getWidth() + "x" + window.getHeight()
            + " parent=" + (parent == null ? "null" : parent.id)
            + " renderable=" + window.isRenderable()
            + " viewable=" + window.attributes.isViewable()
            + " desktop=" + window.isDesktopWindow()
            + " enabled=" + window.attributes.isEnabled();
    }

    public GuestScreen(Activity activity, FrameLayout root) {
        this.activity = activity;
        this.preferences = PreferenceManager.getDefaultSharedPreferences(activity);
        this.root = root;

        ScreenInfo screenInfo = new ScreenInfo(ElinRuntime.screenSize(activity));
        xServer = new XServer(this, screenInfo);
        xServer.setWinHandler(winHandler);
        xServer.windowManager.addOnWindowModificationListener(new com.winlator.xserver.WindowManager.OnWindowModificationListener() {
            private boolean firstWindow = true;

            @Override
            public void onMapWindow(Window window) {
                logEvent("onMapWindow " + describeWindow(window));
                if (firstWindow && window.isRenderable() && !window.getClassName().isEmpty() && !window.isDesktopWindow()) {
                    firstWindow = false;
                    logEvent("hiding loadingView on window id=" + window.id + " class=\"" + window.getClassName() + "\"");
                    activity.runOnUiThread(() -> loadingView.setVisibility(View.GONE));
                }
                if (window.attributes.isViewable() && window.isDesktopWindow()) {
                    logEvent("hiding desktop window id=" + window.id);
                    window.attributes.setViewable(false);
                    if (window.attributes.isEnabled()) window.disableAllDescendants();
                }
            }

            @Override
            public void onUnmapWindow(Window window) {
                logEvent("onUnmapWindow " + describeWindow(window));
            }
        });
        // XServerView creates its own GLRenderer bound to this XServer.
        xServerView = new XServerView(activity, xServer);
        // Scale any smaller borderless window up to fill the virtual screen cleanly.
        xServerView.getRenderer().setForceWindowsFullscreen(true);
        xServer.setRenderer(xServerView.getRenderer());
        root.addView(xServerView, new FrameLayout.LayoutParams(-1, -1));

        loadingView = new TextView(activity);
        loadingView.setText("Starting Elin…");
        loadingView.setTextColor(0xFFFFFFFF);
        loadingView.setTextSize(18);
        loadingView.setGravity(Gravity.CENTER);
        loadingView.setBackgroundColor(0xFF000000);
        root.addView(loadingView, new FrameLayout.LayoutParams(-1, -1));
    }

    public WinHandler getWinHandler() {
        return winHandler;
    }

    public void hideLoading() {
        loadingView.setVisibility(View.GONE);
    }

    public void addOverlay(View overlay) {
        root.addView(overlay, root.indexOfChild(xServerView) + 1);
    }

    private volatile boolean destroyed;

    public void start(String[] command, EnvVars env, File workDir, File outputFile, Callback<Integer> onEnded) {
        synchronized (this) {
            if (destroyed) return;
        }
        this.logFile = outputFile;
        this.startTimeMs = System.currentTimeMillis();
        logEvent("screenInfo=" + xServer.screenInfo.toString() + " forceWindowsFullscreen=true");
        File rootDir = ElinRuntime.rootDir(activity);
        String rootPath = rootDir.getPath();
        XEnvironment newEnv = new XEnvironment(activity, RootFS.find(activity));
        newEnv.addComponent(new SysVSharedMemoryComponent(xServer, UnixSocketConfig.create(rootPath, UnixSocketConfig.SYSVSHM_SERVER_PATH)));
        newEnv.addComponent(new XServerComponent(xServer, UnixSocketConfig.create(rootPath, UnixSocketConfig.XSERVER_PATH)));
        newEnv.addComponent(new NetworkInfoUpdateComponent());
        newEnv.addComponent(new ALSAServerComponent(UnixSocketConfig.create(rootPath, UnixSocketConfig.ALSA_SERVER_PATH), new ALSAClient.Options()));
        newEnv.addComponent(guest = new GuestComponent(rootDir, workDir, command, env, onEnded, outputFile));
        synchronized (this) {
            if (destroyed) return;
            environment = newEnv;
            newEnv.startEnvironmentComponents();
            winHandler.start();
            heartbeat = Executors.newSingleThreadScheduledExecutor();
            heartbeat.scheduleAtFixedRate(() -> {
                if (destroyed) return;
                logEvent("heartbeat presents=" + com.winlator.xserver.extensions.PresentExtension.presents
                    + " sel=" + com.winlator.xserver.extensions.PresentExtension.selectInputs
                    + " badMatch=" + com.winlator.xserver.extensions.PresentExtension.badMatchCount
                    + " dri3=" + com.winlator.xserver.extensions.DRI3Extension.pixmapsCreated
                    + " shm=" + com.winlator.xserver.extensions.MITSHMExtension.putImages
                    + " glFrames=" + com.winlator.renderer.GLRenderer.framesDrawn
                    + " glCtx=" + com.winlator.renderer.GLRenderer.contextGeneration
                    + " glContent=" + com.winlator.d2.D2FrameCounts.glContent.get()
                    + " lastSize=" + com.winlator.xserver.extensions.PresentExtension.lastPresentWidth
                    + "x" + com.winlator.xserver.extensions.PresentExtension.lastPresentHeight);
            }, 5, 5, TimeUnit.SECONDS);
        }
    }

    public boolean isStarted() {
        return environment != null;
    }

    public void resume() {
        XEnvironment env = environment;
        if (env == null) return;
        xServerView.onResume();
        env.onResume();
    }

    public void pause() {
        XEnvironment env = environment;
        if (env == null) return;
        env.onPause();
        xServerView.onPause();
    }

    public void destroy() {
        XEnvironment env;
        ScheduledExecutorService hb;
        synchronized (this) {
            destroyed = true;
            env = environment;
            environment = null;
            hb = heartbeat;
            heartbeat = null;
        }
        if (hb != null) hb.shutdownNow();
        copyGuestLogs();
        dumpTraceSummary();
        winHandler.stop();
        if (env != null) env.stopEnvironmentComponents();
    }

    private void copyGuestLogs() {
        try {
            File playerLog = new File(ElinRuntime.prefixDir(activity),
                "drive_c/users/xuser/AppData/LocalLow/Lafrontier/Elin/Player.log");
            if (playerLog.isFile() && playerLog.length() > 0) {
                com.winlator.core.FileUtils.copy(playerLog, ElinRuntime.logFile(activity, "Player.log"));
                logEvent("copied Player.log (" + playerLog.length() + " B)");
            }
            File game = ElinRuntime.gameDir(activity);
            if (game != null) {
                File bepLog = new File(game, "BepInEx/LogOutput.log");
                if (bepLog.isFile() && bepLog.length() > 0) {
                    com.winlator.core.FileUtils.copy(bepLog, ElinRuntime.logFile(activity, "BepInEx-LogOutput.log"));
                    logEvent("copied BepInEx/LogOutput.log (" + bepLog.length() + " B)");
                }
            }
        }
        catch (Exception ignored) {}
    }

    public boolean onKeyEvent(KeyEvent event) {
        return !winHandler.onKeyEvent(event) && xServer.keyboard.onKeyEvent(event);
    }

    @Override
    public Activity getActivity() {
        return activity;
    }

    @Override
    public XServer getXServer() {
        return xServer;
    }

    @Override
    public XServerView getXServerView() {
        return xServerView;
    }

    @Override
    public SharedPreferences getPreferences() {
        return preferences;
    }
}
