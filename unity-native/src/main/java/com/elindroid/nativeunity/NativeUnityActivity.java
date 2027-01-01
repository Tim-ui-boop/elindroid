package com.elindroid.nativeunity;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.view.InputEvent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;

import com.unity3d.player.IUnityPlayerLifecycleEvents;
import com.unity3d.player.UnityPlayer;

/**
 * Hosts Unity's native Android player in its own process (":unity"). Elin's C# runs on ElinDroid's
 * ARM64 Mono through il2mono (libil2cpp.so). Ported from ValDroid's activity (Unity 6) to the older
 * player API (2021.3 / 2022.3): there UnityPlayer is itself the FrameLayout and takes every lifecycle and
 * input callback, as Unity's own UnityPlayerActivity forwards them.
 */
public class NativeUnityActivity extends Activity implements IUnityPlayerLifecycleEvents {

    private static final String TAG = "NativeUnity";

    // Read by Unity's native code under this exact name.
    protected UnityPlayer mUnityPlayer;

    /** Intent extra: zip (stored) with assets/bin/Data/... the player mounts instead of this APK. */
    public static final String EXTRA_DATA_ARCHIVE = "elindroid.dataArchive";
    /** Intent extra: String[] of "KEY=VALUE" set in this process's environment (il2mono's paths). */
    public static final String EXTRA_ENV = "elindroid.env";
    /**
     * Intent extra: class name of a View (public constructor taking a Context) laid over the player:
     * the launcher's on-screen controls. By name, because the launcher depends on this module and not
     * the other way round. Touches the overlay does not take reach the player.
     */
    public static final String EXTRA_OVERLAY = "elindroid.overlay";
    /**
     * Intent extra: width/height of the box the player draws in, centred on a black screen (the
     * launcher's "black margins" resolution presets); 0 = the whole screen.
     */
    public static final String EXTRA_BOX_ASPECT = "elindroid.boxAspect";

    // The overlay; a physical keyboard's and gamepad's events are offered to it first
    // (View.OnKeyListener / OnGenericMotionListener).
    private View overlay;
    private NativeControlsOverlay controlsOverlay;
    private NativeControlsEditor controlsEditor;
    private android.widget.EditText imeSink;
    private boolean imeUpdating;
    private boolean imeIcHandled;
    private boolean softKeyboardShown;

    private static NativeUnityActivity current;
    private final Handler bootDiagnostics = new Handler(Looper.getMainLooper());
    private boolean loggedCodePath;

