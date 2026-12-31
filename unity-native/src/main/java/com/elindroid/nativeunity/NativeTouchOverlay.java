package com.elindroid.nativeunity;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.HapticFeedbackConstants;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;

/**
 * Winlator-style touch-to-mouse overlay for the native Unity player.
 *
 * Elin uses Unity's legacy mouse API (Input.GetMouseButton*, Input.mousePosition, StandaloneInputModule),
 * not Input.GetTouch(). Unity's Android player translates SOURCE_MOUSE events into real mouse position
 * and button state, so this overlay converts touch gestures into SOURCE_MOUSE events injected into
 * NativeUnityActivity.injectInputEvent():
 *
 *   - Tap:          move cursor to tap + left click
 *   - Drag:         move cursor while left button is held (drag & drop / map scroll)
 *   - Long press:   move cursor + right click (context menu / cancel)
 *   - Two-finger:   move cursor without clicking (hover / tooltips)
 *   - Pinch:        mouse wheel scroll up/down (zoom)
 *
 * Works in absolute (direct tap) mode by default, matching Winlator's direct mouse mode.
 * Coordinates are mapped into the player view's own bounds (so boxed aspect ratios work cleanly).
 */
public class NativeTouchOverlay extends View implements View.OnKeyListener, View.OnGenericMotionListener {
    private static final int LONG_PRESS_MS = 500;
    private static final float MOVE_SLOP_DP = 8f;
    private static final float PINCH_STEP_DP = 24f;
    private static final int CLICK_HOLD_MS = 35;

    private final NativeUnityActivity host;
    private final float density;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Paint cursorFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint cursorStroke = new Paint(Paint.ANTI_ALIAS_FLAG);

    private int activePointerId = -1;
    private float downX, downY;
    private float cursorX = -1f, cursorY = -1f;
    private boolean moved, longPressed, dragging, twoFinger;
    private boolean leftDown;
    private float pinchDist;
    private long mouseDownTime;
    private boolean hovered;

