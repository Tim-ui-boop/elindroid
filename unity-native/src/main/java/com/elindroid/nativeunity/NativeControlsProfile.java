package com.elindroid.nativeunity;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Saved on-screen virtual controller layout for ElinDroid's native Unity player.
 * Stored as JSON in filesDir/native_controls/profiles/<name>.json.
 */
public final class NativeControlsProfile {
    private static final String TAG = "NativeControls";
    private static final String PREFS = "elindroid_native_controls";
    private static final String KEY_ACTIVE = "active_profile";
    private static final String KEY_VISIBLE = "overlay_visible";
    private static final String DEFAULT_NAME = "Elin Default";

    public enum ElementType {
        BUTTON,
        D_PAD
    }

    public enum Shape {
        CIRCLE,
        ROUND_RECT,
        RECT
    }

    public static final class Element {
        public ElementType type;
        public Shape shape;
        public float x;         // normalized 0..1 of overlay width
        public float y;         // normalized 0..1 of overlay height
        public float scale;     // 0.5..2.5
        public float opacity;   // 0.15..1.0
        public String label;    // optional custom label; empty = derive from binding
        public boolean toggleSwitch;
        // Single button uses bindings[0]. D_PAD uses [UP, RIGHT, DOWN, LEFT].
        public final NativeInputBinding[] bindings = new NativeInputBinding[] {
                NativeInputBinding.NONE, NativeInputBinding.NONE,
                NativeInputBinding.NONE, NativeInputBinding.NONE
        };

        public Element(ElementType type, Shape shape, float x, float y, float scale, float opacity,
                       String label, boolean toggleSwitch, String... bindingIds) {
            this.type = type;
            this.shape = shape;
            this.x = clamp01(x);
            this.y = clamp01(y);
            this.scale = clamp(scale, 0.5f, 2.5f);
            this.opacity = clamp(opacity, 0.15f, 1.0f);
            this.label = label == null ? "" : label;
            this.toggleSwitch = toggleSwitch;
            if (bindingIds != null) {
                for (int i = 0; i < 4 && i < bindingIds.length; i++) {
                    this.bindings[i] = NativeInputBinding.byId(bindingIds[i]);
                }
            }
        }

        public Element copy() {
            return new Element(type, shape, clamp01(x + 0.04f), clamp01(y + 0.04f),
                    scale, opacity, label, toggleSwitch,
                    bindings[0].id, bindings[1].id, bindings[2].id, bindings[3].id);
        }

        public String displayText() {
            if (label != null && !label.trim().isEmpty()) return label.trim();
            NativeInputBinding b = bindings[0];
            return b != null ? b.label : "?";
        }

        public JSONObject toJson() throws JSONException {
            JSONObject o = new JSONObject();
            o.put("type", type.name());
            o.put("shape", shape.name());
            o.put("x", x);
            o.put("y", y);
            o.put("scale", scale);
            o.put("opacity", opacity);
            o.put("label", label == null ? "" : label);
            o.put("toggleSwitch", toggleSwitch);
            JSONArray arr = new JSONArray();
            for (int i = 0; i < 4; i++) {
                arr.put(bindings[i] != null ? bindings[i].id : "NONE");
            }
            o.put("bindings", arr);
            return o;
        }

        public static Element fromJson(JSONObject o) {
            ElementType type = ElementType.BUTTON;
            try { type = ElementType.valueOf(o.optString("type", "BUTTON")); } catch (Exception ignored) {}
            Shape shape = Shape.ROUND_RECT;
            try { shape = Shape.valueOf(o.optString("shape", "ROUND_RECT")); } catch (Exception ignored) {}
            float x = (float) o.optDouble("x", 0.5);
            float y = (float) o.optDouble("y", 0.5);
            float scale = (float) o.optDouble("scale", 1.0);
            float opacity = (float) o.optDouble("opacity", 0.72);
            String label = o.optString("label", "");
            boolean toggle = o.optBoolean("toggleSwitch", false);
            String[] ids = new String[] { "NONE", "NONE", "NONE", "NONE" };
            JSONArray arr = o.optJSONArray("bindings");
            if (arr != null) {
                for (int i = 0; i < 4 && i < arr.length(); i++) {
                    ids[i] = arr.optString(i, "NONE");
                }
            }
            return new Element(type, shape, x, y, scale, opacity, label, toggle, ids);
        }
    }