    @Override protected void onCreate(Bundle savedInstanceState) {
        current = this;
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        super.onCreate(savedInstanceState);
        // Before the player loads libmain/libunity/il2mono: il2mono reads its paths from the environment.
        applyEnvironment(getIntent().getStringArrayExtra(EXTRA_ENV));
        // The player reads its command line from the "unity" extra.
        getIntent().putExtra("unity", getIntent().getStringExtra("unity"));
        Log.i(TAG, "starting Unity; arguments=" + getIntent().getStringExtra("unity")
                + " filesDir=" + getFilesDir());
        logStoragePaths();
        logDataArchive();
        logBootState("before UnityPlayer");

        mUnityPlayer = new UnityPlayer(this, this);
        Log.i(TAG, "UnityPlayer constructed");
        // The player in a box (or the whole screen), the overlay over everything: its buttons can
        // sit on the margins, and its touches never reach the player.
        final float boxAspect = getIntent().getFloatExtra(EXTRA_BOX_ASPECT, 0f);
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xFF000000);
        root.addView(mUnityPlayer, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        if (boxAspect > 0f) {
            root.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
                int w = r - l, h = b - t;
                if (w <= 0 || h <= 0) return;
                int boxH = h, boxW = Math.round(h * boxAspect);
                if (boxW > w) { boxW = w; boxH = Math.round(w / boxAspect); }
                FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) mUnityPlayer.getLayoutParams();
                if (lp.width == boxW && lp.height == boxH) return;
                lp.width = boxW;
                lp.height = boxH;
                lp.gravity = android.view.Gravity.CENTER;
                mUnityPlayer.post(() -> mUnityPlayer.setLayoutParams(lp));
            });
        }
        setContentView(root);
        applyRenderSize(getIntent().getStringArrayExtra(EXTRA_ENV));
        mUnityPlayer.requestFocus();
        overlay = createOverlay(getIntent().getStringExtra(EXTRA_OVERLAY));
        if (overlay != null) {
            root.addView(overlay, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
            if (overlay instanceof NativeTouchOverlay) {
                controlsOverlay = new NativeControlsOverlay(this, (NativeTouchOverlay) overlay);
                root.addView(controlsOverlay, new FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
                controlsEditor = new NativeControlsEditor(this, root, controlsOverlay);
            }
        }
        setupImeSink(root);
        keepScreenOn();
        hideSystemBars();   // after setContentView: the decor view / insets controller now exist
        // Unity extracts its IL2CPP resources before il2cpp_init. il2mono does not use their
        // contents, but a failed extraction can stop the player before its first managed call.
        long[] delays = { 0, 2000, 5000, 10000, 20000 };
        for (long delay : delays)
            bootDiagnostics.postDelayed(() -> logBootState("+" + delay + "ms"), delay);
    }

    /** Logs Android storage dirs and parent accessibility to diagnose Unity's FilesDir() lookup. */
    private void logStoragePaths() {
        String extState = "unknown";
        try {
            extState = android.os.Environment.getExternalStorageState();
        } catch (Exception e) {
            extState = "error: " + e;
        }
        String extManager = "n/a";
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            try {
                extManager = String.valueOf(android.os.Environment.isExternalStorageManager());
            } catch (Exception e) {
                extManager = "error: " + e;
            }
        }
        Log.i(TAG, "storage state=" + extState
                + " allFilesAccess=" + extManager
                + " dataDir=" + getApplicationInfo().dataDir);
        logDirChain("filesDir", getFilesDir());
        logDirChain("externalFilesDir", getExternalFilesDir(null));
        logDirChain("cacheDir", getCacheDir());
        logDirChain("externalCacheDir", getExternalCacheDir());
    }

    private void logDirChain(String label, java.io.File dir) {
        if (dir == null) {
            Log.w(TAG, "dir " + label + "=null");
            return;
        }
        java.io.File cur = dir;
        for (int depth = 0; depth < 3 && cur != null; depth++) {
            String tag = depth == 0 ? label : label + ".parent" + depth;
            Log.i(TAG, "dir " + tag + "=" + cur.getAbsolutePath()
                    + " exists=" + cur.exists()
                    + " isDir=" + cur.isDirectory()
                    + " r=" + cur.canRead()
                    + " w=" + cur.canWrite());
            cur = cur.getParentFile();
        }
    }

    /** Verifies the archive Unity will mount through getPackageCodePath(), without reading game data. */
    private void logDataArchive() {
        String path = getIntent().getStringExtra(EXTRA_DATA_ARCHIVE);
        if (path == null) {
            Log.w(TAG, "no data archive extra");
            return;
        }
        java.io.File archive = new java.io.File(path);
        Log.i(TAG, "data archive=" + path + " bytes=" + archive.length()
                + " readable=" + archive.canRead());
        try (java.util.zip.ZipFile zip = new java.util.zip.ZipFile(archive)) {
            String[] entries = {
                    "assets/bin/Data/unity_app_guid",
                    "assets/bin/Data/boot.config",
                    "assets/bin/Data/Managed/Resources/mscorlib.dll-resources.dat",
                    "assets/bin/Data/globalgamemanagers",
                    "assets/bin/Data/ScriptingAssemblies.json"
            };
            for (String name : entries) {
                java.util.zip.ZipEntry entry = zip.getEntry(name);
                Log.i(TAG, "archive entry " + name + "="
                        + (entry == null ? "MISSING" : entry.getSize() + " bytes"));
            }
        } catch (Exception e) {
            Log.e(TAG, "cannot inspect data archive", e);
        }
    }

    private void logBootState(String stage) {
        java.io.File dir = new java.io.File(getFilesDir(), "il2cpp");
        java.io.File version = new java.io.File(dir, "unity.ver");
        String versionText = "(missing)";
        if (version.isFile()) {
            try {
                versionText = new String(java.nio.file.Files.readAllBytes(version.toPath()),
                        java.nio.charset.StandardCharsets.UTF_8).trim();
            } catch (Exception e) {
                versionText = "(unreadable: " + e + ")";
            }
        }
        String[] children = dir.list();
        Log.i(TAG, "boot " + stage + ": il2cppDir=" + dir.isDirectory()
                + " children=" + (children == null ? 0 : children.length)
                + " unity.ver=" + versionText);
    }

    /**
     * The launcher's render size (ELINDROID_RENDER_SIZE=WxH) as the player surface's buffer size from
     * the start, before Unity creates its first swapchain. Otherwise the surface starts at the screen's
     * size and il2mono switches it to the render size once the game runs; for a game that never sets its
     * own resolution (Elin with fresh Prefs) that switch lands in the middle of loading the
     * menu and the player never draws again (2026-10-26). With the buffer at that size already, the
     * later SetResolution to the same size changes nothing. The view still fills the screen (or the box);
     * the compositor scales the smaller buffer up.
     */
    private void applyRenderSize(String[] env) {
        if (env == null) return;
        int w = 0, h = 0;
        for (String entry : env) {
            if (!entry.startsWith("ELINDROID_RENDER_SIZE=")) continue;
            String v = entry.substring("ELINDROID_RENDER_SIZE=".length());
            int x = v.indexOf('x');
            if (x <= 0) return;
            try {
                w = Integer.parseInt(v.substring(0, x).trim());
                h = Integer.parseInt(v.substring(x + 1).trim());
            } catch (NumberFormatException e) {
                return;
            }
        }
        if (w <= 0 || h <= 0) return;
        final int fw = w, fh = h;
        android.view.SurfaceView sv = findSurfaceView(mUnityPlayer);
        if (sv != null) {
            sv.getHolder().setFixedSize(fw, fh);
            android.util.Log.i("NativeUnity", "player surface buffer " + fw + "x" + fh + " from the start");
        } else {
            // the player adds its SurfaceView a little later on some versions
            mUnityPlayer.post(() -> {
                android.view.SurfaceView later = findSurfaceView(mUnityPlayer);
                if (later != null) {
                    later.getHolder().setFixedSize(fw, fh);
                    android.util.Log.i("NativeUnity", "player surface buffer " + fw + "x" + fh + " (posted)");
                }
            });
        }
    }

    private static android.view.SurfaceView findSurfaceView(View v) {
        if (v instanceof android.view.SurfaceView) return (android.view.SurfaceView) v;
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                android.view.SurfaceView s = findSurfaceView(g.getChildAt(i));
                if (s != null) return s;
            }
        }
        return null;
    }

    // The player hides the bars itself (unity.launch-fullscreen), but not for good: on Samsung the
    // gesture pill stays over the game. The same as GameActivity: hidden, a swipe shows them for a
    // moment, then they go again.
    private void hideSystemBars() {
        android.view.WindowInsetsController c = getWindow().getInsetsController();
        if (c != null) {
            c.hide(android.view.WindowInsets.Type.systemBars());
            c.setSystemBarsBehavior(
                    android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        }
    }

    private View createOverlay(String className) {
        if (className == null) return null;
        try {
            return (View) Class.forName(className).getConstructor(Context.class).newInstance(this);
        } catch (ReflectiveOperationException | ClassCastException e) {
            android.util.Log.e("NativeUnity", "overlay " + className + " failed", e);
            return null;
        }
    }

    private static void applyEnvironment(String[] env) {
        if (env == null) return;
        for (String entry : env) {
            int eq = entry.indexOf('=');
            if (eq <= 0) continue;
            try {
                android.system.Os.setenv(entry.substring(0, eq), entry.substring(eq + 1), true);
            } catch (android.system.ErrnoException e) {
                android.util.Log.w("NativeUnity", "setenv " + entry.substring(0, eq) + " failed", e);
            }
        }
    }

    // Unity mounts the archive at getPackageCodePath() as its data source (assets/bin/Data). Pointing it
    // at an archive the launcher builds from the game instance keeps every game file out of the APK.
    // Native libraries are loaded from nativeLibraryDir and are not affected.
    @Override public String getPackageCodePath() {
        Intent intent = getIntent();
        String archive = intent != null ? intent.getStringExtra(EXTRA_DATA_ARCHIVE) : null;
        String path = archive != null && new java.io.File(archive).isFile()
                ? archive : super.getPackageCodePath();
        if (!loggedCodePath) {
            loggedCodePath = true;
            Log.i(TAG, "getPackageCodePath -> " + path);
        }
        return path;
    }

    // The game is landscape only. The player applies the orientation from the game's player settings
    // at start-up, and the Linux build's settings allow portrait; keep sensor landscape whatever it asks.
    @Override public void setRequestedOrientation(int requestedOrientation) {
        super.setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
    }

    // Desktop games never ask for this; il2mono also maps Screen.sleepTimeout to NeverSleep.
    private void keepScreenOn() {
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    @Override public void onUnityPlayerUnloaded() { moveTaskToBack(true); }

    @Override public void onUnityPlayerQuitted() { }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        // A bring-to-front intent (the launcher's shortcut) carries no data archive: keep the one we
        // started with, getPackageCodePath() reads it for as long as the player runs.
        if (intent.hasExtra(EXTRA_DATA_ARCHIVE)) setIntent(intent);
        mUnityPlayer.newIntent(intent);
    }

    @Override protected void onDestroy() {
        bootDiagnostics.removeCallbacksAndMessages(null);
        if (controlsOverlay != null) controlsOverlay.releaseAll();
        mUnityPlayer.destroy();
        super.onDestroy();
    }

    @Override protected void onPause() {
        if (softKeyboardShown) hideSoftKeyboard();
        if (controlsOverlay != null) controlsOverlay.releaseAll();
        super.onPause();
        mUnityPlayer.pause();
    }

    @Override protected void onResume() { super.onResume(); mUnityPlayer.resume(); }

    @Override public void onBackPressed() {
        if (controlsEditor != null && controlsEditor.isEditing()) {
            controlsEditor.exit();
            return;
        }
        super.onBackPressed();
    }

    @Override public void onLowMemory() {
        super.onLowMemory();
        mUnityPlayer.lowMemory();
    }

    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level == TRIM_MEMORY_RUNNING_CRITICAL) mUnityPlayer.lowMemory();
    }

    @Override public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        mUnityPlayer.configurationChanged(newConfig);
    }

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        mUnityPlayer.windowFocusChanged(hasFocus);
        if (hasFocus) {
            keepScreenOn();     // the player resets the flag on start
            hideSystemBars();   // re-hide after dialogs / focus regain
        }
    }

    public static final String ACTION_SOFT_KEYBOARD = "ACTION_SOFT_KEYBOARD";

    /**
     * Hidden 1×1 EditText that gives Android's IME a real InputConnection so commitText(),
     * backspace, swipe typing, and enter all reach Elin's InputField / TMP_InputField via
     * NativeTouchOverlay -> pad.c (Event.PopEvent + Input.inputString).
     */
    private void setupImeSink(FrameLayout root) {
        final String SENTINEL = "\u200B";
        imeSink = new android.widget.EditText(this) {
            @Override
            public android.view.inputmethod.InputConnection onCreateInputConnection(
                    android.view.inputmethod.EditorInfo outAttrs) {
                android.view.inputmethod.InputConnection base = super.onCreateInputConnection(outAttrs);
                if (base == null) return null;
                return new android.view.inputmethod.InputConnectionWrapper(base, true) {
                    @Override
                    public boolean commitText(CharSequence text, int newCursorPosition) {
                        imeIcHandled = true;
                        try {
                            if (text != null && text.length() > 0 && overlay instanceof NativeTouchOverlay) {
                                ((NativeTouchOverlay) overlay).handleCommittedText(text.toString());
                            }
                            resetImeSink(SENTINEL);
                            return true;
                        } finally {
                            imeIcHandled = false;
                        }
                    }

                    @Override
                    public boolean setComposingText(CharSequence text, int newCursorPosition) {
                        // Let the base EditText hold composing text so IME suggestions work cleanly;
                        // final text is delivered via commitText(), finishComposingText(), or TextWatcher.
                        return super.setComposingText(text, newCursorPosition);
                    }

                    @Override
                    public boolean finishComposingText() {
                        // Commit any word still sitting in the EditText when the IME finishes composing.
                        imeIcHandled = true;
                        try {
                            if (imeSink != null && overlay instanceof NativeTouchOverlay) {
                                String cur = imeSink.getText() != null ? imeSink.getText().toString() : "";
                                if (cur.length() > SENTINEL.length() && cur.startsWith(SENTINEL)) {
                                    ((NativeTouchOverlay) overlay).handleCommittedText(cur.substring(SENTINEL.length()));
                                    resetImeSink(SENTINEL);
                                }
                            }
                            return super.finishComposingText();
                        } finally {
                            imeIcHandled = false;
                        }
                    }

                    @Override
                    public boolean deleteSurroundingText(int beforeLength, int afterLength) {
                        imeIcHandled = true;
                        try {
                            if (beforeLength > 0 && overlay instanceof NativeTouchOverlay) {
                                NativeTouchOverlay nto = (NativeTouchOverlay) overlay;
                                for (int i = 0; i < beforeLength; i++) {
                                    nto.sendVirtualKey(8, true);
                                    nto.sendVirtualKey(8, false);
                                }
                            }
                            resetImeSink(SENTINEL);
                            return true;
                        } finally {
                            imeIcHandled = false;
                        }
                    }

                    @Override
                    public boolean deleteSurroundingTextInCodePoints(int beforeLength, int afterLength) {
                        return deleteSurroundingText(beforeLength, afterLength);
                    }

                    @Override
                    public boolean sendKeyEvent(KeyEvent event) {
                        if (overlay instanceof View.OnKeyListener
                                && ((View.OnKeyListener) overlay).onKey(overlay, event.getKeyCode(), event)) {
                            return true;
                        }
                        return super.sendKeyEvent(event);
                    }
                };
            }
        };
        imeSink.setSingleLine(true);
        imeSink.setImeOptions(
                android.view.inputmethod.EditorInfo.IME_ACTION_DONE
                | android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI
                | android.view.inputmethod.EditorInfo.IME_FLAG_NO_FULLSCREEN);
        imeSink.setInputType(
                android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                | android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        imeSink.setBackgroundColor(0x00000000);
        imeSink.setTextColor(0x00000000);
        imeSink.setCursorVisible(false);
        imeSink.setHighlightColor(0x00000000);
        imeSink.setFocusable(true);
        imeSink.setFocusableInTouchMode(true);
        imeSink.setVisibility(View.VISIBLE);
        imeSink.setAlpha(0f);
        imeUpdating = true;
        imeSink.setText(SENTINEL);
        imeSink.setSelection(SENTINEL.length());
        imeUpdating = false;
        imeSink.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_DONE
                    || actionId == android.view.inputmethod.EditorInfo.IME_ACTION_GO
                    || actionId == android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
                    || actionId == android.view.inputmethod.EditorInfo.IME_ACTION_SEND
                    || actionId == android.view.inputmethod.EditorInfo.IME_ACTION_NEXT) {
                if (overlay instanceof NativeTouchOverlay) {
                    NativeTouchOverlay nto = (NativeTouchOverlay) overlay;
                    nto.sendVirtualKey(13, true);
                    nto.sendVirtualKey(13, false);
                }
                hideSoftKeyboard();
                return true;
            }
            return false;
        });
        imeSink.setOnKeyListener((v, keyCode, event) -> {
            if (overlay instanceof View.OnKeyListener
                    && ((View.OnKeyListener) overlay).onKey(overlay, keyCode, event)) {
                return true;
            }
            return false;
        });
        imeSink.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            // Fallback for keyboards that mutate Editable directly instead of calling commitText.
            @Override public void afterTextChanged(android.text.Editable s) {
                if (imeUpdating || imeIcHandled || !(overlay instanceof NativeTouchOverlay)) return;
                String cur = s.toString();
                if (cur.equals(SENTINEL)) return;
                if (cur.isEmpty()) {
                    NativeTouchOverlay nto = (NativeTouchOverlay) overlay;
                    nto.sendVirtualKey(8, true);
                    nto.sendVirtualKey(8, false);
                    resetImeSink(SENTINEL);
                } else if (cur.length() > SENTINEL.length() && cur.startsWith(SENTINEL)) {
                    String added = cur.substring(SENTINEL.length());
                    // Wait while the IME is still composing a word.
                    int compStart = android.view.inputmethod.BaseInputConnection.getComposingSpanStart(s);
                    int compEnd = android.view.inputmethod.BaseInputConnection.getComposingSpanEnd(s);
                    if (compStart == -1 && compEnd == -1) {
                        ((NativeTouchOverlay) overlay).handleCommittedText(added);
                        resetImeSink(SENTINEL);
                    }
                } else if (!cur.startsWith(SENTINEL)) {
                    ((NativeTouchOverlay) overlay).handleCommittedText(cur);
                    resetImeSink(SENTINEL);
                }
            }
        });
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(1, 1);
        root.addView(imeSink, lp);
    }

    private void resetImeSink(final String sentinel) {
        if (imeSink == null) return;
        imeSink.post(() -> {
            if (imeSink == null) return;
            imeUpdating = true;
            imeSink.setText(sentinel);
            imeSink.setSelection(sentinel.length());
            imeUpdating = false;
        });
    }

    /**
     * Shows or hides Android's soft keyboard for Elin's in-game search bars / text fields.
     * Focuses the hidden EditText sink so modern IMEs commit text reliably over InputConnection.
     */
    private void hideSoftKeyboard() {
        android.view.inputmethod.InputMethodManager imm =
                (android.view.inputmethod.InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            View target = imeSink != null ? imeSink : mUnityPlayer;
            if (target != null && target.getWindowToken() != null) {
                imm.hideSoftInputFromWindow(target.getWindowToken(), 0);
            }
        }
        if (imeSink != null) imeSink.clearFocus();
        if (mUnityPlayer != null) mUnityPlayer.requestFocus();
        softKeyboardShown = false;
        hideSystemBars();
    }

    public void toggleSoftKeyboard() {
        android.view.inputmethod.InputMethodManager imm =
                (android.view.inputmethod.InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm == null || mUnityPlayer == null) return;
        if (softKeyboardShown) {
            hideSoftKeyboard();
        } else {
            final View target = imeSink != null ? imeSink : mUnityPlayer;
            resetImeSink("\u200B");
            target.requestFocus();
            target.post(() -> {
                target.requestFocus();
                imm.showSoftInput(target, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
            });
            softKeyboardShown = true;
            Log.i(TAG, "soft keyboard requested via hidden EditText IME sink");
        }
    }

    /**
     * The overlay's input (mouse and keyboard events made from the on-screen controls) into the
     * player. Positions are the player's own view coordinates (the overlay takes a boxed player's
     * margins off itself); the player scales them by its view's size (measured 2026-10-11).
     */
    public boolean injectInputEvent(InputEvent event) {
        return mUnityPlayer != null && mUnityPlayer.injectEvent(event);
    }

    // The NDK does not deliver ACTION_MULTIPLE key events; inject them.
    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_MULTIPLE) {
            if (overlay instanceof NativeTouchOverlay
                    && ((NativeTouchOverlay) overlay).handleCommittedText(event.getCharacters())) {
                return true;
            }
            return mUnityPlayer.injectEvent(event);
        }
        // Let the hidden EditText handle soft-keyboard keys, but intercept Back to close the keyboard cleanly.
        if (softKeyboardShown && imeSink != null && imeSink.hasFocus()) {
            if (event.getKeyCode() == KeyEvent.KEYCODE_BACK && event.getAction() == KeyEvent.ACTION_UP) {
                hideSoftKeyboard();
                return true;
            }
            return super.dispatchKeyEvent(event);
        }
        if (overlay instanceof View.OnKeyListener
                && ((View.OnKeyListener) overlay).onKey(overlay, event.getKeyCode(), event)) return true;
        return super.dispatchKeyEvent(event);
    }

    @Override public boolean dispatchGenericMotionEvent(MotionEvent event) {
        if (overlay instanceof View.OnGenericMotionListener
                && ((View.OnGenericMotionListener) overlay).onGenericMotion(overlay, event)) return true;
        return super.dispatchGenericMotionEvent(event);
    }

    // Events no view handled go straight to the player.
    @Override public boolean onKeyUp(int keyCode, KeyEvent event) { return mUnityPlayer.injectEvent(event); }
    @Override public boolean onKeyDown(int keyCode, KeyEvent event) { return mUnityPlayer.injectEvent(event); }
    @Override public boolean onTouchEvent(MotionEvent event) { return mUnityPlayer.injectEvent(event); }
    @Override public boolean onGenericMotionEvent(MotionEvent event) { return mUnityPlayer.injectEvent(event); }
}
