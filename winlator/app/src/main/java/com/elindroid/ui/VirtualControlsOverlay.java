package com.elindroid.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

import com.elindroid.ui.VirtualControlsProfile.Element;
import com.elindroid.ui.VirtualControlsProfile.ElementType;
import com.elindroid.ui.VirtualControlsProfile.Shape;
import com.winlator.inputcontrols.Binding;
import com.winlator.xserver.Pointer;
import com.winlator.xserver.XKeycode;
import com.winlator.xserver.XServer;

import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;

/**
 * Customizable on-screen virtual controller overlay (Winlator/GameNative-style controls).
 *
 * Play mode:
 *   - Supports multi-touch simultaneous buttons, sticky toggle keys (Shift/Ctrl/Alt),
 *     mouse button & scroll wheel triggers, and an 8-way sliding D-pad.
 *   - Empty areas return false so touches pass straight through to TouchOverlay underneath.
 *   - All XServer injections run off the UI thread on the shared inputExecutor.
 *
 * Edit mode:
 *   - Draws a subtle alignment grid, highlights the selected element, lets the user drag any
 *     element anywhere on screen, and notifies the host on tap/double-tap to open properties.
 */
public class VirtualControlsOverlay extends View {
    public interface Listener {
        void onSelectionChanged(Element element);
        void onEditRequested(Element element);
    }

    private static final float BASE_BUTTON_DP = 46f;
    private static final float BASE_DPAD_DP = 112f;
    private static final float GRID_DP = 16f;
    private static final long DOUBLE_TAP_MS = 320L;

    private final XServer xServer;
    private final ExecutorService inputExecutor;
    private final float density;
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint gridPaint = new Paint();
    private final RectF tmpRect = new RectF();
    private final Path tmpPath = new Path();

    private VirtualControlsProfile profile;
    private boolean controlsVisible = true;
    private boolean editMode;
    private boolean snapToGrid = true;
    private Element selected;
    private Listener listener;

    // Active play-mode touches: pointerId -> active control tracking.
    private final Map<Integer, ActiveTouch> activeTouches = new HashMap<>();
    // Per-element state for rendering & toggle keys.
    private final Map<Element, Boolean> toggledOn = new IdentityHashMap<>();
    private final Map<Element, Integer> pressCount = new IdentityHashMap<>();
    private final Map<Element, boolean[]> dpadDirs = new IdentityHashMap<>();
    // Reference count per binding so two elements bound to the same key don't fight.
    private final Map<Binding, Integer> bindingRefCount = new HashMap<>();

    // Edit-mode drag tracking.
    private int dragPointer = -1;
    private float dragOffsetX, dragOffsetY;
    private float dragDownX, dragDownY;
    private boolean dragMoved;
    private long lastTapTime;
    private Element lastTapElement;

    private static final class ActiveTouch {
        final Element element;
        final boolean[] dpadState = new boolean[4]; // UP, RIGHT, DOWN, LEFT

        ActiveTouch(Element element) {
            this.element = element;
        }
    }

    public VirtualControlsOverlay(Context context, XServer xServer, ExecutorService inputExecutor) {
        super(context);
        this.xServer = xServer;
        this.inputExecutor = inputExecutor;
        this.density = context.getResources().getDisplayMetrics().density;
        this.profile = VirtualControlsProfile.load(context, VirtualControlsProfile.activeProfileName(context));

        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setFakeBoldText(true);
        strokePaint.setStyle(Paint.Style.STROKE);
        fillPaint.setStyle(Paint.Style.FILL);
        gridPaint.setColor(0x44FFFFFF);
        gridPaint.setStrokeWidth(Math.max(1f, density * 0.5f));
    }

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    public VirtualControlsProfile getProfile() {
        return profile;
    }

    public void setProfile(VirtualControlsProfile profile) {
        releaseAll();
        this.profile = profile;
        this.selected = null;
        if (listener != null) listener.onSelectionChanged(null);
        invalidate();
    }

    public boolean isControlsVisible() {
        return controlsVisible;
    }

