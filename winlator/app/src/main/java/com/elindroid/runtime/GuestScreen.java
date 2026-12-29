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

    private void flushTraceFile(boolean logSize) {
        try {
            File traceFile = ElinRuntime.logFile(activity, "trace.log");
            com.winlator.d2.D2Trace.writeTo(traceFile);
            if (logSize) logEvent("wrote trace.log (" + traceFile.length() + " B)");
        }
        catch (Exception ignored) {}
    }

    private void dumpTraceSummary() {
        // Flush D2Trace to its own file so nothing gets crowded out by dropped input events.
        flushTraceFile(true);
        String snap = com.winlator.d2.D2Trace.snapshot();
        if (snap == null || snap.isEmpty()) return;
        String[] lines = snap.split("\n");
        int dumped = 0;
        for (int i = Math.max(0, lines.length - 40); i < lines.length; i++) {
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
        // Reset static counters so each session's heartbeat starts from zero.
        com.winlator.xserver.extensions.PresentExtension.presents = 0;
        com.winlator.xserver.extensions.PresentExtension.selectInputs = 0;
        com.winlator.xserver.extensions.PresentExtension.badMatchCount = 0;
        com.winlator.xserver.extensions.DRI3Extension.pixmapsCreated = 0;
        com.winlator.xserver.extensions.DRI3Extension.openCalls = 0;
        com.winlator.xserver.extensions.DRI3Extension.bufferFromPixmapCalls = 0;
        com.winlator.xserver.extensions.DRI3Extension.pixmapFromBufferCalls = 0;
        com.winlator.xserver.extensions.DRI3Extension.pixmapFromBuffersCalls = 0;
        com.winlator.xserver.extensions.SyncExtension.createFenceCalls = 0;
        com.winlator.xserver.extensions.SyncExtension.triggerFenceCalls = 0;
        com.winlator.xserver.extensions.SyncExtension.awaitFenceCalls = 0;
        com.winlator.xserver.extensions.SyncExtension.awaitFenceTimeouts = 0;
        com.winlator.xserver.extensions.MITSHMExtension.putImages = 0;
        com.winlator.xserver.XClientRequestHandler.errorCount = 0;
        com.winlator.alsaserver.ALSAClientConnectionHandler.connectionCount = 0;
        com.winlator.alsaserver.ALSARequestHandler.prepareCalls = 0;
        com.winlator.alsaserver.ALSARequestHandler.writeCalls = 0;
        com.winlator.alsaserver.ALSARequestHandler.resetLogs();
        com.winlator.alsaserver.ALSAClient.resetStats();
        boolean gnAudio = ElinRuntime.useGameNativeAudio(activity) && ElinRuntime.isGameNativeAudioAvailable(activity);
        com.winlator.d2.D2Trace.log("session start screen=" + xServer.screenInfo.toString()
            + " gnAudio=" + gnAudio
            + " dxvkSarek=" + ElinRuntime.useDxvkSarek(activity)
            + " tuSafe=" + ElinRuntime.useTuDebugSafe(activity)
            + " gfxDirect=" + ElinRuntime.isGfxDirect(activity));
        flushTraceFile(false);
        logEvent("screenInfo=" + xServer.screenInfo.toString() + " forceWindowsFullscreen=true");
        File rootDir = ElinRuntime.rootDir(activity);
        String rootPath = rootDir.getPath();
        XEnvironment newEnv = new XEnvironment(activity, RootFS.find(activity));
        newEnv.addComponent(new SysVSharedMemoryComponent(xServer, UnixSocketConfig.create(rootPath, UnixSocketConfig.SYSVSHM_SERVER_PATH)));
        newEnv.addComponent(new XServerComponent(xServer, UnixSocketConfig.create(rootPath, UnixSocketConfig.XSERVER_PATH)));
        newEnv.addComponent(new NetworkInfoUpdateComponent());
        if (gnAudio) {
            logEvent("audio backend=gamenative-audio (AAudio direct; skipping ALSAServerComponent)");
        }
        else {
            logEvent("audio backend=android_aserver (AudioTrack socket bridge)");
            ALSAClient.Options audioOptions = new ALSAClient.Options();
            audioOptions.latencyMillis = 40;
            audioOptions.performanceMode = android.media.AudioTrack.PERFORMANCE_MODE_NONE;
            newEnv.addComponent(new ALSAServerComponent(UnixSocketConfig.create(rootPath, UnixSocketConfig.ALSA_SERVER_PATH), audioOptions));
        }
        newEnv.addComponent(guest = new GuestComponent(rootDir, workDir, command, env, onEnded, outputFile));
        // Note: GuestScreen.destroy() stops `guest` explicitly before env.stopEnvironmentComponents().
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
                    + " qcap=" + com.winlator.xserver.extensions.PresentExtension.queryCapabilitiesCalls
                    + " badMatch=" + com.winlator.xserver.extensions.PresentExtension.badMatchCount
                    + " dri3=" + com.winlator.xserver.extensions.DRI3Extension.pixmapsCreated
                    + " dri3Open=" + com.winlator.xserver.extensions.DRI3Extension.openCalls
                    + " dri3Buf=" + com.winlator.xserver.extensions.DRI3Extension.bufferFromPixmapCalls
                    + " dri3PixBuf=" + com.winlator.xserver.extensions.DRI3Extension.pixmapFromBufferCalls
                    + " dri3PixBufs=" + com.winlator.xserver.extensions.DRI3Extension.pixmapFromBuffersCalls
                    + " syncC=" + com.winlator.xserver.extensions.SyncExtension.createFenceCalls
                    + " syncT=" + com.winlator.xserver.extensions.SyncExtension.triggerFenceCalls
                    + " syncA=" + com.winlator.xserver.extensions.SyncExtension.awaitFenceCalls
                    + " syncTO=" + com.winlator.xserver.extensions.SyncExtension.awaitFenceTimeouts
                    + " shm=" + com.winlator.xserver.extensions.MITSHMExtension.putImages
                    + " xErr=" + com.winlator.xserver.XClientRequestHandler.errorCount
                    + " glFrames=" + com.winlator.renderer.GLRenderer.framesDrawn
                    + " glCtx=" + com.winlator.renderer.GLRenderer.contextGeneration
                    + " glContent=" + com.winlator.d2.D2FrameCounts.glContent.get()
                    + " audioC=" + com.winlator.alsaserver.ALSAClientConnectionHandler.connectionCount
                    + " audioP=" + com.winlator.alsaserver.ALSARequestHandler.prepareCalls
                    + " audioW=" + com.winlator.alsaserver.ALSARequestHandler.writeCalls
                    + " audioErr=" + com.winlator.alsaserver.ALSAClient.writeErrors
                    + (com.winlator.alsaserver.ALSAClient.writeErrors > 0 ? "(" + com.winlator.alsaserver.ALSAClient.lastWriteError + ")" : "")
                    + " audioPeak=" + com.winlator.alsaserver.ALSAClient.maxAbsSample + "/" + com.winlator.alsaserver.ALSAClient.lastChunkPeak
                    + " audioPS=" + com.winlator.alsaserver.ALSAClient.lastPlayState
                    + " audioUR=" + com.winlator.alsaserver.ALSAClient.lastUnderrunCount
                    + " audioLastW=" + (com.winlator.alsaserver.ALSAClient.lastWriteMs > 0
                        ? String.format(Locale.ROOT, "%.1fs", (System.currentTimeMillis() - com.winlator.alsaserver.ALSAClient.lastWriteMs) / 1000.0)
                        : "never")
                    + " audioCtl=" + com.winlator.alsaserver.ALSAClient.stopCalls + "/" + com.winlator.alsaserver.ALSAClient.pauseCalls
                    + "/" + com.winlator.alsaserver.ALSAClient.drainCalls + "/" + com.winlator.alsaserver.ALSAClient.releaseCalls
                    + " lastSize=" + com.winlator.xserver.extensions.PresentExtension.lastPresentWidth
                    + "x" + com.winlator.xserver.extensions.PresentExtension.lastPresentHeight);
                // Flush trace.log periodically so it is never stale if the app is killed or swiped away.
                flushTraceFile(false);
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
        flushTraceFile(false);
        env.onPause();
        xServerView.onPause();
    }

    public void destroy() {
        XEnvironment env;
        ScheduledExecutorService hb;
        GuestComponent g;
        synchronized (this) {
            if (destroyed) return;
            destroyed = true;
            env = environment;
            environment = null;
            hb = heartbeat;
            heartbeat = null;
            g = guest;
            guest = null;
        }
        if (hb != null) hb.shutdownNow();
        copyGuestLogs();
        dumpTraceSummary();
        winHandler.stop();
        // Stop guest processes FIRST so stalled X11 client sockets close and unblock
        // XConnectorEpoll's pthread_join inside XServerComponent.stop().
        if (g != null) g.stop();
        else GuestComponent.endGuests(ElinRuntime.rootDir(activity));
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
