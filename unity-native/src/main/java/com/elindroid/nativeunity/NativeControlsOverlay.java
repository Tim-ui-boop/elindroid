package com.elindroid.nativeunity;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.os.Handler;
import android.os.Looper;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

import com.elindroid.nativeunity.NativeControlsProfile.Element;
import com.elindroid.nativeunity.NativeControlsProfile.ElementType;
import com.elindroid.nativeunity.NativeControlsProfile.Shape;

import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;

/**
 * GameNative/Winlator-style customizable on-screen virtual controller overlay for ElinDroid Native.
 *
 * Play mode:
 *   - Multi-touch simultaneous buttons, sticky toggle keys (Shift/Ctrl/Alt/etc.), mouse buttons,
 *     scroll wheel taps, and an 8-way sliding D-pad.
 *   - Empty areas return false so touches pass cleanly to NativeTouchOverlay underneath.
 *
 * Edit mode:
 *   - Displays an alignment grid, highlights the selected element, lets the user drag anywhere
 *     with optional grid snapping, and triggers property editing on tap/double-tap.
 */
public class NativeControlsOverlay extends View {
    public interface Listener {
        void onSelectionChanged(Element element);
        void onEditRequested(Element element);
    }

    private static final float BASE_BUTTON_DP = 46f;
    private static final float BASE_DPAD_DP = 112f;
    private static final float GRID_DP = 16f;
    private static final long DOUBLE_TAP_MS = 320L;
    private static final int SCROLL_REPEAT_MS = 120;

    private final NativeTouchOverlay inputSink;
    private final float density;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private NativeControlsProfile profile;
    private Listener listener;
    private boolean overlayVisible = true;
    private boolean editMode;
    private Element selectedElement;

    // Active multi-touch state in Play mode
    private final Map<Integer, Element> pointerElement = new HashMap<>();
    private final Map<Element, Integer> activeTouchCount = new IdentityHashMap<>();
    private final Map<Element, Boolean> toggleState = new IdentityHashMap<>();
    private final Map<Element, boolean[]> dpadDirs = new IdentityHashMap<>();
    private final Map<Integer, int[]> pointerDpadMask = new HashMap<>();
    private final Map<String, Integer> bindingRefCount = new HashMap<>();

    // Edit mode drag state
    private int dragPointerId = -1;
    private Element dragElement;
    private float dragOffsetX, dragOffsetY;
    private float dragStartX, dragStartY;
    private boolean dragMoved;
    private long lastTapTime;
    private Element lastTapElement;

    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint gridPaint = new Paint();
    private final RectF tmpRect = new RectF();
    private final Path tmpPath = new Path();

    public NativeControlsOverlay(Context context, NativeTouchOverlay inputSink) {
        super(context);
        this.inputSink = inputSink;
        this.density = context.getResources().getDisplayMetrics().density;
        this.profile = NativeControlsProfile.loadActive(context);
        this.overlayVisible = NativeControlsProfile.isOverlayVisible(context);

        strokePaint.setStyle(Paint.Style.STROKE);
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setFakeBoldText(true);
        gridPaint.setColor(0x33FFFFFF);
        gridPaint.setStrokeWidth(Math.max(1f, density * 0.7f));
    }

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    public NativeControlsProfile getProfile() {
        return profile;
    }

    public void setProfile(NativeControlsProfile profile) {
        releaseAll();
        this.profile = profile != null ? profile : NativeControlsProfile.elinDefault();
        this.selectedElement = null;
        if (listener != null) listener.onSelectionChanged(null);
        invalidate();
    }

    public boolean isOverlayVisible() {
        return overlayVisible;
    }

    public void setOverlayVisible(boolean visible) {
        if (this.overlayVisible == visible) return;
        this.overlayVisible = visible;
        if (!visible) releaseAll();
        NativeControlsProfile.setOverlayVisible(getContext(), visible);
        invalidate();
    }

    public boolean isEditMode() {
        return editMode;
    }

    public void setEditMode(boolean edit) {
        if (this.editMode == edit) return;
        releaseAll();
        this.editMode = edit;
        this.dragPointerId = -1;
        this.dragElement = null;
        if (!edit) {
            this.selectedElement = null;
            NativeControlsProfile.save(getContext(), profile);
        }
        if (listener != null) listener.onSelectionChanged(selectedElement);
        invalidate();
    }

    public Element getSelectedElement() {
        return selectedElement;
    }

