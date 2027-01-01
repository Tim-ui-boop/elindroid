package com.elindroid.nativeunity;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Complete catalog of assignable mouse and keyboard inputs mapped directly to
 * UnityEngine.KeyCode values for ElinDroid's native Unity player.
 */
public final class NativeInputBinding {
    public static final int KIND_NONE = 0;
    public static final int KIND_KEY = 1;
    public static final int KIND_MOUSE_BTN = 2;
    public static final int KIND_SCROLL = 3;
    public static final int KIND_ACTION = 4;

    public final String id;
    public final String label;       // Short text drawn on the button
    public final String fullName;    // Human-readable name shown in the picker
    public final String category;    // Mouse, Letters, Numbers, Function, Modifiers, Navigation, Numpad, Symbols
    public final int kind;
    public final int code;           // KeyCode, mouse button (0/1/2), or scroll dir (+1/-1)

    private NativeInputBinding(String id, String label, String fullName, String category, int kind, int code) {
        this.id = id;
        this.label = label;
        this.fullName = fullName;
        this.category = category;
        this.kind = kind;
        this.code = code;
    }

    public boolean isNone() {
        return kind == KIND_NONE;
    }

    public boolean isMouseButton() {
        return kind == KIND_MOUSE_BTN;
    }

    public boolean isScroll() {
        return kind == KIND_SCROLL;
    }

    public boolean isKey() {
        return kind == KIND_KEY;
    }

    public boolean isAction() {
        return kind == KIND_ACTION;
    }

    private static final List<NativeInputBinding> ALL;
    private static final Map<String, NativeInputBinding> BY_ID;
    private static final List<String> CATEGORIES;

    public static final NativeInputBinding NONE;