    public void setControlsVisible(boolean visible) {
        if (this.controlsVisible == visible) return;
        if (!visible) releaseAll();
        this.controlsVisible = visible;
        invalidate();
    }

    public boolean isEditMode() {
        return editMode;
    }

    public void setEditMode(boolean editMode) {
        if (this.editMode == editMode) return;
        releaseAll();
        this.editMode = editMode;
        if (editMode) this.controlsVisible = true;
        else {
            selected = null;
            VirtualControlsProfile.save(getContext(), profile);
        }
        if (listener != null) listener.onSelectionChanged(selected);
        invalidate();
    }

    public boolean isSnapToGrid() {
        return snapToGrid;
    }

    public void setSnapToGrid(boolean snapToGrid) {
        this.snapToGrid = snapToGrid;
    }

    public Element getSelected() {
        return selected;
    }

    public void selectElement(Element el) {
        this.selected = el;
        if (listener != null) listener.onSelectionChanged(el);
        invalidate();
    }

    public void addElement(Element el) {
        profile.elements.add(el);
        selected = el;
        VirtualControlsProfile.save(getContext(), profile);
        if (listener != null) listener.onSelectionChanged(el);
        invalidate();
    }

    public void removeSelected() {
        if (selected == null) return;
        releaseElementToggles(selected);
        profile.elements.remove(selected);
        selected = null;
        VirtualControlsProfile.save(getContext(), profile);
        if (listener != null) listener.onSelectionChanged(null);
        invalidate();
    }

    public void duplicateSelected() {
        if (selected == null) return;
        Element copy = new Element(
            selected.type,
            selected.shape,
            VirtualControlsProfile.clamp01(selected.x + 0.05f),
            VirtualControlsProfile.clamp01(selected.y + 0.05f),
            selected.scale,
            selected.opacity,
            selected.label,
            selected.toggleSwitch,
            selected.bindings[0], selected.bindings[1], selected.bindings[2], selected.bindings[3]
        );
        addElement(copy);
    }

    public void releaseAll() {
        activeTouches.clear();
        pressCount.clear();
        dpadDirs.clear();
        toggledOn.clear();
        final Binding[] held;
        synchronized (bindingRefCount) {
            held = bindingRefCount.keySet().toArray(new Binding[0]);
            bindingRefCount.clear();
        }
        for (Binding b : held) {
            sendBinding(b, false);
        }
        invalidate();
    }

    private void releaseElementToggles(Element el) {
        if (Boolean.TRUE.equals(toggledOn.remove(el))) {
            setBindingHeld(el.bindings[0], false);
        }
    }

    private void sendBinding(final Binding binding, final boolean pressed) {
        if (binding == null || binding == Binding.NONE) return;
        if (inputExecutor == null || inputExecutor.isShutdown()) return;
        try {
            inputExecutor.execute(() -> {
                if (binding.isMouse()) {
                    Pointer.Button btn = binding.getPointerButton();
                    if (btn != null) {
                        if (btn == Pointer.Button.BUTTON_SCROLL_UP || btn == Pointer.Button.BUTTON_SCROLL_DOWN) {
                            if (pressed) {
                                xServer.injectPointerButtonPress(btn);
                                xServer.injectPointerButtonRelease(btn);
                            }
                        }
                        else {
                            if (pressed) xServer.injectPointerButtonPress(btn);
                            else xServer.injectPointerButtonRelease(btn);
                        }
                    }
                }
                else if (binding.isKeyboard() && binding.keycode != null && binding.keycode != XKeycode.KEY_NONE) {
                    if (pressed) xServer.injectKeyPress(binding.keycode);
                    else xServer.injectKeyRelease(binding.keycode);
                }
            });
        }
        catch (Exception ignored) {}
    }

