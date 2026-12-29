package com.elindroid.ui;

import android.content.Context;

import com.winlator.core.FileUtils;
import com.winlator.inputcontrols.Binding;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * Saved on-screen virtual controller profile for ElinDroid.
 * Supports arbitrary movable/resizable keyboard and mouse buttons, D-pads, and toggle switches.
 * Stored as JSON under filesDir/controls/profiles/<name>.json.
 */
public final class VirtualControlsProfile {
    public enum ElementType {
        BUTTON,
        D_PAD
    }

    public enum Shape {
        CIRCLE,
        RECT,
        ROUND_RECT
    }

    public static final class Element {
        public ElementType type;
        public Shape shape;
        public float x; // normalized 0..1 of overlay width
        public float y; // normalized 0..1 of overlay height
        public float scale; // relative to base dp size
        public float opacity; // 0.1..1.0
        public String label; // optional custom text; blank = derive from binding
        public boolean toggleSwitch;
        // Single element uses bindings[0]. D_PAD uses [UP, RIGHT, DOWN, LEFT].
        public final Binding[] bindings = new Binding[]{
            Binding.NONE, Binding.NONE, Binding.NONE, Binding.NONE
        };

        public Element(ElementType type, Shape shape, float x, float y, float scale, float opacity, String label, boolean toggleSwitch, Binding... b) {
            this.type = type;
            this.shape = shape;
            this.x = clamp01(x);
            this.y = clamp01(y);
            this.scale = clamp(scale, 0.5f, 2.5f);
            this.opacity = clamp(opacity, 0.15f, 1.0f);
            this.label = label == null ? "" : label;
            this.toggleSwitch = toggleSwitch;
            for (int i = 0; i < 4 && b != null && i < b.length; i++) {
                this.bindings[i] = b[i] == null ? Binding.NONE : b[i];
            }
        }

        public String displayText() {
            if (label != null && !label.trim().isEmpty()) return label.trim();
            Binding b = bindings[0];
            if (b == null || b == Binding.NONE) return "?";
            switch (b) {
                case MOUSE_LEFT_BUTTON: return "LMB";
                case MOUSE_RIGHT_BUTTON: return "RMB";
                case MOUSE_MIDDLE_BUTTON: return "MMB";
                case MOUSE_SCROLL_UP: return "WH+";
                case MOUSE_SCROLL_DOWN: return "WH-";
                case KEY_ENTER: return "ENT";
                case KEY_ESC: return "ESC";
                case KEY_BKSP: return "BKSP";
                case KEY_SPACE: return "SPC";
                case KEY_CTRL_L: return "CTRL";
                case KEY_SHIFT_L: return "SHFT";
                case KEY_ALT_L: return "ALT";
                case KEY_TAB: return "TAB";
                case KEY_PG_UP: return "PGUP";
                case KEY_PG_DOWN: return "PGDN";
                default:
                    String s = b.toString();
                    return s.length() > 5 ? s.substring(0, 5) : s;
            }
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
            for (Binding b : bindings) arr.put(b == null ? Binding.NONE.name() : b.name());
            o.put("bindings", arr);
            return o;
        }

        public static Element fromJson(JSONObject o) {
            ElementType t;
            try {
                t = ElementType.valueOf(o.optString("type", "BUTTON"));
            }
            catch (IllegalArgumentException e) {
                t = ElementType.BUTTON;
            }
            Shape sh;
            try {
                sh = Shape.valueOf(o.optString("shape", "ROUND_RECT"));
            }
            catch (IllegalArgumentException e) {
                sh = Shape.ROUND_RECT;
            }
            float x = (float) o.optDouble("x", 0.5);
            float y = (float) o.optDouble("y", 0.5);
            float scale = (float) o.optDouble("scale", 1.0);
            float opacity = (float) o.optDouble("opacity", 0.65);
            String label = o.optString("label", "");
            boolean toggle = o.optBoolean("toggleSwitch", false);
            Binding[] b = new Binding[]{Binding.NONE, Binding.NONE, Binding.NONE, Binding.NONE};
            JSONArray arr = o.optJSONArray("bindings");
            if (arr != null) {
                for (int i = 0; i < 4 && i < arr.length(); i++) {
                    String name = arr.optString(i, "NONE");
                    try {
                        b[i] = Binding.fromString(name);
                    }
                    catch (IllegalArgumentException e) {
                        b[i] = Binding.NONE;
                    }
                }
            }
            return new Element(t, sh, x, y, scale, opacity, label, toggle, b);
        }
    }

