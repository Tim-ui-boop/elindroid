package com.elindroid.ui;

import android.content.Intent;
import android.graphics.Color;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

import com.elindroid.runtime.ElinRuntime;
import com.elindroid.runtime.GuestComponent;
import com.elindroid.runtime.GuestScreen;
import com.elindroid.ui.TouchOverlay;
import com.winlator.core.AppUtils;
import com.winlator.core.EnvVars;
import com.winlator.winhandler.WinHandler;

import java.io.File;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Runs Elin full screen: the X server view, the touch overlay, a small menu and keyboard toggle.
 */
public class GameActivity extends AppCompatActivity {
    private GuestScreen screen;
    private TouchOverlay overlay;
    private VirtualControlsOverlay controlsOverlay;
    private VirtualControlsEditor controlsEditor;
    private LinearLayout menu;
    private Button controlsToggleBtn;
    private Button quitBtn;
    private boolean keyboardShown;
    private volatile boolean destroyed;
    private final AtomicBoolean quitting = new AtomicBoolean(false);

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setVolumeControlStream(AudioManager.STREAM_MUSIC);
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            WindowManager.LayoutParams wlp = getWindow().getAttributes();
            wlp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_NEVER;
            getWindow().setAttributes(wlp);
        }
        AppUtils.hideSystemUI(this);
        AppUtils.keepScreenOn(this);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        setContentView(root);

        screen = new GuestScreen(this, root);
        overlay = new TouchOverlay(this, screen.getXServer(), screen.getWinHandler());
        screen.addOverlay(overlay);
        controlsOverlay = new VirtualControlsOverlay(this, screen.getXServer(), overlay.getInputExecutor());
        root.addView(controlsOverlay, root.indexOfChild(overlay) + 1, new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        controlsEditor = new VirtualControlsEditor(this, root, controlsOverlay);
        buildMenu(root);

        final File game = ElinRuntime.gameDir(this);
        if (game == null) {
            Toast.makeText(this, "No Elin folder selected", Toast.LENGTH_LONG).show();
            finish();
            return;
        }

        ExecutorService startup = Executors.newSingleThreadExecutor();
        startup.execute(this::startEnvironment);
        startup.shutdown();
    }

    private void startEnvironment() {
        try {
            ElinRuntime.prepareSession(this);
        }
        catch (Exception e) {
            runOnUiThread(() -> {
                if (!isFinishing() && !isDestroyed()) {
                    Toast.makeText(this, "Cannot prepare the session: " + e.getMessage(), Toast.LENGTH_LONG).show();
                    finish();
                }
            });
            return;
        }

        if (destroyed || isFinishing() || isDestroyed()) return;

        EnvVars env = ElinRuntime.guestEnv(this);
        // Pass argv directly (avoid StringUtils.escapeDOSPath + splitCommand merging "E:\\" and "Elin.exe").
        String dosDir = "E:\\";
        com.winlator.xserver.ScreenInfo si = screen.getXServer().screenInfo;
        File logDir = ElinRuntime.logFile(this, "unity.log").getParentFile();
        String unityLogArg = (logDir != null && logDir.getAbsolutePath().startsWith("/storage/emulated/0/Download"))
            ? "D:\\ElinDroid\\logs\\unity.log"
            : "Z:\\home\\xuser\\.config\\dxvk-logs\\unity.log";
        boolean gfxDirect = ElinRuntime.isGfxDirect(this);
        String[] command = ElinRuntime.guestCommand(
            si.toString(),
            dosDir,
            "E:\\Elin.exe",
            "-screen-fullscreen", "1",
            "-popupwindow",
            "-screen-width", String.valueOf(si.width),
            "-screen-height", String.valueOf(si.height),
            gfxDirect ? "-force-gfx-direct" : null,
            "-logFile", unityLogArg
        );
        File log = ElinRuntime.logFile(this, "elin.log");
        File game = ElinRuntime.gameDir(this);
        File eDrive = new File(ElinRuntime.prefixDir(this), "dosdevices/e:");
        File cDrive = new File(ElinRuntime.prefixDir(this), "dosdevices/c:");
        File sys32 = new File(ElinRuntime.prefixDir(this), "drive_c/windows/system32");
        try (java.io.FileWriter w = new java.io.FileWriter(log, false)) {
            w.write("[elindroid] gameDir=" + (game == null ? "null" : game.getAbsolutePath()) + "\n");
            w.write("[elindroid] e: exists=" + eDrive.exists() + " elin.exe=" + new File(eDrive, "Elin.exe").isFile() + "\n");
            w.write("[elindroid] c: exists=" + cDrive.exists()
                + " kernel32=" + new File(sys32, "kernel32.dll").exists()
                + " winedevice=" + new File(sys32, "winedevice.exe").exists()
                + " fex=" + new File(sys32, "libarm64ecfex.dll").exists() + "\n");
            w.write("[elindroid] gfxDirect=" + gfxDirect
                + " gnAudio=" + (ElinRuntime.useGameNativeAudio(this) && ElinRuntime.isGameNativeAudioAvailable(this))
                + " dxvkSarek=" + ElinRuntime.useDxvkSarek(this)
                + " tuSafe=" + ElinRuntime.useTuDebugSafe(this)
                + " screen=" + si.toString()
                + " wineAudioDebug=" + ElinRuntime.isWineAudioDebug(this) + "\n");
            w.write("[elindroid] WINEDLLPATH=" + env.get("WINEDLLPATH") + "\n");
        }
        catch (Exception ignored) {}
        File workDir = (game != null && game.isDirectory()) ? game : ElinRuntime.rootDir(this);
        screen.start(command, env, workDir, log, status -> runOnUiThread(() -> {
            if (!isFinishing() && !isDestroyed()) {
                Toast.makeText(this, "Elin exited (" + status + ")", Toast.LENGTH_SHORT).show();
                finish();
            }
        }));
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private void buildMenu(FrameLayout root) {
        menu = new LinearLayout(this);
        menu.setOrientation(LinearLayout.HORIZONTAL);
        menu.setGravity(Gravity.CENTER_VERTICAL);
        menu.setBackgroundColor(0xAA202020);

        controlsToggleBtn = new Button(this);
        controlsToggleBtn.setText("Hide Pad");
        controlsToggleBtn.setAllCaps(false);
        controlsToggleBtn.setBackgroundColor(Color.TRANSPARENT);
        controlsToggleBtn.setTextColor(Color.WHITE);
        controlsToggleBtn.setOnClickListener(v -> {
            boolean show = !controlsOverlay.isControlsVisible();
            controlsOverlay.setControlsVisible(show);
            controlsToggleBtn.setText(show ? "Hide Pad" : "Show Pad");
        });
        menu.addView(controlsToggleBtn);

        Button editPad = new Button(this);
        editPad.setText("Edit Pad");
        editPad.setAllCaps(false);
        editPad.setBackgroundColor(Color.TRANSPARENT);
        editPad.setTextColor(Color.WHITE);
        editPad.setOnClickListener(v -> {
            menu.setVisibility(View.GONE);
            controlsToggleBtn.setText("Hide Pad");
            controlsEditor.enter();
        });
        menu.addView(editPad);

        Button keyboard = new Button(this);
        keyboard.setText("Keyboard");
        keyboard.setAllCaps(false);
        keyboard.setBackgroundColor(Color.TRANSPARENT);
        keyboard.setTextColor(Color.WHITE);
        keyboard.setOnClickListener(v -> toggleKeyboard());
        menu.addView(keyboard);

        quitBtn = new Button(this);
        quitBtn.setText("Quit");
        quitBtn.setAllCaps(false);
        quitBtn.setBackgroundColor(Color.TRANSPARENT);
        quitBtn.setTextColor(Color.WHITE);
        quitBtn.setOnClickListener(v -> beginQuit());
        menu.addView(quitBtn);

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, dp(44), Gravity.TOP);
        menu.setLayoutParams(lp);
        menu.setVisibility(View.GONE);
        root.addView(menu);

        final Button handle = new Button(this);
        handle.setText("≡");
        handle.setBackgroundColor(0x88202020);
        handle.setTextColor(Color.WHITE);
        handle.setTextSize(18);
        handle.setPadding(dp(10), 0, dp(10), 0);
        // Keep the top-left ≡ menu handle easy to tap above the controls overlay.
        handle.setOnClickListener(v -> menu.setVisibility(menu.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE));
        FrameLayout.LayoutParams hp = new FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, dp(36), Gravity.TOP | Gravity.LEFT);
        hp.leftMargin = dp(4);
        hp.topMargin = dp(28);
        root.addView(handle, hp);
    }

    private void toggleKeyboard() {
        keyboardShown = !keyboardShown;
        if (keyboardShown) AppUtils.showKeyboard(this);
        else {
            android.view.inputmethod.InputMethodManager imm = (android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            imm.hideSoftInputFromWindow(getWindow().getDecorView().getWindowToken(), 0);
        }
        overlay.requestFocus();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (screen != null && screen.onKeyEvent(event)) return true;
        return super.dispatchKeyEvent(event);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (screen != null) screen.resume();
    }

    @Override
    protected void onPause() {
        if (controlsOverlay != null) controlsOverlay.releaseAll();
        if (screen != null) screen.pause();
        super.onPause();
    }

    private void beginQuit() {
        if (!quitting.compareAndSet(false, true)) return;
        if (quitBtn != null) {
            quitBtn.setEnabled(false);
            quitBtn.setText("Exiting…");
        }
        if (controlsOverlay != null) controlsOverlay.releaseAll();
        if (overlay != null) overlay.shutdown();
        final GuestScreen s = screen;
        final File rootDir = ElinRuntime.rootDir(this);
        final CountDownLatch done = new CountDownLatch(1);
        Thread teardown = new Thread(() -> {
            try {
                if (s != null) s.destroy();
                else GuestComponent.endGuests(rootDir);
            }
            finally {
                done.countDown();
            }
        }, "ElinQuit");
        teardown.setDaemon(true);
        teardown.start();
        Thread watcher = new Thread(() -> {
            try {
                done.await(3500L, TimeUnit.MILLISECONDS);
            }
            catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            runOnUiThread(() -> {
                if (!isFinishing() && !isDestroyed()) finish();
            });
        }, "ElinQuitWatch");
        watcher.setDaemon(true);
        watcher.start();
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        if (controlsOverlay != null) controlsOverlay.releaseAll();
        if (overlay != null) overlay.shutdown();
        if (screen != null && quitting.compareAndSet(false, true)) {
            final GuestScreen s = screen;
            final File rootDir = ElinRuntime.rootDir(this);
            Thread t = new Thread(() -> {
                s.destroy();
                GuestComponent.endGuests(rootDir);
            }, "ElinDestroy");
            t.setDaemon(true);
            t.start();
        }
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (controlsEditor != null && controlsEditor.isEditing()) {
            controlsEditor.exit();
            return;
        }
        if (menu.getVisibility() != View.VISIBLE) {
            menu.setVisibility(View.VISIBLE);
            return;
        }
        super.onBackPressed();
    }
}