    public void addElement(Element el) {
        if (el == null) return;
        profile.elements.add(el);
        selectedElement = el;
        NativeControlsProfile.save(getContext(), profile);
        if (listener != null) listener.onSelectionChanged(el);
        invalidate();
    }

    public void duplicateSelected() {
        if (selectedElement == null) return;
        Element copy = selectedElement.copy();
        profile.elements.add(copy);
        selectedElement = copy;
        NativeControlsProfile.save(getContext(), profile);
        if (listener != null) listener.onSelectionChanged(copy);
        invalidate();
    }

    public void deleteSelected() {
        if (selectedElement == null) return;
        profile.elements.remove(selectedElement);
        selectedElement = null;
        NativeControlsProfile.save(getContext(), profile);
        if (listener != null) listener.onSelectionChanged(null);
        invalidate();
    }

    public void releaseAll() {
        pointerElement.clear();
        activeTouchCount.clear();
        toggleState.clear();
        dpadDirs.clear();
        pointerDpadMask.clear();
        bindingRefCount.clear();
        handler.removeCallbacksAndMessages(null);
        if (inputSink != null) {
            inputSink.releaseAllVirtualInputs();
        }
        invalidate();
    }

    @Override
    protected void onDetachedFromWindow() {
        releaseAll();
        super.onDetachedFromWindow();
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (!overlayVisible && !editMode) return false;
        if (editMode) return handleEditTouch(event);
        return handlePlayTouch(event);
    }

    // ------------------------------------------------------------------ Play mode