    public String name;
    public float globalOpacity = 0.70f;
    public final List<Element> elements = new ArrayList<>();

    public VirtualControlsProfile(String name) {
        this.name = name;
    }

    public static File profilesDir(Context context) {
        File dir = new File(context.getFilesDir(), "controls/profiles");
        dir.mkdirs();
        return dir;
    }

    private static File activeFile(Context context) {
        File dir = new File(context.getFilesDir(), "controls");
        dir.mkdirs();
        return new File(dir, "active.txt");
    }

    public static String activeProfileName(Context context) {
        File f = activeFile(context);
        if (f.isFile()) {
            String s = FileUtils.readString(f);
            if (s != null && !s.trim().isEmpty()) return s.trim();
        }
        return "Elin Default";
    }

    public static void setActiveProfileName(Context context, String name) {
        FileUtils.writeString(activeFile(context), sanitizeName(name) + "\n");
    }

    public static String sanitizeName(String name) {
        if (name == null) return "Custom";
        String s = name.replaceAll("[^a-zA-Z0-9_\\- ]", "").trim();
        return s.isEmpty() ? "Custom" : s;
    }

    public static List<String> listProfileNames(Context context) {
        List<String> names = new ArrayList<>();
        File[] files = profilesDir(context).listFiles();
        if (files != null) {
            for (File f : files) {
                if (f.isFile() && f.getName().endsWith(".json")) {
                    String n = f.getName();
                    names.add(n.substring(0, n.length() - 5));
                }
            }
        }
        if (!names.contains("Elin Default")) {
            save(context, elinDefault());
            names.add(0, "Elin Default");
        }
        java.util.Collections.sort(names);
        return names;
    }

    public static VirtualControlsProfile load(Context context, String name) {
        String safe = sanitizeName(name);
        File f = new File(profilesDir(context), safe + ".json");
        if (f.isFile()) {
            String raw = FileUtils.readString(f);
            if (raw != null && !raw.isEmpty()) {
                try {
                    return fromJson(new JSONObject(raw));
                }
                catch (JSONException ignored) {}
            }
        }
        VirtualControlsProfile def = elinDefault();
        def.name = safe;
        save(context, def);
        return def;
    }

    public static void save(Context context, VirtualControlsProfile profile) {
        String safe = sanitizeName(profile.name);
        profile.name = safe;
        try {
            File f = new File(profilesDir(context), safe + ".json");
            FileUtils.writeString(f, profile.toJson().toString(2) + "\n");
        }
        catch (JSONException ignored) {}
    }

    public static void delete(Context context, String name) {
        String safe = sanitizeName(name);
        if ("Elin Default".equals(safe)) return;
        File f = new File(profilesDir(context), safe + ".json");
        if (f.isFile()) f.delete();
    }

    public JSONObject toJson() throws JSONException {
        JSONObject o = new JSONObject();
        o.put("name", name);
        o.put("globalOpacity", globalOpacity);
        JSONArray arr = new JSONArray();
        for (Element el : elements) arr.put(el.toJson());
        o.put("elements", arr);
        return o;
    }