    public String name;
    public float globalOpacity = 0.85f;
    public boolean snapToGrid = true;
    public final List<Element> elements = new ArrayList<>();

    public NativeControlsProfile(String name) {
        this.name = sanitizeName(name);
    }

    public NativeControlsProfile copyAs(String newName) {
        NativeControlsProfile p = new NativeControlsProfile(newName);
        p.globalOpacity = globalOpacity;
        p.snapToGrid = snapToGrid;
        for (Element el : elements) {
            p.elements.add(new Element(el.type, el.shape, el.x, el.y, el.scale, el.opacity,
                    el.label, el.toggleSwitch,
                    el.bindings[0].id, el.bindings[1].id, el.bindings[2].id, el.bindings[3].id));
        }
        return p;
    }

    public static String sanitizeName(String raw) {
        if (raw == null) return DEFAULT_NAME;
        String s = raw.trim().replaceAll("[^a-zA-Z0-9 _-]", "");
        return s.isEmpty() ? DEFAULT_NAME : s;
    }

    private static File profilesDir(Context context) {
        File dir = new File(context.getFilesDir(), "native_controls/profiles");
        if (!dir.isDirectory()) dir.mkdirs();
        return dir;
    }

    private static File profileFile(Context context, String name) {
        return new File(profilesDir(context), sanitizeName(name) + ".json");
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static String getActiveName(Context context) {
        return prefs(context).getString(KEY_ACTIVE, DEFAULT_NAME);
    }

    public static void setActiveName(Context context, String name) {
        prefs(context).edit().putString(KEY_ACTIVE, sanitizeName(name)).apply();
    }

    public static boolean isOverlayVisible(Context context) {
        return prefs(context).getBoolean(KEY_VISIBLE, true);
    }

    public static void setOverlayVisible(Context context, boolean visible) {
        prefs(context).edit().putBoolean(KEY_VISIBLE, visible).apply();
    }

    public static List<String> listNames(Context context) {
        File[] files = profilesDir(context).listFiles();
        List<String> out = new ArrayList<>();
        if (files != null) {
            for (File f : files) {
                String n = f.getName();
                if (n.endsWith(".json")) out.add(n.substring(0, n.length() - 5));
            }
        }
        if (!out.contains(DEFAULT_NAME)) {
            NativeControlsProfile def = elinDefault();
            save(context, def);
            out.add(DEFAULT_NAME);
        }
        Collections.sort(out, String.CASE_INSENSITIVE_ORDER);
        return out;
    }

    public static NativeControlsProfile loadActive(Context context) {
        return load(context, getActiveName(context));
    }

    public static NativeControlsProfile load(Context context, String name) {
        File f = profileFile(context, name);
        if (!f.isFile()) {
            NativeControlsProfile def = elinDefault();
            def.name = sanitizeName(name);
            if (DEFAULT_NAME.equals(def.name)) save(context, def);
            return def;
        }
        try (FileInputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            JSONObject root = new JSONObject(new String(bos.toByteArray(), StandardCharsets.UTF_8));
            NativeControlsProfile p = new NativeControlsProfile(root.optString("name", name));
            p.globalOpacity = clamp((float) root.optDouble("globalOpacity", 0.85), 0.15f, 1.0f);
            p.snapToGrid = root.optBoolean("snapToGrid", true);
            JSONArray arr = root.optJSONArray("elements");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject item = arr.optJSONObject(i);
                    if (item != null) p.elements.add(Element.fromJson(item));
                }
            }
            return p;
        } catch (Exception e) {
            Log.w(TAG, "failed to load profile " + name, e);
            return elinDefault();
        }
    }

    public static boolean save(Context context, NativeControlsProfile p) {
        try {
            JSONObject root = new JSONObject();
            root.put("name", p.name);
            root.put("globalOpacity", p.globalOpacity);
            root.put("snapToGrid", p.snapToGrid);
            JSONArray arr = new JSONArray();
            for (Element el : p.elements) arr.put(el.toJson());
            root.put("elements", arr);
            byte[] bytes = root.toString(2).getBytes(StandardCharsets.UTF_8);
            try (FileOutputStream out = new FileOutputStream(profileFile(context, p.name))) {
                out.write(bytes);
            }
            return true;
        } catch (IOException | JSONException e) {
            Log.e(TAG, "failed to save profile " + p.name, e);
            return false;
        }
    }

    public static void delete(Context context, String name) {
        String clean = sanitizeName(name);
        if (DEFAULT_NAME.equals(clean)) return;
        File f = profileFile(context, clean);
        if (f.isFile()) f.delete();
    }

    public static NativeControlsProfile elinDefault() {
        NativeControlsProfile p = new NativeControlsProfile(DEFAULT_NAME);
        p.globalOpacity = 0.85f;
        p.snapToGrid = true;

        // Left side: WASD movement D-pad + core modifier / menu keys.
        p.elements.add(new Element(ElementType.D_PAD, Shape.CIRCLE, 0.11f, 0.72f, 1.00f, 0.70f, "", false,
                "KEY_W", "KEY_D", "KEY_S", "KEY_A"));
        p.elements.add(new Element(ElementType.BUTTON, Shape.ROUND_RECT, 0.05f, 0.22f, 0.80f, 0.70f, "ESC", false, "KEY_ESC"));
        p.elements.add(new Element(ElementType.BUTTON, Shape.ROUND_RECT, 0.13f, 0.22f, 0.80f, 0.70f, "TAB", false, "KEY_TAB"));
        p.elements.add(new Element(ElementType.BUTTON, Shape.ROUND_RECT, 0.05f, 0.35f, 0.80f, 0.70f, "SHFT", true, "KEY_LSHIFT"));
        p.elements.add(new Element(ElementType.BUTTON, Shape.ROUND_RECT, 0.13f, 0.35f, 0.80f, 0.70f, "CTRL", true, "KEY_LCTRL"));
        p.elements.add(new Element(ElementType.BUTTON, Shape.ROUND_RECT, 0.05f, 0.48f, 0.80f, 0.70f, "ALT", true, "KEY_LALT"));

        // Right side: mouse buttons, wheel zoom, Space/Enter, and Elin quick keys.
        p.elements.add(new Element(ElementType.BUTTON, Shape.CIRCLE, 0.87f, 0.76f, 0.96f, 0.74f, "LMB", false, "MOUSE_LEFT"));
        p.elements.add(new Element(ElementType.BUTTON, Shape.CIRCLE, 0.95f, 0.62f, 0.90f, 0.74f, "RMB", false, "MOUSE_RIGHT"));
        p.elements.add(new Element(ElementType.BUTTON, Shape.ROUND_RECT, 0.95f, 0.44f, 0.80f, 0.68f, "WH+", false, "MOUSE_SCROLL_UP"));
        p.elements.add(new Element(ElementType.BUTTON, Shape.ROUND_RECT, 0.95f, 0.31f, 0.80f, 0.68f, "WH-", false, "MOUSE_SCROLL_DOWN"));
        p.elements.add(new Element(ElementType.BUTTON, Shape.ROUND_RECT, 0.78f, 0.89f, 0.88f, 0.70f, "SPC", false, "KEY_SPACE"));
        p.elements.add(new Element(ElementType.BUTTON, Shape.ROUND_RECT, 0.88f, 0.89f, 0.86f, 0.70f, "ENT", false, "KEY_ENTER"));
        p.elements.add(new Element(ElementType.BUTTON, Shape.CIRCLE, 0.80f, 0.64f, 0.78f, 0.68f, "E", false, "KEY_E"));
        p.elements.add(new Element(ElementType.BUTTON, Shape.CIRCLE, 0.87f, 0.51f, 0.78f, 0.68f, "I", false, "KEY_I"));
        p.elements.add(new Element(ElementType.BUTTON, Shape.CIRCLE, 0.80f, 0.47f, 0.78f, 0.68f, "G", false, "KEY_G"));
        p.elements.add(new Element(ElementType.BUTTON, Shape.CIRCLE, 0.87f, 0.34f, 0.78f, 0.68f, "F", false, "KEY_F"));
        p.elements.add(new Element(ElementType.BUTTON, Shape.CIRCLE, 0.80f, 0.31f, 0.78f, 0.68f, "M", false, "KEY_M"));
        p.elements.add(new Element(ElementType.BUTTON, Shape.CIRCLE, 0.95f, 0.16f, 0.74f, 0.64f, "MMB", false, "MOUSE_MIDDLE"));

        return p;
    }

    static float clamp01(float v) {
        return clamp(v, 0.03f, 0.97f);
    }

    static float clamp(float v, float min, float max) {
        return Math.max(min, Math.min(max, v));
    }
}