    static {
        List<NativeInputBinding> list = new ArrayList<>();
        Map<String, NativeInputBinding> map = new LinkedHashMap<>();
        List<String> cats = new ArrayList<>();

        NONE = add(list, map, cats, "NONE", "?", "(None)", "None", KIND_NONE, 0);

        // Special actions
        add(list, map, cats, "ACTION_SOFT_KEYBOARD", "KB", "Android Soft Keyboard", "Actions", KIND_ACTION, 1);

        // Mouse
        add(list, map, cats, "MOUSE_LEFT", "LMB", "Mouse Left Click", "Mouse", KIND_MOUSE_BTN, 0);
        add(list, map, cats, "MOUSE_RIGHT", "RMB", "Mouse Right Click", "Mouse", KIND_MOUSE_BTN, 1);
        add(list, map, cats, "MOUSE_MIDDLE", "MMB", "Mouse Middle Click", "Mouse", KIND_MOUSE_BTN, 2);
        add(list, map, cats, "MOUSE_SCROLL_UP", "WH+", "Mouse Wheel Up", "Mouse", KIND_SCROLL, 1);
        add(list, map, cats, "MOUSE_SCROLL_DOWN", "WH-", "Mouse Wheel Down", "Mouse", KIND_SCROLL, -1);

        // Common / Modifiers
        add(list, map, cats, "KEY_ESC", "ESC", "Escape (Esc)", "Modifiers", KIND_KEY, 27);
        add(list, map, cats, "KEY_TAB", "TAB", "Tab", "Modifiers", KIND_KEY, 9);
        add(list, map, cats, "KEY_SPACE", "SPC", "Space", "Modifiers", KIND_KEY, 32);
        add(list, map, cats, "KEY_ENTER", "ENT", "Enter / Return", "Modifiers", KIND_KEY, 13);
        add(list, map, cats, "KEY_BACKSPACE", "BKSP", "Backspace", "Modifiers", KIND_KEY, 8);
        add(list, map, cats, "KEY_DELETE", "DEL", "Delete", "Modifiers", KIND_KEY, 127);
        add(list, map, cats, "KEY_INSERT", "INS", "Insert", "Modifiers", KIND_KEY, 277);
        add(list, map, cats, "KEY_LSHIFT", "SHFT", "Left Shift", "Modifiers", KIND_KEY, 304);
        add(list, map, cats, "KEY_RSHIFT", "RSHF", "Right Shift", "Modifiers", KIND_KEY, 303);
        add(list, map, cats, "KEY_LCTRL", "CTRL", "Left Ctrl", "Modifiers", KIND_KEY, 306);
        add(list, map, cats, "KEY_RCTRL", "RCTL", "Right Ctrl", "Modifiers", KIND_KEY, 305);
        add(list, map, cats, "KEY_LALT", "ALT", "Left Alt", "Modifiers", KIND_KEY, 308);
        add(list, map, cats, "KEY_RALT", "RALT", "Right Alt", "Modifiers", KIND_KEY, 307);
        add(list, map, cats, "KEY_ALTGR", "ALGR", "AltGr", "Modifiers", KIND_KEY, 313);
        add(list, map, cats, "KEY_LMETA", "META", "Left Meta / Cmd", "Modifiers", KIND_KEY, 310);
        add(list, map, cats, "KEY_RMETA", "RMTA", "Right Meta / Cmd", "Modifiers", KIND_KEY, 309);
        add(list, map, cats, "KEY_LWIN", "LWIN", "Left Windows", "Modifiers", KIND_KEY, 311);
        add(list, map, cats, "KEY_RWIN", "RWIN", "Right Windows", "Modifiers", KIND_KEY, 312);
        add(list, map, cats, "KEY_CAPSLOCK", "CAPS", "Caps Lock", "Modifiers", KIND_KEY, 301);
        add(list, map, cats, "KEY_NUMLOCK", "NLK", "Num Lock", "Modifiers", KIND_KEY, 300);
        add(list, map, cats, "KEY_SCROLLLOCK", "SLK", "Scroll Lock", "Modifiers", KIND_KEY, 302);
        add(list, map, cats, "KEY_PRINTSCREEN", "PRTS", "Print Screen", "Modifiers", KIND_KEY, 316);
        add(list, map, cats, "KEY_SYSREQ", "SYSR", "SysRq", "Modifiers", KIND_KEY, 317);
        add(list, map, cats, "KEY_PAUSE", "PAUS", "Pause", "Modifiers", KIND_KEY, 19);
        add(list, map, cats, "KEY_BREAK", "BRK", "Break", "Modifiers", KIND_KEY, 318);
        add(list, map, cats, "KEY_MENU", "MENU", "Menu / Apps", "Modifiers", KIND_KEY, 319);
        add(list, map, cats, "KEY_CLEAR", "CLR", "Clear", "Modifiers", KIND_KEY, 12);
        add(list, map, cats, "KEY_HELP", "HELP", "Help", "Modifiers", KIND_KEY, 315);

        // Navigation / Arrows
        add(list, map, cats, "KEY_UP", "↑", "Up Arrow", "Navigation", KIND_KEY, 273);
        add(list, map, cats, "KEY_DOWN", "↓", "Down Arrow", "Navigation", KIND_KEY, 274);
        add(list, map, cats, "KEY_LEFT", "←", "Left Arrow", "Navigation", KIND_KEY, 276);
        add(list, map, cats, "KEY_RIGHT", "→", "Right Arrow", "Navigation", KIND_KEY, 275);
        add(list, map, cats, "KEY_HOME", "HOME", "Home", "Navigation", KIND_KEY, 278);
        add(list, map, cats, "KEY_END", "END", "End", "Navigation", KIND_KEY, 279);
        add(list, map, cats, "KEY_PGUP", "PGUP", "Page Up", "Navigation", KIND_KEY, 280);
        add(list, map, cats, "KEY_PGDN", "PGDN", "Page Down", "Navigation", KIND_KEY, 281);

        // Function keys F1-F15
        for (int i = 1; i <= 15; i++) {
            String f = "F" + i;
            add(list, map, cats, "KEY_" + f, f, f, "Function", KIND_KEY, 281 + i);
        }

        // Numbers 0-9 (top row)
        for (int i = 0; i <= 9; i++) {
            String d = String.valueOf(i);
            add(list, map, cats, "KEY_" + d, d, d + " (Top Row)", "Numbers", KIND_KEY, '0' + i);
        }

        // Letters A-Z
        for (char c = 'A'; c <= 'Z'; c++) {
            String s = String.valueOf(c);
            add(list, map, cats, "KEY_" + s, s, s, "Letters", KIND_KEY, c + ('a' - 'A'));
        }

        // Numpad
        for (int i = 0; i <= 9; i++) {
            add(list, map, cats, "KEY_KP" + i, "N" + i, "Numpad " + i, "Numpad", KIND_KEY, 256 + i);
        }
        add(list, map, cats, "KEY_KP_DOT", "N.", "Numpad .", "Numpad", KIND_KEY, 266);
        add(list, map, cats, "KEY_KP_DIV", "N/", "Numpad /", "Numpad", KIND_KEY, 267);
        add(list, map, cats, "KEY_KP_MUL", "N*", "Numpad *", "Numpad", KIND_KEY, 268);
        add(list, map, cats, "KEY_KP_MINUS", "N-", "Numpad -", "Numpad", KIND_KEY, 269);
        add(list, map, cats, "KEY_KP_PLUS", "N+", "Numpad +", "Numpad", KIND_KEY, 270);
        add(list, map, cats, "KEY_KP_ENTER", "NENT", "Numpad Enter", "Numpad", KIND_KEY, 271);
        add(list, map, cats, "KEY_KP_EQUALS", "N=", "Numpad =", "Numpad", KIND_KEY, 272);

        // Symbols / Punctuation
        add(list, map, cats, "KEY_BACKQUOTE", "`", "Backtick / Tilde (` ~)", "Symbols", KIND_KEY, 96);
        add(list, map, cats, "KEY_MINUS", "-", "Minus (- _)", "Symbols", KIND_KEY, 45);
        add(list, map, cats, "KEY_EQUALS", "=", "Equals (= +)", "Symbols", KIND_KEY, 61);
        add(list, map, cats, "KEY_LBRACKET", "[", "Left Bracket ([ {)", "Symbols", KIND_KEY, 91);
        add(list, map, cats, "KEY_RBRACKET", "]", "Right Bracket (] })", "Symbols", KIND_KEY, 93);
        add(list, map, cats, "KEY_BACKSLASH", "\\", "Backslash (\\ |)", "Symbols", KIND_KEY, 92);
        add(list, map, cats, "KEY_SEMICOLON", ";", "Semicolon (; :)", "Symbols", KIND_KEY, 59);
        add(list, map, cats, "KEY_QUOTE", "'", "Apostrophe (' \")", "Symbols", KIND_KEY, 39);
        add(list, map, cats, "KEY_COMMA", ",", "Comma (, <)", "Symbols", KIND_KEY, 44);
        add(list, map, cats, "KEY_PERIOD", ".", "Period (. >)", "Symbols", KIND_KEY, 46);
        add(list, map, cats, "KEY_SLASH", "/", "Slash (/ ?)", "Symbols", KIND_KEY, 47);
        add(list, map, cats, "KEY_EXCLAIM", "!", "Exclamation (!)", "Symbols", KIND_KEY, 33);
        add(list, map, cats, "KEY_AT", "@", "At (@)", "Symbols", KIND_KEY, 64);
        add(list, map, cats, "KEY_HASH", "#", "Hash (#)", "Symbols", KIND_KEY, 35);
        add(list, map, cats, "KEY_DOLLAR", "$", "Dollar ($)", "Symbols", KIND_KEY, 36);
        add(list, map, cats, "KEY_PERCENT", "%", "Percent (%)", "Symbols", KIND_KEY, 37);
        add(list, map, cats, "KEY_CARET", "^", "Caret (^)", "Symbols", KIND_KEY, 94);
        add(list, map, cats, "KEY_AMPERSAND", "&", "Ampersand (&)", "Symbols", KIND_KEY, 38);
        add(list, map, cats, "KEY_ASTERISK", "*", "Asterisk (*)", "Symbols", KIND_KEY, 42);
        add(list, map, cats, "KEY_LPAREN", "(", "Left Paren (()", "Symbols", KIND_KEY, 40);
        add(list, map, cats, "KEY_RPAREN", ")", "Right Paren ())", "Symbols", KIND_KEY, 41);
        add(list, map, cats, "KEY_UNDERSCORE", "_", "Underscore (_)", "Symbols", KIND_KEY, 95);
        add(list, map, cats, "KEY_PLUS", "+", "Plus (+)", "Symbols", KIND_KEY, 43);
        add(list, map, cats, "KEY_COLON", ":", "Colon (:)", "Symbols", KIND_KEY, 58);
        add(list, map, cats, "KEY_DQUOTE", "\"", "Double Quote (\")", "Symbols", KIND_KEY, 34);
        add(list, map, cats, "KEY_LESS", "<", "Less Than (<)", "Symbols", KIND_KEY, 60);
        add(list, map, cats, "KEY_GREATER", ">", "Greater Than (>)", "Symbols", KIND_KEY, 62);
        add(list, map, cats, "KEY_QUESTION", "?", "Question Mark (?)", "Symbols", KIND_KEY, 63);
        add(list, map, cats, "KEY_LCURLY", "{", "Left Curly ({)", "Symbols", KIND_KEY, 123);
        add(list, map, cats, "KEY_RCURLY", "}", "Right Curly (})", "Symbols", KIND_KEY, 125);
        add(list, map, cats, "KEY_PIPE", "|", "Pipe (|)", "Symbols", KIND_KEY, 124);
        add(list, map, cats, "KEY_TILDE", "~", "Tilde (~)", "Symbols", KIND_KEY, 126);

        ALL = Collections.unmodifiableList(list);
        BY_ID = Collections.unmodifiableMap(map);
        CATEGORIES = Collections.unmodifiableList(cats);
    }

    private static NativeInputBinding add(List<NativeInputBinding> list, Map<String, NativeInputBinding> map,
                                          List<String> cats, String id, String label, String fullName,
                                          String category, int kind, int code) {
        NativeInputBinding b = new NativeInputBinding(id, label, fullName, category, kind, code);
        list.add(b);
        map.put(id, b);
        if (!"None".equals(category) && !cats.contains(category)) {
            cats.add(category);
        }
        return b;
    }

    public static List<NativeInputBinding> all() {
        return ALL;
    }

    public static List<String> categories() {
        return CATEGORIES;
    }

    public static List<NativeInputBinding> inCategory(String category) {
        if ("All".equals(category)) return ALL;
        List<NativeInputBinding> out = new ArrayList<>();
        out.add(NONE);
        for (NativeInputBinding b : ALL) {
            if (category.equals(b.category)) out.add(b);
        }
        return out;
    }

    public static NativeInputBinding byId(String id) {
        if (id == null) return NONE;
        NativeInputBinding b = BY_ID.get(id);
        return b != null ? b : NONE;
    }
}
