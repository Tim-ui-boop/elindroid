package com.elindroid.ui;

import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

import com.winlator.winhandler.WinHandler;
import com.winlator.xserver.Pointer;
import com.winlator.xserver.XServer;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Basic touch -> mouse mapping for a mouse-driven game:
 *   tap          left click
 *   long press   right click (context menu)
 *   drag         move the pointer while the left button is held (drag & drop)
 *   two-finger   move the pointer without clicking (precise hover)
 *   pinch        mouse wheel up/down (zoom)
 *
 * All XServer lock/socket calls run off the UI thread on a single ordered executor
 * so a slow or stalled guest can never trigger an Android Input ANR.
 */
public class TouchOverlay extends View {
    private static final int LONG_PRESS_MS = 550;
    private static final float PINCH_STEP_DP = 24f;

    private final XServer xServer;
    private final WinHandler winHandler;
    private final float density;
    private final Runnable longPress;
    private final android.os.Handler handler = new android.os.Handler(android.os.Looper.getMainLooper());
    private final ExecutorService inputExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "ElinInput");
        t.setDaemon(true);
        return t;
    });

    private int activePointer = -1;
    private float downX, downY, lastX, lastY;
    private boolean moved, longPressed, twoFinger;
    private float pinchDist;
    private boolean dragging;
    private volatile boolean shutDown;
    private final AtomicInteger pendingMoveX = new AtomicInteger();
    private final AtomicInteger pendingMoveY = new AtomicInteger();
    private final AtomicBoolean moveQueued = new AtomicBoolean(false);
    private final Runnable drainMove = new Runnable() {
        @Override
        public void run() {
            moveQueued.set(false);
            if (shutDown) return;
            int sx = pendingMoveX.get();
            int sy = pendingMoveY.get();
            xServer.injectPointerMove(sx, sy);
        }
    };

    public TouchOverlay(android.content.Context context, XServer xServer, WinHandler winHandler) {
        super(context);
        this.xServer = xServer;
        this.winHandler = winHandler;
        density = context.getResources().getDisplayMetrics().density;
        longPress = () -> {
            if (!moved && activePointer != -1) {
                longPressed = true;
                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                click(Pointer.Button.BUTTON_RIGHT);
            }
        };
        setFocusable(true);
        setFocusableInTouchMode(true);
    }

    public ExecutorService getInputExecutor() {
        return inputExecutor;
    }

    public void shutdown() {
        shutDown = true;
        moveQueued.set(false);
        handler.removeCallbacks(longPress);
        inputExecutor.shutdownNow();
    }

    private void postInput(Runnable r) {
        if (shutDown) return;
        try {
            inputExecutor.execute(r);
        }
        catch (Exception ignored) {}
    }

    private void movePointer(float x, float y) {
        if (shutDown) return;
        int vw = getWidth(), vh = getHeight();
        int sx = vw > 0 ? Math.round(x * xServer.screenInfo.width / vw) : (int) x;
        int sy = vh > 0 ? Math.round(y * xServer.screenInfo.height / vh) : (int) y;
        pendingMoveX.set(sx);
        pendingMoveY.set(sy);
        if (moveQueued.compareAndSet(false, true)) {
            try {
                inputExecutor.execute(drainMove);
            }
            catch (Exception ignored) {
                moveQueued.set(false);
            }
        }
    }

    private void buttonPress(Pointer.Button button) {
        postInput(() -> xServer.injectPointerButtonPress(button));
    }

    private void buttonRelease(Pointer.Button button) {
        postInput(() -> xServer.injectPointerButtonRelease(button));
    }

    private void click(Pointer.Button button) {
        postInput(() -> {
            xServer.injectPointerButtonPress(button);
            xServer.injectPointerButtonRelease(button);
        });
    }

    private void wheel(int delta) {
        Pointer.Button button = delta > 0 ? Pointer.Button.BUTTON_SCROLL_UP : Pointer.Button.BUTTON_SCROLL_DOWN;
        postInput(() -> {
            xServer.injectPointerButtonPress(button);
            xServer.injectPointerButtonRelease(button);
        });
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        switch (action) {
            case MotionEvent.ACTION_DOWN:
                activePointer = event.getPointerId(0);
                downX = lastX = event.getX();
                downY = lastY = event.getY();
                moved = longPressed = twoFinger = dragging = false;
                movePointer(downX, downY);
                handler.postDelayed(longPress, LONG_PRESS_MS);
                return true;

            case MotionEvent.ACTION_POINTER_DOWN:
                if (event.getPointerCount() == 2) {
                    twoFinger = true;
                    handler.removeCallbacks(longPress);
                    if (dragging) {
                        buttonRelease(Pointer.Button.BUTTON_LEFT);
                        dragging = false;
                    }
                    pinchDist = distance(event);
                }
                return true;

            case MotionEvent.ACTION_MOVE:
                if (twoFinger && event.getPointerCount() >= 2) {
                    float d = distance(event);
                    float step = PINCH_STEP_DP * density;
                    if (Math.abs(d - pinchDist) >= step) {
                        wheel(d > pinchDist ? 120 : -120);
                        pinchDist = d;
                    }
                    return true;
                }
                int idx = event.findPointerIndex(activePointer);
                if (idx < 0) return true;
                float x = event.getX(idx), y = event.getY(idx);
                if (!moved && Math.hypot(x - downX, y - downY) > 8 * density) {
                    moved = true;
                    handler.removeCallbacks(longPress);
                }
                if (moved) {
                    movePointer(x, y);
                    if (!dragging && !longPressed) {
                        dragging = true;
                        buttonPress(Pointer.Button.BUTTON_LEFT);
                    }
                }
                lastX = x;
                lastY = y;
                return true;

            case MotionEvent.ACTION_POINTER_UP:
                if (event.getPointerCount() <= 2) twoFinger = false;
                return true;

            case MotionEvent.ACTION_UP:
                handler.removeCallbacks(longPress);
                if (dragging) {
                    buttonRelease(Pointer.Button.BUTTON_LEFT);
                    dragging = false;
                }
                else if (!moved && !longPressed) click(Pointer.Button.BUTTON_LEFT);
                activePointer = -1;
                return true;

            case MotionEvent.ACTION_CANCEL:
                handler.removeCallbacks(longPress);
                if (dragging) buttonRelease(Pointer.Button.BUTTON_LEFT);
                dragging = false;
                twoFinger = false;
                activePointer = -1;
                return true;
        }
        return true;
    }

    private static float distance(MotionEvent event) {
        float dx = event.getX(0) - event.getX(1), dy = event.getY(0) - event.getY(1);
        return (float) Math.hypot(dx, dy);
    }
}