    private final Runnable longPressRunnable = () -> {
        if (activePointerId >= 0 && !moved && !twoFinger && !dragging) {
            longPressed = true;
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            sendMouseClick(downX, downY, MotionEvent.BUTTON_SECONDARY);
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
        // Pass through genuine hardware mouse/stylus events with minimal interference
        if (event.isFromSource(InputDevice.SOURCE_MOUSE)) {
            float[] p = toPlayerCoords(event.getX(), event.getY());
            cursorX = event.getX();
            cursorY = event.getY();
            invalidate();
            MotionEvent copy = MotionEvent.obtain(event);
            copy.setLocation(p[0], p[1]);
            host.injectInputEvent(copy);
            copy.recycle();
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
                sendMouseMove(downX, downY, 0);
                handler.removeCallbacks(longPressRunnable);
                handler.postDelayed(longPressRunnable, LONG_PRESS_MS);
                return true;
            }

            case MotionEvent.ACTION_POINTER_DOWN: {
                if (event.getPointerCount() == 2) {
                    handler.removeCallbacks(longPressRunnable);
                    if (dragging) {
                        sendMouseButton(cursorX, cursorY, MotionEvent.ACTION_UP,
                                MotionEvent.BUTTON_PRIMARY, 0);
                        dragging = false;
                        leftDown = false;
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
                    float step = PINCH_STEP_DP * density;
                    if (Math.abs(d - pinchDist) >= step) {
                        float vscroll = d > pinchDist ? 1f : -1f;
                        pinchDist = d;
                        float cx = (event.getX(0) + event.getX(1)) * 0.5f;
                        float cy = (event.getY(0) + event.getY(1)) * 0.5f;
                        cursorX = cx;
                        cursorY = cy;
                        invalidate();
                        sendMouseScroll(cx, cy, vscroll);
                    } else {
                        float cx = (event.getX(0) + event.getX(1)) * 0.5f;
                        float cy = (event.getY(0) + event.getY(1)) * 0.5f;
                        cursorX = cx;
                        cursorY = cy;
                        invalidate();
                        sendMouseMove(cx, cy, 0);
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
                        leftDown = true;
                        sendMouseButton(downX, downY, MotionEvent.ACTION_DOWN,
                                MotionEvent.BUTTON_PRIMARY, MotionEvent.BUTTON_PRIMARY);
                    }
                    sendMouseMove(x, y, leftDown ? MotionEvent.BUTTON_PRIMARY : 0);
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
                    sendMouseMove(x, y, MotionEvent.BUTTON_PRIMARY);
                    sendMouseButton(x, y, MotionEvent.ACTION_UP,
                            MotionEvent.BUTTON_PRIMARY, 0);
                    dragging = false;
                    leftDown = false;
                } else if (!moved && !longPressed && !twoFinger) {
                    // Use the lift position so slightly imprecise taps still land cleanly;
                    // fallback to downX/downY if the pointer vanished.
                    sendMouseClick(downX, downY, MotionEvent.BUTTON_PRIMARY);
                }
                activePointerId = -1;
                twoFinger = false;
                return true;
            }

            case MotionEvent.ACTION_CANCEL: {
                handler.removeCallbacks(longPressRunnable);
                if (dragging || leftDown) {
                    sendMouseButton(cursorX, cursorY, MotionEvent.ACTION_UP,
                            MotionEvent.BUTTON_PRIMARY, 0);
                }
                dragging = false;
                leftDown = false;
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
            float[] p = toPlayerCoords(event.getX(), event.getY());
            cursorX = event.getX();
            cursorY = event.getY();
            invalidate();
            MotionEvent copy = MotionEvent.obtain(event);
            copy.setLocation(p[0], p[1]);
            boolean handled = host.injectInputEvent(copy);
            copy.recycle();
            return handled;
        }
        return false;
    }

    @Override
    protected void onDetachedFromWindow() {
        handler.removeCallbacks(longPressRunnable);
        super.onDetachedFromWindow();
    }

    /** Convert overlay view coords to the underlying UnityPlayer view coords (handles boxed aspect). */
    private float[] toPlayerCoords(float ox, float oy) {
        View player = host != null ? host.mUnityPlayer : null;
        if (player == null || player.getWidth() <= 0 || player.getHeight() <= 0) {
            return new float[] { ox, oy };
        }
        int[] oLoc = new int[2];
        int[] pLoc = new int[2];
        getLocationOnScreen(oLoc);
        player.getLocationOnScreen(pLoc);
        float px = ox + oLoc[0] - pLoc[0];
        float py = oy + oLoc[1] - pLoc[1];
        px = Math.max(0f, Math.min(px, player.getWidth() - 1));
        py = Math.max(0f, Math.min(py, player.getHeight() - 1));
        return new float[] { px, py };
    }

    private void sendMouseClick(float ox, float oy, int button) {
        // Send a hover move before the click so StandaloneInputModule updates pointerEnter.
        // Only send the button press right after if the user didn't start dragging or long-pressing.
        sendMouseMove(ox, oy, 0);
        // Short hold so Unity's per-frame legacy Input.GetMouseButtonDown/Up always catches both edges.
        sendMouseButton(ox, oy, MotionEvent.ACTION_DOWN, button, button);
        handler.postDelayed(() -> sendMouseButton(ox, oy, MotionEvent.ACTION_UP, button, 0), CLICK_HOLD_MS);
    }

    private void sendMouseMove(float ox, float oy, int buttonState) {
        long now = SystemClock.uptimeMillis();
        if (!hovered && buttonState == 0) {
            dispatchMouse(now, now, MotionEvent.ACTION_HOVER_ENTER, ox, oy, 0, 0, 0f);
            hovered = true;
        }
        int action = buttonState != 0 ? MotionEvent.ACTION_MOVE : MotionEvent.ACTION_HOVER_MOVE;
        long down = buttonState != 0 ? mouseDownTime : now;
        dispatchMouse(down, now, action, ox, oy, 0, buttonState, 0f);
    }

    private void sendMouseButton(float ox, float oy, int touchAction, int actionButton, int newButtonState) {
        long now = SystemClock.uptimeMillis();
        if (touchAction == MotionEvent.ACTION_DOWN) {
            mouseDownTime = now;
            // Unity 2021.3's Android input handler maps SOURCE_MOUSE ACTION_DOWN/UP to button 0
            // (left click) and ACTION_BUTTON_PRESS/RELEASE with actionButton for secondary/middle.
            if (actionButton == MotionEvent.BUTTON_PRIMARY) {
                dispatchMouse(mouseDownTime, now, MotionEvent.ACTION_DOWN, ox, oy, actionButton, newButtonState, 0f);
            } else {
                // Send both DOWN (for native engines that track pressed buttons off pointer down)
                // and BUTTON_PRESS (for Android 23+ generic mouse handlers) with secondary buttonState.
                dispatchMouse(mouseDownTime, now, MotionEvent.ACTION_DOWN, ox, oy, actionButton, newButtonState, 0f);
                dispatchMouse(mouseDownTime, now, MotionEvent.ACTION_BUTTON_PRESS, ox, oy, actionButton, newButtonState, 0f);
            }
        } else {
            if (actionButton == MotionEvent.BUTTON_PRIMARY) {
                dispatchMouse(mouseDownTime, now, MotionEvent.ACTION_UP, ox, oy, actionButton, newButtonState, 0f);
            } else {
                dispatchMouse(mouseDownTime, now, MotionEvent.ACTION_BUTTON_RELEASE, ox, oy, actionButton, newButtonState, 0f);
                dispatchMouse(mouseDownTime, now, MotionEvent.ACTION_UP, ox, oy, actionButton, newButtonState, 0f);
            }
            dispatchMouse(now, now, MotionEvent.ACTION_HOVER_MOVE, ox, oy, 0, newButtonState, 0f);
        }
    }

    private void sendMouseScroll(float ox, float oy, float vscroll) {
        long now = SystemClock.uptimeMillis();
        dispatchMouse(now, now, MotionEvent.ACTION_SCROLL, ox, oy, 0, 0, vscroll);
    }

    private void dispatchMouse(long downTime, long eventTime, int action, float ox, float oy,
                               int actionButton, int buttonState, float vscroll) {
        float[] p = toPlayerCoords(ox, oy);
        MotionEvent.PointerProperties[] props = new MotionEvent.PointerProperties[1];
        props[0] = new MotionEvent.PointerProperties();
        props[0].id = 0;
        props[0].toolType = MotionEvent.TOOL_TYPE_MOUSE;

        MotionEvent.PointerCoords[] coords = new MotionEvent.PointerCoords[1];
        coords[0] = new MotionEvent.PointerCoords();
        coords[0].x = p[0];
        coords[0].y = p[1];
        coords[0].pressure = (buttonState != 0) ? 1f : 0f;
        coords[0].size = 1f;
        if (action == MotionEvent.ACTION_SCROLL) {
            coords[0].setAxisValue(MotionEvent.AXIS_VSCROLL, vscroll);
        }

        MotionEvent ev = MotionEvent.obtain(
                downTime,
                eventTime,
                action,
                1,
                props,
                coords,
                0,
                buttonState,
                1f,
                1f,
                0,
                0,
                InputDevice.SOURCE_MOUSE,
                0
        );
        if (android.os.Build.VERSION.SDK_INT >= 23 && actionButton != 0
                && (action == MotionEvent.ACTION_BUTTON_PRESS || action == MotionEvent.ACTION_BUTTON_RELEASE)) {
            try {
                java.lang.reflect.Method m = MotionEvent.class.getMethod("setActionButton", int.class);
                m.invoke(ev, actionButton);
            } catch (Throwable ignored) {
                // On Android 23+ this always succeeds; fallback still carries buttonState.
            }
        }
        host.injectInputEvent(ev);
        ev.recycle();
    }

    private static float distance(MotionEvent event) {
        float dx = event.getX(0) - event.getX(1);
        float dy = event.getY(0) - event.getY(1);
        return (float) Math.hypot(dx, dy);
    }
}