    public static VirtualControlsProfile fromJson(JSONObject o) {
        VirtualControlsProfile p = new VirtualControlsProfile(o.optString("name", "Elin Default"));
        p.globalOpacity = clamp((float) o.optDouble("globalOpacity", 0.70), 0.15f, 1.0f);
        JSONArray arr = o.optJSONArray("elements");
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject eo = arr.optJSONObject(i);
                if (eo != null) p.elements.add(Element.fromJson(eo));
            }
        }
        return p;
    }

    /** Ready-to-play Elin preset: WASD D-pad, mouse buttons, wheel zoom, hotkeys, and modifiers. */
    public static VirtualControlsProfile elinDefault() {
        VirtualControlsProfile p = new VirtualControlsProfile("Elin Default");
        p.globalOpacity = 0.65f;

        // Left side: WASD movement D-pad + modifiers + Esc / Tab.
        p.elements.add(new Element(ElementType.D_PAD, Shape.CIRCLE, 0.12f, 0.66f, 1.15f, 0.75f, "", false,
            Binding.KEY_W, Binding.KEY_D, Binding.KEY_S, Binding.KEY_A));
        p.elements.add(new Element(ElementType.BUTTON, Shape.ROUND_RECT, 0.06f, 0.24f, 0.90f, 0.70f, "ESC", false, Binding.KEY_ESC));
        p.elements.add(new Element(ElementType.BUTTON, Shape.ROUND_RECT, 0.14f, 0.24f, 0.90f, 0.70f, "TAB", false, Binding.KEY_TAB));
        p.elements.add(new Element(ElementType.BUTTON, Shape.ROUND_RECT, 0.06f, 0.40f, 0.90f, 0.70f, "SHFT", true, Binding.KEY_SHIFT_L));
        p.elements.add(new Element(ElementType.BUTTON, Shape.ROUND_RECT, 0.14f, 0.40f, 0.90f, 0.70f, "CTRL", true, Binding.KEY_CTRL_L));
        p.elements.add(new Element(ElementType.BUTTON, Shape.ROUND_RECT, 0.06f, 0.90f, 0.90f, 0.70f, "ALT", true, Binding.KEY_ALT_L));

        // Right side: mouse buttons + wheel + core Elin shortcuts (Space/E/I/G/M/F/Enter).
        p.elements.add(new Element(ElementType.BUTTON, Shape.CIRCLE, 0.86f, 0.74f, 1.10f, 0.80f, "LMB", false, Binding.MOUSE_LEFT_BUTTON));
        p.elements.add(new Element(ElementType.BUTTON, Shape.CIRCLE, 0.94f, 0.60f, 1.00f, 0.80f, "RMB", false, Binding.MOUSE_RIGHT_BUTTON));
        p.elements.add(new Element(ElementType.BUTTON, Shape.ROUND_RECT, 0.94f, 0.42f, 0.85f, 0.70f, "WH+", false, Binding.MOUSE_SCROLL_UP));
        p.elements.add(new Element(ElementType.BUTTON, Shape.ROUND_RECT, 0.94f, 0.28f, 0.85f, 0.70f, "WH-", false, Binding.MOUSE_SCROLL_DOWN));
        p.elements.add(new Element(ElementType.BUTTON, Shape.ROUND_RECT, 0.78f, 0.88f, 1.00f, 0.75f, "SPC", false, Binding.KEY_SPACE));
        p.elements.add(new Element(ElementType.BUTTON, Shape.ROUND_RECT, 0.88f, 0.88f, 0.95f, 0.75f, "ENT", false, Binding.KEY_ENTER));
        p.elements.add(new Element(ElementType.BUTTON, Shape.CIRCLE, 0.77f, 0.62f, 0.85f, 0.70f, "E", false, Binding.KEY_E));
        p.elements.add(new Element(ElementType.BUTTON, Shape.CIRCLE, 0.85f, 0.50f, 0.85f, 0.70f, "I", false, Binding.KEY_I));
        p.elements.add(new Element(ElementType.BUTTON, Shape.CIRCLE, 0.77f, 0.46f, 0.85f, 0.70f, "M", false, Binding.KEY_M));
        p.elements.add(new Element(ElementType.BUTTON, Shape.CIRCLE, 0.85f, 0.34f, 0.85f, 0.70f, "G", false, Binding.KEY_G));
        p.elements.add(new Element(ElementType.BUTTON, Shape.CIRCLE, 0.77f, 0.30f, 0.85f, 0.70f, "F", false, Binding.KEY_F));
        p.elements.add(new Element(ElementType.BUTTON, Shape.CIRCLE, 0.94f, 0.14f, 0.80f, 0.65f, "MMB", false, Binding.MOUSE_MIDDLE_BUTTON));

        return p;
    }

    /** Useful keys for quick selection in the button mapping dialog. */
    public static List<Binding> assignableBindings() {
        List<Binding> list = new ArrayList<>();
        list.add(Binding.NONE);
        for (Binding b : Binding.values()) {
            if (b.isMouse() && !b.isMouseMove()) list.add(b);
        }
        for (Binding b : Binding.values()) {
            if (b.isKeyboard() && b != Binding.NONE) list.add(b);
        }
        return list;
    }

    static float clamp01(float v) {
        return clamp(v, 0.02f, 0.98f);
    }

    static float clamp(float v, float min, float max) {
        return Math.max(min, Math.min(max, v));
    }
}