    private boolean handlePlayTouch(MotionEvent event) {
        int action = event.getActionMasked();
        int idx = event.getActionIndex();
        int pid = event.getPointerId(idx);

        switch (action) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_POINTER_DOWN: {
                float x = event.getX(idx);
                float y = event.getY(idx);
                Element hit = hitTest(x, y);
                if (hit == null) {
                    return action != MotionEvent.ACTION_DOWN;
                }
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                pointerElement.put(pid, hit);
                if (hit.type == ElementType.D_PAD) {
                    updateDpadPointer(pid, hit, x, y);
                } else {
                    pressButton(hit);
                }
                invalidate();
                return true;
            }

            case MotionEvent.ACTION_MOVE: {
                boolean any = false;
                for (int i = 0; i < event.getPointerCount(); i++) {
                    int id = event.getPointerId(i);
                    Element el = pointerElement.get(id);
                    if (el != null) {
                        any = true;
                        if (el.type == ElementType.D_PAD) {
                            updateDpadPointer(id, el, event.getX(i), event.getY(i));
                        }
                    }
                }
                if (any) invalidate();
                return any;
            }

            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP: {
                Element el = pointerElement.remove(pid);
                if (el == null) return false;
                if (el.type == ElementType.D_PAD) {
                    clearDpadPointer(pid, el);
                } else {
                    releaseButton(el);
                }
                invalidate();
                return true;
            }

            case MotionEvent.ACTION_CANCEL: {
                releaseAll();
                return true;
            }
        }
        return false;
    }

    private void pressButton(Element el) {
        NativeInputBinding b = el.bindings[0];
        if (el.toggleSwitch && b != null && !b.isScroll() && !b.isAction()) {
            boolean nowOn = !Boolean.TRUE.equals(toggleState.get(el));
            toggleState.put(el, nowOn);
            setBindingHeld(b, nowOn);
            return;
        }
        int cur = activeTouchCount.containsKey(el) ? activeTouchCount.get(el) : 0;
        activeTouchCount.put(el, cur + 1);
        if (cur == 0) {
            if (b != null && b.isAction()) {
                if (getContext() instanceof NativeUnityActivity) {
                    ((NativeUnityActivity) getContext()).toggleSoftKeyboard();
                }
            } else if (b != null && b.isScroll()) {
                fireScrollPulse(el, b);
            } else {
                setBindingHeld(b, true);
            }
        }
    }

    private void fireScrollPulse(final Element el, final NativeInputBinding b) {
        Integer cur = activeTouchCount.get(el);
        if (cur == null || cur <= 0 || inputSink == null) return;
        inputSink.sendVirtualScroll((float) b.code);
        handler.postDelayed(() -> fireScrollPulse(el, b), SCROLL_REPEAT_MS);
    }

    private void releaseButton(Element el) {
        if (el.toggleSwitch && el.bindings[0] != null && !el.bindings[0].isScroll() && !el.bindings[0].isAction()) return;
        Integer curObj = activeTouchCount.get(el);
        int cur = curObj != null ? curObj : 0;
        if (cur <= 1) {
            activeTouchCount.remove(el);
            if (el.bindings[0] != null && !el.bindings[0].isScroll() && !el.bindings[0].isAction()) {
                setBindingHeld(el.bindings[0], false);
            }
        } else {
            activeTouchCount.put(el, cur - 1);
        }
    }

    private void updateDpadPointer(int pid, Element el, float x, float y) {
        float cx = elemCenterX(el);
        float cy = elemCenterY(el);
        float r = elemHalfW(el);
        float dx = x - cx;
        float dy = y - cy;
        float dist = (float) Math.hypot(dx, dy);

        int[] next = new int[4]; // UP, RIGHT, DOWN, LEFT
        if (dist > r * 0.22f) {
            double angle = Math.toDegrees(Math.atan2(dy, dx)); // -180..180, right=0, down=90
            if (angle >= -157.5 && angle <= -22.5) next[0] = 1; // UP
            if (angle >= -67.5 && angle <= 67.5) next[1] = 1;   // RIGHT
            if (angle >= 22.5 && angle <= 157.5) next[2] = 1;   // DOWN
            if (angle >= 112.5 || angle <= -112.5) next[3] = 1; // LEFT
        }

        int[] prev = pointerDpadMask.get(pid);
        if (prev == null) prev = new int[4];
        boolean[] visual = dpadDirs.get(el);
        if (visual == null) {
            visual = new boolean[4];
            dpadDirs.put(el, visual);
        }
        for (int i = 0; i < 4; i++) {
            if (next[i] != prev[i]) {
                setBindingHeld(el.bindings[i], next[i] == 1);
            }
            visual[i] = next[i] == 1;
        }
        pointerDpadMask.put(pid, next);
    }

    private void clearDpadPointer(int pid, Element el) {
        int[] prev = pointerDpadMask.remove(pid);
        if (prev != null) {
            for (int i = 0; i < 4; i++) {
                if (prev[i] == 1) setBindingHeld(el.bindings[i], false);
            }
        }
        boolean[] visual = new boolean[4];
        for (Map.Entry<Integer, Element> e : pointerElement.entrySet()) {
            if (e.getValue() == el) {
                int[] m = pointerDpadMask.get(e.getKey());
                if (m != null) {
                    for (int i = 0; i < 4; i++) if (m[i] == 1) visual[i] = true;
                }
            }
        }
        dpadDirs.put(el, visual);
    }

    private void setBindingHeld(NativeInputBinding b, boolean down) {
        if (b == null || b.isNone() || b.isAction() || inputSink == null) return;
        if (b.isScroll()) {
            if (down) inputSink.sendVirtualScroll((float) b.code);
            return;
        }
        boolean send = false;
        int cur = bindingRefCount.containsKey(b.id) ? bindingRefCount.get(b.id) : 0;
        if (down) {
            bindingRefCount.put(b.id, cur + 1);
            if (cur == 0) send = true;
        } else if (cur > 0) {
            if (cur == 1) {
                bindingRefCount.remove(b.id);
                send = true;
            } else {
                bindingRefCount.put(b.id, cur - 1);
            }
        }
        if (!send) return;
        if (b.isKey()) {
            inputSink.sendVirtualKey(b.code, down);
        } else if (b.isMouseButton()) {
            inputSink.sendVirtualMouseButton(b.code, down);
        }
    }

    // ------------------------------------------------------------------ Edit mode

    private boolean handleEditTouch(MotionEvent event) {
        int action = event.getActionMasked();
        switch (action) {
            case MotionEvent.ACTION_DOWN: {
                float x = event.getX();
                float y = event.getY();
                Element hit = hitTest(x, y);
                selectedElement = hit;
                if (listener != null) listener.onSelectionChanged(hit);
                if (hit != null) {
                    dragPointerId = event.getPointerId(0);
                    dragElement = hit;
                    dragOffsetX = x - elemCenterX(hit);
                    dragOffsetY = y - elemCenterY(hit);
                    dragStartX = x;
                    dragStartY = y;
                    dragMoved = false;
                }
                invalidate();
                return true;
            }

            case MotionEvent.ACTION_MOVE: {
                if (dragElement == null || dragPointerId < 0) return true;
                int idx = event.findPointerIndex(dragPointerId);
                if (idx < 0) return true;
                float x = event.getX(idx);
                float y = event.getY(idx);
                if (!dragMoved && Math.hypot(x - dragStartX, y - dragStartY) > 6f * density) {
                    dragMoved = true;
                }
                if (dragMoved && getWidth() > 0 && getHeight() > 0) {
                    float cx = x - dragOffsetX;
                    float cy = y - dragOffsetY;
                    if (profile.snapToGrid) {
                        float step = GRID_DP * density;
                        cx = Math.round(cx / step) * step;
                        cy = Math.round(cy / step) * step;
                    }
                    dragElement.x = NativeControlsProfile.clamp01(cx / getWidth());
                    dragElement.y = NativeControlsProfile.clamp01(cy / getHeight());
                    invalidate();
                }
                return true;
            }

            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                if (dragElement != null) {
                    if (dragMoved) {
                        NativeControlsProfile.save(getContext(), profile);
                    } else {
                        long now = System.currentTimeMillis();
                        if (dragElement == lastTapElement && (now - lastTapTime) <= DOUBLE_TAP_MS) {
                            lastTapTime = 0;
                            lastTapElement = null;
                            if (listener != null) listener.onEditRequested(dragElement);
                        } else {
                            lastTapTime = now;
                            lastTapElement = dragElement;
                        }
                    }
                }
                dragPointerId = -1;
                dragElement = null;
                invalidate();
                return true;
            }
        }
        return true;
    }

    // ------------------------------------------------------------------ Geometry & Drawing

    private float elemCenterX(Element el) {
        return el.x * getWidth();
    }

    private float elemCenterY(Element el) {
        return el.y * getHeight();
    }

    private float elemHalfW(Element el) {
        if (el.type == ElementType.D_PAD) return BASE_DPAD_DP * 0.5f * el.scale * density;
        float r = BASE_BUTTON_DP * 0.5f * el.scale * density;
        return (el.shape == Shape.CIRCLE) ? r : r * 1.28f;
    }

    private float elemHalfH(Element el) {
        if (el.type == ElementType.D_PAD) return BASE_DPAD_DP * 0.5f * el.scale * density;
        float r = BASE_BUTTON_DP * 0.5f * el.scale * density;
        return (el.shape == Shape.CIRCLE) ? r : r * 0.82f;
    }

    private Element hitTest(float x, float y) {
        float pad = editMode ? 1.08f : 1.12f;
        for (int i = profile.elements.size() - 1; i >= 0; i--) {
            Element el = profile.elements.get(i);
            float cx = elemCenterX(el);
            float cy = elemCenterY(el);
            float hw = elemHalfW(el) * pad;
            float hh = elemHalfH(el) * pad;
            if (el.type == ElementType.D_PAD || el.shape == Shape.CIRCLE) {
                float dx = x - cx;
                float dy = y - cy;
                if (dx * dx + dy * dy <= hw * hw) return el;
            } else {
                if (Math.abs(x - cx) <= hw && Math.abs(y - cy) <= hh) return el;
            }
        }
        return null;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (!overlayVisible && !editMode) return;

        if (editMode) {
            drawGrid(canvas);
        }

        float gAlpha = editMode ? 0.92f : profile.globalOpacity;
        for (Element el : profile.elements) {
            float alpha = el.opacity * gAlpha;
            boolean isSelected = editMode && el == selectedElement;
            if (el.type == ElementType.D_PAD) {
                drawDpad(canvas, el, alpha, isSelected);
            } else {
                drawButton(canvas, el, alpha, isSelected);
            }
        }
    }

    private void drawGrid(Canvas canvas) {
        float step = GRID_DP * density;
        int w = getWidth();
        int h = getHeight();
        for (float x = step; x < w; x += step) {
            canvas.drawLine(x, 0, x, h, gridPaint);
        }
        for (float y = step; y < h; y += step) {
            canvas.drawLine(0, y, w, y, gridPaint);
        }
    }

    private void drawButton(Canvas canvas, Element el, float alpha, boolean isSelected) {
        float cx = elemCenterX(el);
        float cy = elemCenterY(el);
        float hw = elemHalfW(el);
        float hh = elemHalfH(el);
        int a = Math.round(alpha * 255);

        boolean pressed = activeTouchCount.containsKey(el) && activeTouchCount.get(el) > 0;
        boolean toggled = Boolean.TRUE.equals(toggleState.get(el));
        boolean active = !editMode && (pressed || toggled);

        fillPaint.setColor(active ? 0xFF4F8A4E : 0xFF161A16);
        fillPaint.setAlpha(active ? Math.min(255, Math.round(a * 0.95f)) : Math.round(a * 0.72f));

        strokePaint.setColor(isSelected ? 0xFF8FBF8E : (active ? 0xFFB6F2B4 : 0xFFD8D8D8));
        strokePaint.setStrokeWidth((isSelected ? 2.6f : 1.4f) * density);
        strokePaint.setAlpha(Math.min(255, Math.max(a, isSelected ? 255 : 145)));

        if (el.shape == Shape.CIRCLE) {
            canvas.drawCircle(cx, cy, hw, fillPaint);
            canvas.drawCircle(cx, cy, hw, strokePaint);
        } else {
            tmpRect.set(cx - hw, cy - hh, cx + hw, cy + hh);
            float rad = el.shape == Shape.ROUND_RECT ? 10f * density : 4f * density;
            canvas.drawRoundRect(tmpRect, rad, rad, fillPaint);
            canvas.drawRoundRect(tmpRect, rad, rad, strokePaint);
        }

        String txt = el.displayText();
        float textSize = Math.min(hh * 0.62f, (txt.length() > 3 ? 11f : 13.5f) * el.scale * density);
        textPaint.setTextSize(Math.max(8.5f * density, textSize));
        textPaint.setColor(active ? 0xFFFFFFFF : 0xFFF2F2F2);
        textPaint.setAlpha(Math.min(255, Math.max(a, 190)));
        float baseline = cy - (textPaint.descent() + textPaint.ascent()) * 0.5f;
        canvas.drawText(txt, cx, baseline, textPaint);

        if (el.toggleSwitch && !editMode) {
            float dotY = cy + hh * 0.58f;
            fillPaint.setColor(active ? 0xFFB6F2B4 : 0xFF777777);
            fillPaint.setAlpha(Math.min(255, Math.max(a, 180)));
            canvas.drawCircle(cx, dotY, 2.5f * density, fillPaint);
        }
    }

    private void drawDpad(Canvas canvas, Element el, float alpha, boolean isSelected) {
        float cx = elemCenterX(el);
        float cy = elemCenterY(el);
        float r = elemHalfW(el);
        int a = Math.round(alpha * 255);
        boolean[] dirs = dpadDirs.get(el);

        fillPaint.setColor(0xFF161A16);
        fillPaint.setAlpha(Math.round(a * 0.72f));
        canvas.drawCircle(cx, cy, r, fillPaint);
        strokePaint.setColor(isSelected ? 0xFF8FBF8E : 0xFFD8D8D8);
        strokePaint.setStrokeWidth((isSelected ? 2.6f : 1.4f) * density);
        strokePaint.setAlpha(Math.min(255, Math.max(a, isSelected ? 255 : 145)));
        canvas.drawCircle(cx, cy, r, strokePaint);

        float aw = r * 0.24f;
        int[] dx = { 0, 1, 0, -1 };
        int[] dy = { -1, 0, 1, 0 };
        for (int i = 0; i < 4; i++) {
            boolean pressed = dirs != null && dirs[i];
            float tipX = cx + dx[i] * r * 0.80f;
            float tipY = cy + dy[i] * r * 0.80f;
            float baseX = cx + dx[i] * r * 0.30f;
            float baseY = cy + dy[i] * r * 0.30f;
            float px = -dy[i] * aw;
            float py = dx[i] * aw;

            tmpPath.reset();
            tmpPath.moveTo(tipX, tipY);
            tmpPath.lineTo(baseX + px, baseY + py);
            tmpPath.lineTo(baseX - px, baseY - py);
            tmpPath.close();

            fillPaint.setColor(pressed ? 0xFF5B8C5A : 0xFFEAEAEA);
            fillPaint.setAlpha(pressed ? 245 : Math.min(255, Math.max(a, 155)));
            canvas.drawPath(tmpPath, fillPaint);
        }

        String hint = "KEY_W".equals(el.bindings[0].id) ? "WASD"
                : "KEY_UP".equals(el.bindings[0].id) ? "↑↓"
                : "KEY_KP8".equals(el.bindings[0].id) ? "NUM"
                : "";
        if (!hint.isEmpty()) {
            textPaint.setTextSize(Math.max(8f * density, r * 0.14f));
            textPaint.setColor(0xFFD8D8D8);
            textPaint.setAlpha(Math.min(255, Math.max(a, 140)));
            float baseline = cy - (textPaint.descent() + textPaint.ascent()) * 0.5f;
            canvas.drawText(hint, cx, baseline, textPaint);
        }
    }
}
