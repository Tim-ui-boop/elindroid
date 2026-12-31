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

    @Override
    public boolean onKey(View v, int keyCode, KeyEvent event) {
        if (host == null) return false;
        return host.injectInputEvent(event);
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
        nativeMouseMove(n[0], n[1]);
    }

    private void sendButton(float ox, float oy, int button, boolean down, String reason) {
        if (!ensureNative()) return;
        float[] n = toNormalized(ox, oy);
        Log.i(TAG, reason + " btn=" + button + (down ? " DOWN" : " UP")
                + " raw=(" + Math.round(ox) + "," + Math.round(oy) + ")"
                + " norm=(" + format3(n[0]) + "," + format3(n[1]) + ")");
        nativeMouseButton(button, down, n[0], n[1]);
    }

    private void sendClick(float ox, float oy, int button, String reason) {
        if (!ensureNative()) return;
        float[] n = toNormalized(ox, oy);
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
