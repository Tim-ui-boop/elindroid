package com.elindroid.nativeunity;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.HapticFeedbackConstants;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;

/**
 * Simple direct touch-to-mouse overlay for the native Unity player.
 *
 * Elin uses Unity's legacy mouse API (Input.mousePosition, Input.GetMouseButton*,
 * StandaloneInputModule), not Android touch events. Instead of injecting synthetic SOURCE_MOUSE
 * MotionEvents through UnityPlayer.injectEvent(), this overlay sends normalized [0..1] player
 * coordinates and button edges over JNI directly to il2mono (pad.c), which overrides Unity's
 * legacy Input icalls and scales coordinates by Screen.width / Screen.height.
 *
 * Gestures:
 *   - Tap:          move cursor + left click
 *   - Drag:         left-click drag (drag items / pan)
 *   - Long press:   move cursor + right click (context menu / cancel)
 *   - Two-finger:   move cursor without clicking (hover / tooltips)
 *   - Pinch:        mouse wheel scroll up/down (zoom)
 */
public class NativeTouchOverlay extends View implements View.OnKeyListener, View.OnGenericMotionListener {
    private static final String TAG = "NativeTouch";
    private static final int LONG_PRESS_MS = 500;
    private static final float MOVE_SLOP_DP = 8f;
    private static final float PINCH_STEP_DP = 24f;
    private static final int CLICK_HOLD_MS = 40;

    private static final int BTN_LEFT = 0;
    private static final int BTN_RIGHT = 1;
    private static final int BTN_MIDDLE = 2;

    private static boolean nativeReady;
    private static boolean nativeFailed;

    private static native void nativeMouseMove(float nx, float ny);
    private static native void nativeMouseButton(int button, boolean down, float nx, float ny);
    private static native void nativeMouseScroll(float sx, float sy, float nx, float ny);
    private static native void nativeKey(int unityKeyCode, boolean down);
    private static native void nativeInputChar(int ch);
    private static native void nativeReleaseAllKeys();

    /** Last normalized mouse cursor position so virtual mouse/wheel buttons act at the cursor. */
    private float lastNormX = 0.5f, lastNormY = 0.5f;

    /** Called by the customizable virtual button overlay to inject any UnityEngine.KeyCode. */
    public void sendVirtualKey(int unityKeyCode, boolean down) {
        if (!ensureNative()) return;
        nativeKey(unityKeyCode, down);
    }

    /** Called by virtual mouse buttons (LMB/RMB/MMB) at the current cursor position. */
    public void sendVirtualMouseButton(int button, boolean down) {
        if (!ensureNative()) return;
        nativeMouseButton(button, down, lastNormX, lastNormY);
    }

    /** Called by virtual scroll wheel buttons at the current cursor position. */
    public void sendVirtualScroll(float vscroll) {
        if (!ensureNative()) return;
        nativeMouseScroll(0f, vscroll, lastNormX, lastNormY);
    }

    /** Releases all held virtual keys and mouse buttons (e.g. when pausing or entering editor). */
    public void releaseAllVirtualInputs() {
        if (!ensureNative()) return;
        nativeReleaseAllKeys();
    }

    private static boolean ensureNative() {
        if (nativeReady) return true;
        if (nativeFailed) return false;
        try {
            // libil2cpp.so is already loaded by UnityPlayer before touches arrive; this binds JNI.
            System.loadLibrary("il2cpp");
            nativeReady = true;
            Log.i(TAG, "virtual mouse JNI bound (libil2cpp)");
            return true;
        } catch (Throwable t) {
            nativeFailed = true;
            Log.e(TAG, "failed to bind virtual mouse JNI", t);
            return false;
        }
    }

    private final NativeUnityActivity host;
    private final float density;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Paint cursorFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint cursorStroke = new Paint(Paint.ANTI_ALIAS_FLAG);

    private int activePointerId = -1;
    private float downX, downY;
    private float cursorX = -1f, cursorY = -1f;
    private boolean moved, longPressed, dragging, twoFinger;
    private boolean loggedSizes;
    private float pinchDist;
    private int lastHardwareButtons;