    private void setBindingHeld(Binding binding, boolean pressed) {
        if (binding == null || binding == Binding.NONE) return;
        if (binding == Binding.MOUSE_SCROLL_UP || binding == Binding.MOUSE_SCROLL_DOWN) {
            if (pressed) sendBinding(binding, true);
            return;
        }
        boolean send = false;
        synchronized (bindingRefCount) {
            int cur = bindingRefCount.containsKey(binding) ? bindingRefCount.get(binding) : 0;
            if (pressed) {
                bindingRefCount.put(binding, cur + 1);
                if (cur == 0) send = true;
            }
            else if (cur > 0) {
                if (cur == 1) {
                    bindingRefCount.remove(binding);
                    send = true;
                }
                else {
                    bindingRefCount.put(binding, cur - 1);
                }
            }
        }
        if (send) sendBinding(binding, pressed);
    }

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
        // Iterate backwards so topmost element wins.
        for (int i = profile.elements.size() - 1; i >= 0; i--) {
            Element el = profile.elements.get(i);
            float cx = elemCenterX(el);
            float cy = elemCenterY(el);
            float hw = elemHalfW(el) * (editMode ? 1.08f : 1.12f);
            float hh = elemHalfH(el) * (editMode ? 1.08f : 1.12f);
            if (el.type == ElementType.D_PAD || el.shape == Shape.CIRCLE) {
                float dx = x - cx, dy = y - cy;
                float r = Math.max(hw, hh);
                if (dx * dx + dy * dy <= r * r) return el;
            }
            else {
                if (Math.abs(x - cx) <= hw && Math.abs(y - cy) <= hh) return el;
            }
        }
        return null;
    }

    private void computeDpadDirs(Element el, float x, float y, boolean[] out) {
        float cx = elemCenterX(el);
        float cy = elemCenterY(el);
        float r = elemHalfW(el);
        float dx = x - cx;
        float dy = y - cy;
        float dead = r * 0.22f;
        out[0] = dy < -dead; // UP
        out[1] = dx > dead;  // RIGHT
        out[2] = dy > dead;  // DOWN
        out[3] = dx < -dead; // LEFT
    }

    private void applyDpadTouch(ActiveTouch touch, float x, float y) {
        boolean[] next = new boolean[4];
        computeDpadDirs(touch.element, x, y, next);
        for (int i = 0; i < 4; i++) {
            if (next[i] != touch.dpadState[i]) {
                touch.dpadState[i] = next[i];
                setBindingHeld(touch.element.bindings[i], next[i]);
            }
        }
        dpadDirs.put(touch.element, new boolean[]{next[0], next[1], next[2], next[3]});
    }

    private void releaseTouch(ActiveTouch touch) {
        Element el = touch.element;
        if (el.type == ElementType.D_PAD) {
            for (int i = 0; i < 4; i++) {
                if (touch.dpadState[i]) {
                    touch.dpadState[i] = false;
                    setBindingHeld(el.bindings[i], false);
                }
            }
            dpadDirs.remove(el);
        }
        else if (!el.toggleSwitch) {
            int c = pressCount.containsKey(el) ? pressCount.get(el) : 0;
            if (c <= 1) {
                pressCount.remove(el);
                setBindingHeld(el.bindings[0], false);
            }
            else {
                pressCount.put(el, c - 1);
            }
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (!controlsVisible && !editMode) return false;
        if (editMode) return handleEditTouch(event);

        int action = event.getActionMasked();
        int idx = event.getActionIndex();
        int pointerId = event.getPointerId(idx);

        switch (action) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_POINTER_DOWN: {
                float x = event.getX(idx), y = event.getY(idx);
                Element hit = hitTest(x, y);
                if (hit == null) {
                    // Let empty-area touches fall straight through to TouchOverlay!
                    return false;
                }
                ActiveTouch touch = new ActiveTouch(hit);
                activeTouches.put(pointerId, touch);
                performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                if (hit.type == ElementType.D_PAD) {
                    applyDpadTouch(touch, x, y);
                }
                else if (hit.toggleSwitch) {
                    boolean nowOn = !Boolean.TRUE.equals(toggledOn.get(hit));
                    if (nowOn) toggledOn.put(hit, Boolean.TRUE);
                    else toggledOn.remove(hit);
                    setBindingHeld(hit.bindings[0], nowOn);
                }
                else {
                    int c = pressCount.containsKey(hit) ? pressCount.get(hit) : 0;
                    pressCount.put(hit, c + 1);
                    setBindingHeld(hit.bindings[0], true);
                }
                invalidate();
                return true;
            }

            case MotionEvent.ACTION_MOVE: {
                if (activeTouches.isEmpty()) return false;
                boolean changed = false;
                for (int i = 0; i < event.getPointerCount(); i++) {
                    int pid = event.getPointerId(i);
                    ActiveTouch touch = activeTouches.get(pid);
                    if (touch != null && touch.element.type == ElementType.D_PAD) {
                        applyDpadTouch(touch, event.getX(i), event.getY(i));
                        changed = true;
                    }
                }
                if (changed) invalidate();
                return true;
            }

            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP: {
                ActiveTouch touch = activeTouches.remove(pointerId);
                if (touch == null) return !activeTouches.isEmpty();
                releaseTouch(touch);
                invalidate();
                return true;
            }

            case MotionEvent.ACTION_CANCEL: {
                if (activeTouches.isEmpty()) return false;
                for (ActiveTouch t : activeTouches.values()) releaseTouch(t);
                activeTouches.clear();
                invalidate();
                return true;
            }
        }
        return !activeTouches.isEmpty();
    }

    private boolean handleEditTouch(MotionEvent event) {
        int action = event.getActionMasked();
        float x = event.getX(), y = event.getY();
        switch (action) {
            case MotionEvent.ACTION_DOWN: {
                Element hit = hitTest(x, y);
                selected = hit;
                dragMoved = false;
                dragDownX = x;
                dragDownY = y;
                if (hit != null) {
                    dragPointer = event.getPointerId(0);
                    dragOffsetX = x - elemCenterX(hit);
                    dragOffsetY = y - elemCenterY(hit);
                }
                else {
                    dragPointer = -1;
                }
                if (listener != null) listener.onSelectionChanged(selected);
                invalidate();
                return true;
            }

            case MotionEvent.ACTION_MOVE: {
                if (selected != null && dragPointer != -1) {
                    if (!dragMoved && Math.hypot(x - dragDownX, y - dragDownY) > 6f * density) {
                        dragMoved = true;
                    }
                    if (dragMoved && getWidth() > 0 && getHeight() > 0) {
                        float nx = x - dragOffsetX;
                        float ny = y - dragOffsetY;
                        if (snapToGrid) {
                            float step = GRID_DP * density;
                            nx = Math.round(nx / step) * step;
                            ny = Math.round(ny / step) * step;
                        }
                        selected.x = VirtualControlsProfile.clamp01(nx / getWidth());
                        selected.y = VirtualControlsProfile.clamp01(ny / getHeight());
                        invalidate();
                    }
                }
                return true;
            }

            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                if (selected != null && dragMoved) {
                    VirtualControlsProfile.save(getContext(), profile);
                }
                else if (selected != null && action == MotionEvent.ACTION_UP) {
                    long now = System.currentTimeMillis();
                    if (lastTapElement == selected && (now - lastTapTime) <= DOUBLE_TAP_MS) {
                        lastTapTime = 0;
                        if (listener != null) listener.onEditRequested(selected);
                    }
                    else {
                        lastTapTime = now;
                        lastTapElement = selected;
                    }
                }
                dragPointer = -1;
                return true;
            }
        }
        return true;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (!controlsVisible && !editMode) return;

        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;

        if (editMode) {
            canvas.drawColor(0x55000000);
            float step = GRID_DP * density;
            for (float gx = 0; gx < w; gx += step) canvas.drawLine(gx, 0, gx, h, gridPaint);
            for (float gy = 0; gy < h; gy += step) canvas.drawLine(0, gy, w, gy, gridPaint);
        }

        float globalAlpha = profile != null ? profile.globalOpacity : 0.65f;
        for (Element el : profile.elements) {
            float alpha = VirtualControlsProfile.clamp(el.opacity * globalAlpha * (editMode ? 1.2f : 1.0f), 0.15f, 1.0f);
            boolean isActive = (el.type == ElementType.BUTTON)
                && (pressCount.containsKey(el) || Boolean.TRUE.equals(toggledOn.get(el)));
            boolean isSelected = editMode && (el == selected);
            if (el.type == ElementType.D_PAD) {
                drawDpad(canvas, el, alpha, isSelected);
            }
            else {
                drawButton(canvas, el, alpha, isActive, isSelected);
            }
        }
    }

    private void drawButton(Canvas canvas, Element el, float alpha, boolean active, boolean isSelected) {
        float cx = elemCenterX(el);
        float cy = elemCenterY(el);
        float hw = elemHalfW(el);
        float hh = elemHalfH(el);

        int a = Math.round(alpha * 255);
        int bgColor = active ? 0xFF5B8C5A : (el.toggleSwitch ? 0xFF2E3A30 : 0xFF1E1E1E);
        int borderColor = isSelected ? 0xFF8FBF8E : (active ? 0xFFFFFFFF : 0xFFD0D0D0);

        fillPaint.setColor(bgColor);
        fillPaint.setAlpha(Math.min(255, active ? Math.max(a, 190) : a));
        strokePaint.setColor(borderColor);
        strokePaint.setStrokeWidth((isSelected ? 2.6f : 1.4f) * density);
        strokePaint.setAlpha(Math.min(255, Math.max(a, isSelected ? 255 : 150)));

        if (el.shape == Shape.CIRCLE) {
            canvas.drawCircle(cx, cy, hw, fillPaint);
            canvas.drawCircle(cx, cy, hw, strokePaint);
        }
        else {
            tmpRect.set(cx - hw, cy - hh, cx + hw, cy + hh);
            float rad = (el.shape == Shape.ROUND_RECT) ? Math.min(hw, hh) * 0.42f : 4f * density;
            canvas.drawRoundRect(tmpRect, rad, rad, fillPaint);
            canvas.drawRoundRect(tmpRect, rad, rad, strokePaint);
        }

        String txt = el.displayText();
        float textSize = Math.min(hh * 0.62f, (txt.length() > 3 ? 11.5f : 14f) * el.scale * density);
        textPaint.setTextSize(Math.max(9f * density, textSize));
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

        // Outer ring background
        fillPaint.setColor(0xFF1A1A1A);
        fillPaint.setAlpha(Math.round(a * 0.72f));
        canvas.drawCircle(cx, cy, r, fillPaint);
        strokePaint.setColor(isSelected ? 0xFF8FBF8E : 0xFFD0D0D0);
        strokePaint.setStrokeWidth((isSelected ? 2.6f : 1.4f) * density);
        strokePaint.setAlpha(Math.min(255, Math.max(a, isSelected ? 255 : 140)));
        canvas.drawCircle(cx, cy, r, strokePaint);

        // 4 directional arrows / highlights
        float arm = r * 0.56f;
        float aw = r * 0.24f;
        int[] dx = {0, 1, 0, -1};
        int[] dy = {-1, 0, 1, 0};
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
            fillPaint.setAlpha(pressed ? 240 : Math.min(255, Math.max(a, 150)));
            canvas.drawPath(tmpPath, fillPaint);
        }

        // Subtle center label for key type (WASD / ARW)
        String hint = (el.bindings[0] == Binding.KEY_W) ? "WASD"
            : (el.bindings[0] == Binding.KEY_UP) ? "↑↓"
            : "";
        if (!hint.isEmpty()) {
            textPaint.setTextSize(Math.max(8f * density, arm * 0.20f));
            textPaint.setColor(0xFFD8D8D8);
            textPaint.setAlpha(Math.min(255, Math.max(a, 140)));
            float baseline = cy - (textPaint.descent() + textPaint.ascent()) * 0.5f;
            canvas.drawText(hint, cx, baseline, textPaint);
        }
    }
}