    private final Runnable longPressRunnable = () -> {
        if (activePointerId >= 0 && !moved && !twoFinger && !dragging) {
            longPressed = true;
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            sendClick(downX, downY, BTN_RIGHT, "long-press");
        }
    };

    public NativeTouchOverlay(Context context) {
        super(context);
        this.host = (context instanceof NativeUnityActivity) ? (NativeUnityActivity) context : null;
        this.density = context.getResources().getDisplayMetrics().density;
        setFocusable(false);
        setFocusableInTouchMode(false);
        setWillNotDraw(false);

        cursorFill.setColor(0x66FFFFFF);
        cursorFill.setStyle(Paint.Style.FILL);
        cursorStroke.setColor(0xCC000000);
        cursorStroke.setStyle(Paint.Style.STROKE);
        cursorStroke.setStrokeWidth(Math.max(1.5f, 1.5f * density));
        Log.i(TAG, "overlay created (density=" + density + ")");
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (cursorX >= 0f && cursorY >= 0f) {
            float r = 4.5f * density;
            canvas.drawCircle(cursorX, cursorY, r, cursorFill);
            canvas.drawCircle(cursorX, cursorY, r, cursorStroke);
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (host == null) return false;
        logSizesOnce();

        // Hardware mouse/stylus events also feed the virtual mouse so Screen scaling matches.
        if (event.isFromSource(InputDevice.SOURCE_MOUSE)) {
            handleHardwareMouse(event);
            return true;
        }

        final int action = event.getActionMasked();
        switch (action) {
            case MotionEvent.ACTION_DOWN: {
                activePointerId = event.getPointerId(0);
                downX = event.getX(0);
                downY = event.getY(0);
                cursorX = downX;
                cursorY = downY;
                moved = false;
                longPressed = false;
                dragging = false;
                twoFinger = false;
                invalidate();
                sendMove(downX, downY);
                handler.removeCallbacks(longPressRunnable);
                handler.postDelayed(longPressRunnable, LONG_PRESS_MS);
                return true;
            }

            case MotionEvent.ACTION_POINTER_DOWN: {
                if (event.getPointerCount() == 2) {
                    handler.removeCallbacks(longPressRunnable);
                    if (dragging) {
                        sendButton(cursorX, cursorY, BTN_LEFT, false, "drag-cancel-2f");
                        dragging = false;
                    }
                    twoFinger = true;
                    moved = true;
                    pinchDist = distance(event);
                }
                return true;
            }

            case MotionEvent.ACTION_MOVE: {
                if (twoFinger && event.getPointerCount() >= 2) {
                    float d = distance(event);
                    float cx = (event.getX(0) + event.getX(1)) * 0.5f;
                    float cy = (event.getY(0) + event.getY(1)) * 0.5f;
                    cursorX = cx;
                    cursorY = cy;
                    invalidate();
                    float step = PINCH_STEP_DP * density;
                    if (Math.abs(d - pinchDist) >= step) {
                        float vscroll = d > pinchDist ? 1f : -1f;
                        pinchDist = d;
                        sendScroll(cx, cy, vscroll);
                    } else {
                        sendMove(cx, cy);
                    }
                    return true;
                }

                int idx = event.findPointerIndex(activePointerId);
                if (idx < 0) return true;
                float x = event.getX(idx);
                float y = event.getY(idx);
                if (!moved && Math.hypot(x - downX, y - downY) > MOVE_SLOP_DP * density) {
                    moved = true;
                    handler.removeCallbacks(longPressRunnable);
                }
                cursorX = x;
                cursorY = y;
                invalidate();
                if (moved && !longPressed) {
                    if (!dragging) {
                        dragging = true;
                        sendButton(downX, downY, BTN_LEFT, true, "drag-start");
                    }
                    sendMove(x, y);
                }
                return true;
            }

            case MotionEvent.ACTION_POINTER_UP: {
                if (event.getPointerCount() <= 2) {
                    twoFinger = false;
                }
                return true;
            }

            case MotionEvent.ACTION_UP: {
                handler.removeCallbacks(longPressRunnable);
                float x = event.getX();
                float y = event.getY();
                int idx = event.findPointerIndex(activePointerId);
                if (idx >= 0) {
                    x = event.getX(idx);
                    y = event.getY(idx);
                }
                cursorX = x;
                cursorY = y;
                invalidate();
                if (dragging) {
                    sendMove(x, y);
                    sendButton(x, y, BTN_LEFT, false, "drag-end");
                    dragging = false;
                } else if (!moved && !longPressed && !twoFinger) {
                    sendClick(downX, downY, BTN_LEFT, "tap");
                }
                activePointerId = -1;
                twoFinger = false;
                return true;
            }

            case MotionEvent.ACTION_CANCEL: {
                handler.removeCallbacks(longPressRunnable);
                if (dragging) {
                    sendButton(cursorX, cursorY, BTN_LEFT, false, "cancel");
                }
                dragging = false;
                twoFinger = false;
                activePointerId = -1;
                return true;
            }
        }
        return true;
    }

    /** Sends committed text (e.g. from Android's soft keyboard) into Unity's Event.PopEvent + Input.inputString. */
    public boolean handleCommittedText(String text) {
        if (text == null || text.isEmpty() || !ensureNative()) return false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\b') {
                nativeKey(8, true);
                nativeKey(8, false);
            } else if (c == '\r' || c == '\n') {
                nativeKey(13, true);
                nativeKey(13, false);
            } else if (c == '\t') {
                nativeKey(9, true);
                nativeKey(9, false);
            } else if (c >= 32) {
                nativeInputChar(c);
            }
        }
        return true;
    }

    @Override
    public boolean onKey(View v, int keyCode, KeyEvent event) {
        if (host == null) return false;
        int action = event.getAction();
        // Capture shifted/symbol/unicode characters from Android's soft keyboard directly.
        int uni = event.getUnicodeChar();
        boolean isPrintable = uni >= 32 && uni <= 0xFFFF;
        int uk = androidKeyCodeToUnity(keyCode);
        if (uk > 0 && ensureNative()) {
            if (action == KeyEvent.ACTION_DOWN) {
                boolean shiftedPrintable = isPrintable && (event.getMetaState() & KeyEvent.META_SHIFT_ON) != 0 && uni != uk;
                if (shiftedPrintable) {
                    nativeInputChar(uni);
                } else {
                    nativeKey(uk, true);
                }
                return true;
            } else if (action == KeyEvent.ACTION_UP) {
                nativeKey(uk, false);
                return true;
            }
        } else if (isPrintable && action == KeyEvent.ACTION_DOWN && ensureNative()) {
            nativeInputChar(uni);
            return true;
        }
        return host.injectInputEvent(event);
    }

    private static int androidKeyCodeToUnity(int keyCode) {
        if (keyCode >= KeyEvent.KEYCODE_A && keyCode <= KeyEvent.KEYCODE_Z)
            return 'a' + (keyCode - KeyEvent.KEYCODE_A);
        if (keyCode >= KeyEvent.KEYCODE_0 && keyCode <= KeyEvent.KEYCODE_9)
            return '0' + (keyCode - KeyEvent.KEYCODE_0);
        if (keyCode >= KeyEvent.KEYCODE_F1 && keyCode <= KeyEvent.KEYCODE_F12)
            return 282 + (keyCode - KeyEvent.KEYCODE_F1);
        if (keyCode >= KeyEvent.KEYCODE_NUMPAD_0 && keyCode <= KeyEvent.KEYCODE_NUMPAD_9)
            return 256 + (keyCode - KeyEvent.KEYCODE_NUMPAD_0);
        switch (keyCode) {
            case KeyEvent.KEYCODE_SPACE: return 32;
            case KeyEvent.KEYCODE_ENTER: return 13;
            case KeyEvent.KEYCODE_ESCAPE: return 27;
            case KeyEvent.KEYCODE_TAB: return 9;
            case KeyEvent.KEYCODE_DEL: return 8;
            case KeyEvent.KEYCODE_FORWARD_DEL: return 127;
            case KeyEvent.KEYCODE_INSERT: return 277;
            case KeyEvent.KEYCODE_MOVE_HOME: return 278;
            case KeyEvent.KEYCODE_MOVE_END: return 279;
            case KeyEvent.KEYCODE_PAGE_UP: return 280;
            case KeyEvent.KEYCODE_PAGE_DOWN: return 281;
            case KeyEvent.KEYCODE_DPAD_UP: return 273;
            case KeyEvent.KEYCODE_DPAD_DOWN: return 274;
            case KeyEvent.KEYCODE_DPAD_RIGHT: return 275;
            case KeyEvent.KEYCODE_DPAD_LEFT: return 276;
            case KeyEvent.KEYCODE_SHIFT_LEFT: return 304;
            case KeyEvent.KEYCODE_SHIFT_RIGHT: return 303;
            case KeyEvent.KEYCODE_CTRL_LEFT: return 306;
            case KeyEvent.KEYCODE_CTRL_RIGHT: return 305;
            case KeyEvent.KEYCODE_ALT_LEFT: return 308;
            case KeyEvent.KEYCODE_ALT_RIGHT: return 307;
            case KeyEvent.KEYCODE_META_LEFT: return 310;
            case KeyEvent.KEYCODE_META_RIGHT: return 309;
            case KeyEvent.KEYCODE_CAPS_LOCK: return 301;
            case KeyEvent.KEYCODE_NUM_LOCK: return 300;
            case KeyEvent.KEYCODE_SCROLL_LOCK: return 302;
            case KeyEvent.KEYCODE_MINUS: return 45;
            case KeyEvent.KEYCODE_EQUALS: return 61;
            case KeyEvent.KEYCODE_LEFT_BRACKET: return 91;
            case KeyEvent.KEYCODE_RIGHT_BRACKET: return 93;
            case KeyEvent.KEYCODE_BACKSLASH: return 92;
            case KeyEvent.KEYCODE_SEMICOLON: return 59;
            case KeyEvent.KEYCODE_APOSTROPHE: return 39;
            case KeyEvent.KEYCODE_GRAVE: return 96;
            case KeyEvent.KEYCODE_COMMA: return 44;
            case KeyEvent.KEYCODE_PERIOD: return 46;
            case KeyEvent.KEYCODE_SLASH: return 47;
            case KeyEvent.KEYCODE_NUMPAD_DOT: return 266;
            case KeyEvent.KEYCODE_NUMPAD_DIVIDE: return 267;
            case KeyEvent.KEYCODE_NUMPAD_MULTIPLY: return 268;
            case KeyEvent.KEYCODE_NUMPAD_SUBTRACT: return 269;
            case KeyEvent.KEYCODE_NUMPAD_ADD: return 270;
            case KeyEvent.KEYCODE_NUMPAD_ENTER: return 271;
            case KeyEvent.KEYCODE_NUMPAD_EQUALS: return 272;
            case KeyEvent.KEYCODE_BREAK: return 19;
            case KeyEvent.KEYCODE_SYSRQ: return 316;
            case KeyEvent.KEYCODE_MENU: return 319;
            default: return 0;
        }
    }

    @Override
    public boolean onGenericMotion(View v, MotionEvent event) {
        if (host == null) return false;
        if (event.isFromSource(InputDevice.SOURCE_MOUSE)) {
            logSizesOnce();
            handleHardwareMouse(event);
            return true;
        }
        return false;
    }

    private void handleHardwareMouse(MotionEvent event) {
        float x = event.getX();
        float y = event.getY();
        cursorX = x;
        cursorY = y;
        invalidate();

        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_SCROLL) {
            float v = event.getAxisValue(MotionEvent.AXIS_VSCROLL);
            if (v != 0f) sendScroll(x, y, v);
            return;
        }

        int buttons = event.getButtonState();
        int changed = buttons ^ lastHardwareButtons;
        lastHardwareButtons = buttons;
        if (changed == 0) {
            sendMove(x, y);
            return;
        }
        if ((changed & MotionEvent.BUTTON_PRIMARY) != 0) {
            sendButton(x, y, BTN_LEFT, (buttons & MotionEvent.BUTTON_PRIMARY) != 0, "hw-mouse");
        }
        if ((changed & MotionEvent.BUTTON_SECONDARY) != 0) {
            sendButton(x, y, BTN_RIGHT, (buttons & MotionEvent.BUTTON_SECONDARY) != 0, "hw-mouse");
        }
        if ((changed & MotionEvent.BUTTON_TERTIARY) != 0) {
            sendButton(x, y, BTN_MIDDLE, (buttons & MotionEvent.BUTTON_TERTIARY) != 0, "hw-mouse");
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        handler.removeCallbacks(longPressRunnable);
        super.onDetachedFromWindow();
    }

    private void logSizesOnce() {
        if (loggedSizes) return;
        loggedSizes = true;
        View player = host != null ? host.mUnityPlayer : null;
        int pw = player != null ? player.getWidth() : -1;
        int ph = player != null ? player.getHeight() : -1;
        Log.i(TAG, "sizes: overlay=" + getWidth() + "x" + getHeight() + " player=" + pw + "x" + ph);
    }

    /** Convert overlay view coords to normalized [0..1] player coords (top-left origin). */
    private float[] toNormalized(float ox, float oy) {
        View player = host != null ? host.mUnityPlayer : null;
        float w = (player != null && player.getWidth() > 0) ? player.getWidth() : getWidth();
        float h = (player != null && player.getHeight() > 0) ? player.getHeight() : getHeight();
        if (w <= 0f || h <= 0f) return new float[] { 0.5f, 0.5f };

        float px = ox;
        float py = oy;
        if (player != null && player.getWidth() > 0 && player.getHeight() > 0) {
            int[] oLoc = new int[2];
            int[] pLoc = new int[2];
            getLocationOnScreen(oLoc);
            player.getLocationOnScreen(pLoc);
            px = ox + oLoc[0] - pLoc[0];
            py = oy + oLoc[1] - pLoc[1];
        }
        float nx = Math.max(0f, Math.min(px / w, 1f));
        float ny = Math.max(0f, Math.min(py / h, 1f));
        return new float[] { nx, ny };
    }

    private void sendMove(float ox, float oy) {
        if (!ensureNative()) return;
        float[] n = toNormalized(ox, oy);
        lastNormX = n[0];
        lastNormY = n[1];
        nativeMouseMove(n[0], n[1]);
    }

    private void sendButton(float ox, float oy, int button, boolean down, String reason) {
        if (!ensureNative()) return;
        float[] n = toNormalized(ox, oy);
        lastNormX = n[0];
        lastNormY = n[1];
        Log.i(TAG, reason + " btn=" + button + (down ? " DOWN" : " UP")
                + " raw=(" + Math.round(ox) + "," + Math.round(oy) + ")"
                + " norm=(" + format3(n[0]) + "," + format3(n[1]) + ")");
        nativeMouseButton(button, down, n[0], n[1]);
    }

    private void sendClick(float ox, float oy, int button, String reason) {
        if (!ensureNative()) return;
        float[] n = toNormalized(ox, oy);
        lastNormX = n[0];
        lastNormY = n[1];
        Log.i(TAG, reason + " click btn=" + button
                + " raw=(" + Math.round(ox) + "," + Math.round(oy) + ")"
                + " norm=(" + format3(n[0]) + "," + format3(n[1]) + ")");
        nativeMouseMove(n[0], n[1]);
        nativeMouseButton(button, true, n[0], n[1]);
        final float fnx = n[0], fny = n[1];
        handler.postDelayed(() -> {
            if (ensureNative()) {
                nativeMouseButton(button, false, fnx, fny);
            }
        }, CLICK_HOLD_MS);
    }

    private void sendScroll(float ox, float oy, float vscroll) {
        if (!ensureNative()) return;
        float[] n = toNormalized(ox, oy);
        lastNormX = n[0];
        lastNormY = n[1];
        Log.i(TAG, "scroll v=" + vscroll + " norm=(" + format3(n[0]) + "," + format3(n[1]) + ")");
        nativeMouseScroll(0f, vscroll, n[0], n[1]);
    }

    private static String format3(float v) {
        return String.valueOf(Math.round(v * 1000f) / 1000f);
    }

    private static float distance(MotionEvent event) {
        float dx = event.getX(0) - event.getX(1);
        float dy = event.getY(0) - event.getY(1);
        return (float) Math.hypot(dx, dy);
    }
}
