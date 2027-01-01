// Input shared between StormDroid's on-screen controls (Java, writer over JNI: com.stormdroid.game.NativeInput)
// and the managed input bridge (reader, internal calls): a virtual gamepad, keyboard and mouse.
// The bridge can write back a little game state (frame counter, cursor lock/visibility) for the overlay.
// See tools/input_bridge/InputBridge.cs.
#include <dlfcn.h>
#include <jni.h>
#include <math.h>
#include <pthread.h>
#include <stdatomic.h>
#include <stdbool.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

#include "il2mono.h"

// ------------------------------------------------------------------ gamepad

// Must match VirtualPad.NativeState.
typedef struct
{
    _Atomic uint32_t sequence;
    uint32_t buttons; // bit = UnityEngine.InputSystem.LowLevel.GamepadButton
    float left_x, left_y, right_x, right_y, left_trigger, right_trigger;
} StormDroidPadState;

static StormDroidPadState g_pad;

static void* pad_get_state_pointer(void)
{
    return &g_pad;
}

// ------------------------------------------------------------------ keyboard and mouse

#define KEY_WORDS 12 // bits for GLFW key codes 0..383

// Must match VirtualKeyboardMouse.NativeState.
typedef struct
{
    uint32_t sequence;          // bumped on every change
    uint32_t keys[KEY_WORDS];   // bit = GLFW key code
    uint32_t mouse_buttons;     // bit 0 left, 1 right, 2 middle
    float mouse_x, mouse_y;     // fraction of the screen, top-left origin
    float delta_x, delta_y;     // mouse look since the last take, fraction of the screen
    float scroll;               // wheel notches since the last take, + = up
} StormDroidKbmState;

// g_kbm.keys / mouse_buttons are what the game has been given so far. Presses and releases do not go
// there directly: the game samples the state once per Input System update, and whatever happened
// between two updates would collapse (a tap holds the button for 50 ms, a frame on a weak phone takes
// longer: the press and the release, or a release and the next press, would fall into one update and
// the game would see one of them or neither). They queue as edges instead, and a take applies them in
// order, changing any one key or button at most once per update: the rest wait for the next take.
static StormDroidKbmState g_kbm;
static pthread_mutex_t g_kbm_lock = PTHREAD_MUTEX_INITIALIZER;
static bool g_scroll_ready; // Protected by g_kbm_lock; set by the managed scroll pump.

// The wheel: coordinates are normalized to the player's viewport, top-left origin, and sampled with the
// notches.
static float scroll_take(float* x, float* y)
{
    pthread_mutex_lock(&g_kbm_lock);
    float scroll = g_kbm.scroll;
    *x = g_kbm.mouse_x;
    *y = g_kbm.mouse_y;
    g_kbm.scroll = 0;
    pthread_mutex_unlock(&g_kbm_lock);
    return scroll;
}

static void scroll_set_ready(uint8_t ready)
{
    pthread_mutex_lock(&g_kbm_lock);
    if (g_scroll_ready != (ready != 0))
        LOGI("StormDroid scroll bridge: %s", ready ? "ready" : "suspended");
    g_scroll_ready = ready != 0;
    g_kbm.scroll = 0;
    pthread_mutex_unlock(&g_kbm_lock);
}

typedef struct
{
    uint16_t code;   // GLFW key code, or the mouse button
    uint8_t mouse;   // 1 = mouse button, 0 = key
    uint8_t down;
} KbmEdge;

#define EDGE_CAPACITY 256
static KbmEdge g_edges[EDGE_CAPACITY];
static unsigned g_edge_head, g_edge_count;

// ELINDROID_DIAG=1: every mouse edge and every take that holds edges back goes to the log.
static int g_kbm_diag = -1;

static bool kbm_diag(void)
{
    if (g_kbm_diag < 0)
    {
        const char* v = getenv("ELINDROID_DIAG");
        g_kbm_diag = v && v[0] == '1';
    }
    return g_kbm_diag;
}

static long now_ms(void)
{
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return ts.tv_sec * 1000L + ts.tv_nsec / 1000000L;
}

// Under the lock.
static void kbm_push_edge(uint16_t code, bool mouse, bool down)
{
    if (g_edge_count == EDGE_CAPACITY)
    {
        LOGW("kbm: edge queue full, %s %u %s dropped", mouse ? "mouse" : "key", code, down ? "down" : "up");
        return;
    }
    KbmEdge* e = &g_edges[(g_edge_head + g_edge_count) % EDGE_CAPACITY];
    e->code = code;
    e->mouse = mouse;
    e->down = down;
    g_edge_count++;
    g_kbm.sequence++;
    if (kbm_diag())
        LOGI("kbm: %s %u %s queued at %ld ms, %u edges waiting", mouse ? "mouse" : "key", code, down ? "down" : "up",
             now_ms(), g_edge_count);
}

// StormDroid.VirtualKeyboardMouse::Take (returns a MonoBoolean, one byte) — copies the state when it changed since the last take and
// clears the accumulated mouse delta and wheel. Called once per Input System update.
static uint8_t kbm_take(StormDroidKbmState* out, uint32_t last_sequence)
{
    pthread_mutex_lock(&g_kbm_lock);
    bool changed = g_kbm.sequence != last_sequence;
    if (changed)
    {
        // Apply queued edges in order until one would flip a bit this take already flipped.
        uint32_t flipped_keys[KEY_WORDS];
        uint32_t flipped_mouse = 0;
        memset(flipped_keys, 0, sizeof(flipped_keys));
        unsigned applied = 0;
        while (g_edge_count > 0)
        {
            KbmEdge* e = &g_edges[g_edge_head];
            uint32_t bit = 1u << (e->code & 31);
            uint32_t* state = e->mouse ? &g_kbm.mouse_buttons : &g_kbm.keys[e->code >> 5];
            uint32_t* flipped = e->mouse ? &flipped_mouse : &flipped_keys[e->code >> 5];
            bool flips = ((*state & bit) != 0) != e->down;
            if (flips && (*flipped & bit))
                break;
            if (e->down)
                *state |= bit;
            else
                *state &= ~bit;
            if (flips)
                *flipped |= bit;
            g_edge_head = (g_edge_head + 1) % EDGE_CAPACITY;
            g_edge_count--;
            applied++;
        }
        *out = g_kbm;
        // Edges held back: the next take must see a change.
        if (g_edge_count > 0)
        {
            g_kbm.sequence++;
            if (kbm_diag())
                LOGI("kbm: take applied %u edges, %u held back for the next update", applied, g_edge_count);
        }
        g_kbm.delta_x = g_kbm.delta_y = 0;
        g_kbm.scroll = 0;
    }
    pthread_mutex_unlock(&g_kbm_lock);
    return changed;
}

// ------------------------------------------------------------------ game state

// Must match Bridge.GameState. Written by the bridge every frame, read by the overlay.
typedef struct
{
    _Atomic uint32_t frames;        // rendered frames
    _Atomic int32_t cursor_locked;  // Cursor.lockState != None; -1 until the first frame
    _Atomic int32_t cursor_visible; // Cursor.visible
} StormDroidGameState;

static StormDroidGameState g_game = { 0, -1, 1 };

static void* game_get_state_pointer(void)
{
    return &g_game;
}

void il2mono_register_input_icalls(void)
{
    p_mono_add_internal_call("StormDroid.VirtualPad::GetStatePointer", (const void*)pad_get_state_pointer);
    p_mono_add_internal_call("StormDroid.VirtualKeyboardMouse::Take", (const void*)kbm_take);
    p_mono_add_internal_call("StormDroid.Bridge::GetGameStatePointer", (const void*)game_get_state_pointer);
    p_mono_add_internal_call("StormDroid.Bridge::TakeScroll", (const void*)scroll_take);
    p_mono_add_internal_call("StormDroid.Bridge::SetScrollReady", (const void*)scroll_set_ready);
}

// ------------------------------------------------------------------ JNI (com.stormdroid.game.NativeInput)

// Called on the UI thread for every change. The reader only needs a consistent-enough snapshot per
// frame; the sequence bump comes last.
IL2MONO_API void JNICALL Java_com_stormdroid_game_NativeInput_nativeSetPad(
    JNIEnv* env, jclass cls, jint buttons, jfloat lx, jfloat ly, jfloat rx, jfloat ry, jfloat lt, jfloat rt)
{
    g_pad.buttons = (uint32_t)buttons;
    g_pad.left_x = lx;
    g_pad.left_y = ly;
    g_pad.right_x = rx;
    g_pad.right_y = ry;
    g_pad.left_trigger = lt;
    g_pad.right_trigger = rt;
    atomic_fetch_add_explicit(&g_pad.sequence, 1, memory_order_release);
}

IL2MONO_API void JNICALL Java_com_stormdroid_game_NativeInput_nativeKey(JNIEnv* env, jclass cls, jint key, jboolean down)
{
    if (key < 0 || key >= KEY_WORDS * 32)
        return;
    pthread_mutex_lock(&g_kbm_lock);
    kbm_push_edge((uint16_t)key, false, down);
    pthread_mutex_unlock(&g_kbm_lock);
}

IL2MONO_API void JNICALL Java_com_stormdroid_game_NativeInput_nativeMouseButton(
    JNIEnv* env, jclass cls, jint button, jboolean down)
{
    if (button < 0 || button > 31)
        return;
    pthread_mutex_lock(&g_kbm_lock);
    kbm_push_edge((uint16_t)button, true, down);
    pthread_mutex_unlock(&g_kbm_lock);
}

IL2MONO_API void JNICALL Java_com_stormdroid_game_NativeInput_nativeMousePosition(JNIEnv* env, jclass cls, jfloat x, jfloat y)
{
    pthread_mutex_lock(&g_kbm_lock);
    g_kbm.mouse_x = x;
    g_kbm.mouse_y = y;
    g_kbm.sequence++;
    pthread_mutex_unlock(&g_kbm_lock);
}

IL2MONO_API void JNICALL Java_com_stormdroid_game_NativeInput_nativeMouseDelta(JNIEnv* env, jclass cls, jfloat dx, jfloat dy)
{
    pthread_mutex_lock(&g_kbm_lock);
    g_kbm.delta_x += dx;
    g_kbm.delta_y += dy;
    g_kbm.sequence++;
    pthread_mutex_unlock(&g_kbm_lock);
}

// False means the bridge has not started (or has stopped): the overlay can use its zoom-key fallback.
IL2MONO_API jboolean JNICALL Java_com_stormdroid_game_NativeInput_nativeMouseScroll(
    JNIEnv* env, jclass cls, jfloat x, jfloat y, jfloat notches)
{
    if (!isfinite(x) || !isfinite(y) || !isfinite(notches)) return JNI_TRUE;
    pthread_mutex_lock(&g_kbm_lock);
    bool ready = g_scroll_ready;
    if (ready)
    {
        g_kbm.mouse_x = x < 0.f ? 0.f : x > 1.f ? 1.f : x;
        g_kbm.mouse_y = y < 0.f ? 0.f : y > 1.f ? 1.f : y;
        g_kbm.scroll += notches;
        g_kbm.sequence++;
        if (kbm_diag()) LOGI("scroll: %.3f at %.3f,%.3f", notches, x, y);
    }
    pthread_mutex_unlock(&g_kbm_lock);
    return ready ? JNI_TRUE : JNI_FALSE;
}

IL2MONO_API jlong JNICALL Java_com_stormdroid_game_NativeInput_nativeGetFrameCount(JNIEnv* env, jclass cls)
{
    uint32_t bridged = atomic_load_explicit(&g_game.frames, memory_order_relaxed);
    if (bridged)
        return (jlong)bridged;
    // The scroll-only bridge does not publish a frame counter; use frames presented by vkshim.
    static uint64_t (*vkshim_frames)(void);
    if (!vkshim_frames)
    {
        void* lib = dlopen("libvkshim.so", RTLD_NOW | RTLD_NOLOAD);
        if (lib)
            vkshim_frames = (uint64_t (*)(void))dlsym(lib, "vkshim_frame_count");
    }
    return vkshim_frames ? (jlong)vkshim_frames() : 0;
}

// -1 = the game has not reported yet; else bit 0 = cursor locked, bit 1 = cursor visible.
IL2MONO_API jint JNICALL Java_com_stormdroid_game_NativeInput_nativeGetCursorState(JNIEnv* env, jclass cls)
{
    int32_t locked = atomic_load_explicit(&g_game.cursor_locked, memory_order_relaxed);
    if (locked < 0)
        return -1;
    int32_t visible = atomic_load_explicit(&g_game.cursor_visible, memory_order_relaxed);
    return (locked ? 1 : 0) | (visible ? 2 : 0);
}

// ------------------------------------------------------------------ direct virtual mouse (legacy Input)
//
// ------------------------------------------------------------------ virtual mouse & keyboard (legacy UnityEngine.Input)
//
// Elin uses Unity's legacy Input API (UnityEngine.Input.mousePosition, GetMouseButton*, GetKey*,
// anyKey, inputString, StandaloneInputModule) rather than Input.GetTouch(). On Android, injecting
// synthetic SOURCE_MOUSE MotionEvents through UnityPlayer.injectEvent() failed to register clicks
// reliably, and on-screen buttons need every keyboard key (Esc, Tab, F1-F15, modifiers, symbols,
// arrows, numpad, etc.) as well as mouse buttons and scroll wheel. Instead, we intercept the legacy
// Input icalls directly and feed them from NativeTouchOverlay over JNI, scaled by Screen.width /
// Screen.height.
//
// Per-frame edge latching (keyed on Time.frameCount):
//   - Press and release edges are queued into per-button / per-key FIFOs (so a quick tap between
//     two slow frames still produces a distinct Down frame followed by an Up frame).
//   - At most one edge transition per button/key is popped per Unity frame.
//   - While a button or key's Down edge is active this frame, GetMouseButton/GetKey also returns
//     true so both edge-based and level-based checks agree.
//   - Real hardware keyboard/mouse events still fall through via the original icalls OR'd together.

#define VMOUSE_BUTTONS 3
#define VMOUSE_QUEUE_CAP 32
#define VKEY_MAX 330            // covers UnityEngine.KeyCode 0..329 (Mouse0..Mouse6 included)
#define VKEY_EDGE_CAP 256
#define VKEY_STR_CAP 64

typedef struct { float x, y, z; } VMouseVec3;
typedef struct { float x, y; } VMouseVec2;

typedef int32_t (*GetFrameCountFn)(void);
typedef int32_t (*GetScreenDimFn)(void);
typedef uint8_t (*GetMousePresentFn)(void);
typedef int32_t (*GetTouchCountFn)(void);
typedef void (*GetMousePosInjectedFn)(VMouseVec3* out);
typedef void (*GetMouseScrollInjectedFn)(VMouseVec2* out);
typedef uint8_t (*GetMouseButtonFn)(int32_t button);
typedef uint8_t (*GetKeyIntFn)(int32_t key);
typedef uint8_t (*GetKeyStringFn)(void* mono_str);
typedef uint8_t (*GetAnyKeyFn)(void);
typedef void* (*GetInputStringFn)(void);
typedef uint8_t (*EventPopFn)(void* out_event);
typedef int32_t (*EventGetCountFn)(void);
typedef void (*EventSetIntFn)(void* evt, int32_t value);
typedef void (*EventSetCharFn)(void* evt, uint16_t value);

static GetFrameCountFn g_orig_get_frame_count;
static GetScreenDimFn g_orig_get_screen_width;
static GetScreenDimFn g_orig_get_screen_height;
static GetMousePresentFn g_orig_get_mouse_present;
static GetTouchCountFn g_orig_get_touch_count;
static GetMousePosInjectedFn g_orig_get_mouse_pos;
static GetMouseScrollInjectedFn g_orig_get_mouse_scroll;
static GetMouseButtonFn g_orig_get_mouse_button;
static GetMouseButtonFn g_orig_get_mouse_button_down;
static GetMouseButtonFn g_orig_get_mouse_button_up;
static GetKeyIntFn g_orig_get_key_int;
static GetKeyIntFn g_orig_get_key_down_int;
static GetKeyIntFn g_orig_get_key_up_int;
static GetKeyStringFn g_orig_get_key_str;
static GetKeyStringFn g_orig_get_key_down_str;
static GetKeyStringFn g_orig_get_key_up_str;
static GetAnyKeyFn g_orig_get_any_key;
static GetAnyKeyFn g_orig_get_any_key_down;
static GetInputStringFn g_orig_get_input_string;
static EventPopFn g_orig_event_pop;
static EventGetCountFn g_orig_event_get_count;
static EventSetIntFn g_orig_event_set_type;
static EventSetIntFn g_orig_event_set_modifiers;
static EventSetCharFn g_orig_event_set_character;
static EventSetCharFn g_orig_event_set_key_code;

// Synthetic UnityEngine.Event queue (consumed by UGUI InputField & TMP_InputField via Event.PopEvent).
#define VEVENT_CAP 256
#define VEVENT_TYPE_KEY_DOWN 4
#define VEVENT_TYPE_KEY_UP 5
#define VEVENT_MOD_SHIFT 1
#define VEVENT_MOD_CTRL 2
#define VEVENT_MOD_ALT 4
#define VEVENT_MOD_CMD 8

typedef struct
{
    int32_t type;
    int32_t modifiers;
    uint16_t character;
    uint16_t key_code;
} VEventItem;

typedef struct
{
    int16_t key;
    uint8_t down;
} VKeyEdge;

typedef struct
{
    bool has_pos;
    bool touch_active;          // set once NativeTouchOverlay sends any touch/mouse event
    float nx, ny;               // normalized [0..1] in player view, top-left origin
    float scroll_x, scroll_y;   // accumulated wheel delta waiting for the next frame
    float frame_scroll_x, frame_scroll_y;
    int32_t last_frame;
    bool initialized_frame;
    bool held[VMOUSE_BUTTONS];
    bool down_this_frame[VMOUSE_BUTTONS];
    bool up_this_frame[VMOUSE_BUTTONS];
    uint8_t queue[VMOUSE_BUTTONS][VMOUSE_QUEUE_CAP]; // 1 = down, 0 = up
    unsigned q_head[VMOUSE_BUTTONS];
    unsigned q_count[VMOUSE_BUTTONS];

    // Virtual keyboard state (indexed by UnityEngine.KeyCode 0..VKEY_MAX-1)
    bool key_held[VKEY_MAX];
    bool key_down_frame[VKEY_MAX];
    bool key_up_frame[VKEY_MAX];
    int key_held_count;
    bool any_key_down_frame;
    VKeyEdge key_q[VKEY_EDGE_CAP];
    unsigned key_q_head;
    unsigned key_q_count;
    char input_str_pending[VKEY_STR_CAP];
    unsigned input_str_pending_len;
    char input_str_frame[VKEY_STR_CAP];
    unsigned input_str_frame_len;

    // Synthetic Event.PopEvent queue for UGUI InputField & TMP_InputField.
    VEventItem ev_q[VEVENT_CAP];
    unsigned ev_head;
    unsigned ev_count;
    unsigned log_ev_count;

    unsigned log_poll_count;
    unsigned log_edge_count;
    unsigned log_key_count;
} VMouseState;

static VMouseState g_vmouse;
static pthread_mutex_t g_vmouse_lock = PTHREAD_MUTEX_INITIALIZER;

static float clamp01(float v)
{
    if (!isfinite(v)) return 0.5f;
    return v < 0.f ? 0.f : (v > 1.f ? 1.f : v);
}

static bool ascii_ieq(const char* a, const char* b)
{
    for (; *a && *b; a++, b++)
    {
        unsigned char ca = (unsigned char)*a;
        unsigned char cb = (unsigned char)*b;
        if (ca >= 'A' && ca <= 'Z') ca = (unsigned char)(ca + ('a' - 'A'));
        if (cb >= 'A' && cb <= 'Z') cb = (unsigned char)(cb + ('a' - 'A'));
        if (ca != cb) return false;
    }
    return *a == 0 && *b == 0;
}

// Converts Unity legacy Input.GetKey("...") string names to UnityEngine.KeyCode values.
static int32_t unity_key_name_to_code(const char* name)
{
    if (!name || !name[0]) return 0;
    if (name[1] == 0)
    {
        unsigned char c = (unsigned char)name[0];
        if (c >= 'A' && c <= 'Z') return (int32_t)(c + ('a' - 'A'));
        if (c >= 32 && c <= 126) return (int32_t)c;
        return 0;
    }
    if ((name[0] == 'f' || name[0] == 'F') && name[1] >= '1' && name[1] <= '9')
    {
        int n = atoi(name + 1);
        if (n >= 1 && n <= 15) return 281 + n;
    }
    if (name[0] == '[' && name[1] && name[2] == ']' && name[3] == 0)
    {
        char ch = name[1];
        if (ch >= '0' && ch <= '9') return 256 + (ch - '0');
        if (ch == '.') return 266;
        if (ch == '/') return 267;
        if (ch == '*') return 268;
        if (ch == '-') return 269;
        if (ch == '+') return 270;
        if (ch == '=') return 272;
    }
    if (ascii_ieq(name, "enter")) return 271;
    if (ascii_ieq(name, "return")) return 13;
    if (ascii_ieq(name, "escape") || ascii_ieq(name, "esc")) return 27;
    if (ascii_ieq(name, "space")) return 32;
    if (ascii_ieq(name, "tab")) return 9;
    if (ascii_ieq(name, "backspace")) return 8;
    if (ascii_ieq(name, "delete")) return 127;
    if (ascii_ieq(name, "insert")) return 277;
    if (ascii_ieq(name, "home")) return 278;
    if (ascii_ieq(name, "end")) return 279;
    if (ascii_ieq(name, "page up") || ascii_ieq(name, "pageup")) return 280;
    if (ascii_ieq(name, "page down") || ascii_ieq(name, "pagedown")) return 281;
    if (ascii_ieq(name, "up")) return 273;
    if (ascii_ieq(name, "down")) return 274;
    if (ascii_ieq(name, "right")) return 275;
    if (ascii_ieq(name, "left")) return 276;
    if (ascii_ieq(name, "left shift")) return 304;
    if (ascii_ieq(name, "right shift")) return 303;
    if (ascii_ieq(name, "left ctrl")) return 306;
    if (ascii_ieq(name, "right ctrl")) return 305;
    if (ascii_ieq(name, "left alt")) return 308;
    if (ascii_ieq(name, "right alt")) return 307;
    if (ascii_ieq(name, "alt gr")) return 313;
    if (ascii_ieq(name, "left cmd") || ascii_ieq(name, "left meta")) return 310;
    if (ascii_ieq(name, "right cmd") || ascii_ieq(name, "right meta")) return 309;
    if (ascii_ieq(name, "caps lock")) return 301;
    if (ascii_ieq(name, "numlock") || ascii_ieq(name, "num lock")) return 300;
    if (ascii_ieq(name, "scroll lock")) return 302;
    if (ascii_ieq(name, "pause")) return 19;
    if (ascii_ieq(name, "clear")) return 12;
    if (ascii_ieq(name, "print screen") || ascii_ieq(name, "print")) return 316;
    if (ascii_ieq(name, "sys req")) return 317;
    if (ascii_ieq(name, "break")) return 318;
    if (ascii_ieq(name, "menu")) return 319;
    if (ascii_ieq(name, "help")) return 315;
    if (ascii_ieq(name, "mouse 0")) return 323;
    if (ascii_ieq(name, "mouse 1")) return 324;
    if (ascii_ieq(name, "mouse 2")) return 325;
    if (ascii_ieq(name, "mouse 3")) return 326;
    if (ascii_ieq(name, "mouse 4")) return 327;
    if (ascii_ieq(name, "mouse 5")) return 328;
    if (ascii_ieq(name, "mouse 6")) return 329;
    return 0;
}

// Returns the ASCII character emitted into Input.inputString on key-down, or 0 for non-text keys.
static char keycode_to_input_char(int32_t key, bool shifted)
{
    if (key >= 'a' && key <= 'z') return (char)(shifted ? (key - ('a' - 'A')) : key);
    if (key >= '0' && key <= '9')
    {
        if (!shifted) return (char)key;
        static const char shift_num[10] = { ')', '!', '@', '#', '$', '%', '^', '&', '*', '(' };
        return shift_num[key - '0'];
    }
    if (key >= 256 && key <= 265) return (char)('0' + (key - 256));
    switch (key)
    {
        case 8: return '\b';
        case 9: return '\t';
        case 13:
        case 271: return '\r';
        case 32: return ' ';
        case 45: return shifted ? '_' : '-';
        case 61: return shifted ? '+' : '=';
        case 91: return shifted ? '{' : '[';
        case 93: return shifted ? '}' : ']';
        case 92: return shifted ? '|' : '\\';
        case 59: return shifted ? ':' : ';';
        case 39: return shifted ? '"' : '\'';
        case 96: return shifted ? '~' : '`';
        case 44: return shifted ? '<' : ',';
        case 46: return shifted ? '>' : '.';
        case 47: return shifted ? '?' : '/';
        case 266: return '.';
        case 267: return '/';
        case 268: return '*';
        case 269: return '-';
        case 270: return '+';
        case 272: return '=';
        default:
            if (key >= 33 && key <= 126) return (char)key;
            return 0;
    }
}

static void vkey_push_input_char_locked(char ch)
{
    if (!ch || g_vmouse.input_str_pending_len + 1 >= VKEY_STR_CAP) return;
    g_vmouse.input_str_pending[g_vmouse.input_str_pending_len++] = ch;
    g_vmouse.input_str_pending[g_vmouse.input_str_pending_len] = '\0';
}

static void vkey_push_input_utf16_locked(uint16_t ch)
{
    if (ch == 0) return;
    if (ch < 0x80)
    {
        vkey_push_input_char_locked((char)ch);
        return;
    }
    if (ch < 0x800)
    {
        if (g_vmouse.input_str_pending_len + 2 >= VKEY_STR_CAP) return;
        g_vmouse.input_str_pending[g_vmouse.input_str_pending_len++] = (char)(0xC0 | (ch >> 6));
        g_vmouse.input_str_pending[g_vmouse.input_str_pending_len++] = (char)(0x80 | (ch & 0x3F));
        g_vmouse.input_str_pending[g_vmouse.input_str_pending_len] = '\0';
        return;
    }
    if (g_vmouse.input_str_pending_len + 3 >= VKEY_STR_CAP) return;
    g_vmouse.input_str_pending[g_vmouse.input_str_pending_len++] = (char)(0xE0 | (ch >> 12));
    g_vmouse.input_str_pending[g_vmouse.input_str_pending_len++] = (char)(0x80 | ((ch >> 6) & 0x3F));
    g_vmouse.input_str_pending[g_vmouse.input_str_pending_len++] = (char)(0x80 | (ch & 0x3F));
    g_vmouse.input_str_pending[g_vmouse.input_str_pending_len] = '\0';
}

static int32_t vkey_current_modifiers_locked(void)
{
    int32_t mods = 0;
    if (g_vmouse.key_held[304] || g_vmouse.key_held[303]) mods |= VEVENT_MOD_SHIFT;
    if (g_vmouse.key_held[306] || g_vmouse.key_held[305]) mods |= VEVENT_MOD_CTRL;
    if (g_vmouse.key_held[308] || g_vmouse.key_held[307]) mods |= VEVENT_MOD_ALT;
    if (g_vmouse.key_held[310] || g_vmouse.key_held[309]) mods |= VEVENT_MOD_CMD;
    return mods;
}

static void vevent_push_locked(int32_t type, int32_t modifiers, uint16_t character, uint16_t key_code)
{
    if (g_vmouse.ev_count >= VEVENT_CAP)
    {
        g_vmouse.ev_head = (g_vmouse.ev_head + 1) % VEVENT_CAP;
        g_vmouse.ev_count--;
    }
    unsigned tail = (g_vmouse.ev_head + g_vmouse.ev_count) % VEVENT_CAP;
    g_vmouse.ev_q[tail].type = type;
    g_vmouse.ev_q[tail].modifiers = modifiers;
    g_vmouse.ev_q[tail].character = character;
    g_vmouse.ev_q[tail].key_code = key_code;
    g_vmouse.ev_count++;
}

static uint16_t input_char_to_keycode(uint16_t ch, bool* out_shifted)
{
    if (out_shifted) *out_shifted = false;
    if (ch >= 'a' && ch <= 'z') return ch;
    if (ch >= 'A' && ch <= 'Z')
    {
        if (out_shifted) *out_shifted = true;
        return (uint16_t)(ch + ('a' - 'A'));
    }
    if (ch >= '0' && ch <= '9') return ch;
    switch (ch)
    {
        case '\b': return 8;
        case '\t': return 9;
        case '\r':
        case '\n': return 13;
        case ' ': return 32;
        case '_': if (out_shifted) *out_shifted = true; return 45;
        case '+': if (out_shifted) *out_shifted = true; return 61;
        case '{': if (out_shifted) *out_shifted = true; return 91;
        case '}': if (out_shifted) *out_shifted = true; return 93;
        case '|': if (out_shifted) *out_shifted = true; return 92;
        case ':': if (out_shifted) *out_shifted = true; return 59;
        case '"': if (out_shifted) *out_shifted = true; return 39;
        case '~': if (out_shifted) *out_shifted = true; return 96;
        case '<': if (out_shifted) *out_shifted = true; return 44;
        case '>': if (out_shifted) *out_shifted = true; return 46;
        case '?': if (out_shifted) *out_shifted = true; return 47;
        case '!': if (out_shifted) *out_shifted = true; return '1';
        case '@': if (out_shifted) *out_shifted = true; return '2';
        case '#': if (out_shifted) *out_shifted = true; return '3';
        case '$': if (out_shifted) *out_shifted = true; return '4';
        case '%': if (out_shifted) *out_shifted = true; return '5';
        case '^': if (out_shifted) *out_shifted = true; return '6';
        case '&': if (out_shifted) *out_shifted = true; return '7';
        case '*': if (out_shifted) *out_shifted = true; return '8';
        case '(': if (out_shifted) *out_shifted = true; return '9';
        case ')': if (out_shifted) *out_shifted = true; return '0';
        default:
            if (ch >= 33 && ch <= 126) return ch;
            return 0;
    }
}

static void vkey_push_edge_locked(int32_t key, bool down)
{
    if (key <= 0 || key >= VKEY_MAX) return;
    if (g_vmouse.key_q_count >= VKEY_EDGE_CAP)
    {
        g_vmouse.key_q_head = (g_vmouse.key_q_head + 1) % VKEY_EDGE_CAP;
        g_vmouse.key_q_count--;
    }
    unsigned tail = (g_vmouse.key_q_head + g_vmouse.key_q_count) % VKEY_EDGE_CAP;
    g_vmouse.key_q[tail].key = (int16_t)key;
    g_vmouse.key_q[tail].down = down ? 1 : 0;
    g_vmouse.key_q_count++;
}

// Called with g_vmouse_lock held. Advances latched per-frame edges when Time.frameCount changes.
static void vmouse_advance_frame_locked(void)
{
    int32_t frame = g_orig_get_frame_count ? g_orig_get_frame_count() : 0;
    if (g_vmouse.initialized_frame && frame == g_vmouse.last_frame)
        return;

    g_vmouse.initialized_frame = true;
    g_vmouse.last_frame = frame;

    g_vmouse.frame_scroll_x = g_vmouse.scroll_x;
    g_vmouse.frame_scroll_y = g_vmouse.scroll_y;
    g_vmouse.scroll_x = 0.f;
    g_vmouse.scroll_y = 0.f;

    g_vmouse.any_key_down_frame = false;
    g_vmouse.input_str_frame_len = g_vmouse.input_str_pending_len;
    if (g_vmouse.input_str_pending_len > 0)
    {
        memcpy(g_vmouse.input_str_frame, g_vmouse.input_str_pending, g_vmouse.input_str_pending_len + 1);
        g_vmouse.input_str_pending_len = 0;
        g_vmouse.input_str_pending[0] = '\0';
    }
    else
    {
        g_vmouse.input_str_frame[0] = '\0';
    }

    for (int b = 0; b < VMOUSE_BUTTONS; b++)
    {
        g_vmouse.down_this_frame[b] = false;
        g_vmouse.up_this_frame[b] = false;
        if (g_vmouse.q_count[b] > 0)
        {
            uint8_t down = g_vmouse.queue[b][g_vmouse.q_head[b]];
            g_vmouse.q_head[b] = (g_vmouse.q_head[b] + 1) % VMOUSE_QUEUE_CAP;
            g_vmouse.q_count[b]--;
            if (down)
            {
                g_vmouse.held[b] = true;
                g_vmouse.down_this_frame[b] = true;
            }
            else
            {
                g_vmouse.held[b] = false;
                g_vmouse.up_this_frame[b] = true;
            }
            if (g_vmouse.log_edge_count < 60)
            {
                g_vmouse.log_edge_count++;
                LOGI("vmouse frame=%d btn=%d edge=%s norm=(%.3f,%.3f)",
                     frame, b, down ? "DOWN" : "UP", g_vmouse.nx, g_vmouse.ny);
            }
        }
    }

    // Clear last frame's key edges, then apply at most one queued edge per key this frame.
    memset(g_vmouse.key_down_frame, 0, sizeof(g_vmouse.key_down_frame));
    memset(g_vmouse.key_up_frame, 0, sizeof(g_vmouse.key_up_frame));

    unsigned remaining = g_vmouse.key_q_count;
    unsigned i = 0;
    bool touched[VKEY_MAX];
    memset(touched, 0, sizeof(touched));
    while (i < remaining)
    {
        unsigned idx = (g_vmouse.key_q_head + i) % VKEY_EDGE_CAP;
        int16_t k = g_vmouse.key_q[idx].key;
        uint8_t down = g_vmouse.key_q[idx].down;
        if (!touched[k])
        {
            touched[k] = true;
            // Remove from queue by compacting in place when needed.
            if (i == 0)
            {
                g_vmouse.key_q_head = (g_vmouse.key_q_head + 1) % VKEY_EDGE_CAP;
                g_vmouse.key_q_count--;
                remaining--;
            }
            else
            {
                for (unsigned j = i; j + 1 < remaining; j++)
                {
                    unsigned dst = (g_vmouse.key_q_head + j) % VKEY_EDGE_CAP;
                    unsigned src = (g_vmouse.key_q_head + j + 1) % VKEY_EDGE_CAP;
                    g_vmouse.key_q[dst] = g_vmouse.key_q[src];
                }
                g_vmouse.key_q_count--;
                remaining--;
            }
            if (down)
            {
                if (!g_vmouse.key_held[k])
                    g_vmouse.key_held_count++;
                g_vmouse.key_held[k] = true;
                g_vmouse.key_down_frame[k] = true;
                g_vmouse.any_key_down_frame = true;
            }
            else
            {
                if (g_vmouse.key_held[k] && g_vmouse.key_held_count > 0)
                    g_vmouse.key_held_count--;
                g_vmouse.key_held[k] = false;
                g_vmouse.key_up_frame[k] = true;
            }
            if (g_vmouse.log_key_count < 80)
            {
                g_vmouse.log_key_count++;
                LOGI("vkey frame=%d code=%d edge=%s held=%d", frame, (int)k, down ? "DOWN" : "UP", g_vmouse.key_held_count);
            }
            continue;
        }
        i++;
    }
}

static void vmouse_push_edge_locked(int button, bool down)
{
    if (button < 0 || button >= VMOUSE_BUTTONS) return;
    if (g_vmouse.q_count[button] >= VMOUSE_QUEUE_CAP)
    {
        // Drop oldest edge if overwhelmed so we never stall.
        g_vmouse.q_head[button] = (g_vmouse.q_head[button] + 1) % VMOUSE_QUEUE_CAP;
        g_vmouse.q_count[button]--;
    }
    unsigned tail = (g_vmouse.q_head[button] + g_vmouse.q_count[button]) % VMOUSE_QUEUE_CAP;
    g_vmouse.queue[button][tail] = down ? 1 : 0;
    g_vmouse.q_count[button]++;
}

static uint8_t vmouse_get_present(void)
{
    return 1;
}

static int32_t vmouse_get_touch_count(void)
{
    pthread_mutex_lock(&g_vmouse_lock);
    bool active = g_vmouse.touch_active;
    pthread_mutex_unlock(&g_vmouse_lock);
    if (active)
        return 0; // Keep UGUI StandaloneInputModule cleanly on the virtual mouse path.
    return g_orig_get_touch_count ? g_orig_get_touch_count() : 0;
}

static void vmouse_get_position_injected(VMouseVec3* out)
{
    if (!out) return;
    pthread_mutex_lock(&g_vmouse_lock);
    vmouse_advance_frame_locked();
    bool has_pos = g_vmouse.has_pos;
    float nx = g_vmouse.nx;
    float ny = g_vmouse.ny;
    bool do_log = has_pos && g_vmouse.log_poll_count < 10;
    if (do_log) g_vmouse.log_poll_count++;
    pthread_mutex_unlock(&g_vmouse_lock);

    if (!has_pos)
    {
        if (g_orig_get_mouse_pos)
            g_orig_get_mouse_pos(out);
        else
            out->x = out->y = out->z = 0.f;
        return;
    }

    int32_t w = g_orig_get_screen_width ? g_orig_get_screen_width() : 0;
    int32_t h = g_orig_get_screen_height ? g_orig_get_screen_height() : 0;
    if (w <= 0) w = il2mono_cfg.render_width > 0 ? il2mono_cfg.render_width : 1600;
    if (h <= 0) h = il2mono_cfg.render_height > 0 ? il2mono_cfg.render_height : 720;

    out->x = nx * (float)w;
    // Unity Screen coordinates have origin at bottom-left; Android view coordinates are top-left.
    out->y = (1.f - ny) * (float)h;
    out->z = 0.f;

    if (do_log)
        LOGI("vmouse poll pos=(%.1f,%.1f) screen=%dx%d norm=(%.3f,%.3f)",
             out->x, out->y, w, h, nx, ny);
}

static void vmouse_get_scroll_injected(VMouseVec2* out)
{
    if (!out) return;
    pthread_mutex_lock(&g_vmouse_lock);
    vmouse_advance_frame_locked();
    float sx = g_vmouse.frame_scroll_x;
    float sy = g_vmouse.frame_scroll_y;
    pthread_mutex_unlock(&g_vmouse_lock);
    out->x = sx;
    out->y = sy;
}

static uint8_t vmouse_get_button(int32_t button)
{
    uint8_t orig = g_orig_get_mouse_button ? (g_orig_get_mouse_button(button) ? 1 : 0) : 0;
    if (button < 0 || button >= VMOUSE_BUTTONS)
        return orig;
    pthread_mutex_lock(&g_vmouse_lock);
    vmouse_advance_frame_locked();
    uint8_t r = (g_vmouse.held[button] || g_vmouse.down_this_frame[button] || orig) ? 1 : 0;
    pthread_mutex_unlock(&g_vmouse_lock);
    return r;
}

static uint8_t vmouse_get_button_down(int32_t button)
{
    uint8_t orig = g_orig_get_mouse_button_down ? (g_orig_get_mouse_button_down(button) ? 1 : 0) : 0;
    if (button < 0 || button >= VMOUSE_BUTTONS)
        return orig;
    pthread_mutex_lock(&g_vmouse_lock);
    vmouse_advance_frame_locked();
    uint8_t r = (g_vmouse.down_this_frame[button] || orig) ? 1 : 0;
    pthread_mutex_unlock(&g_vmouse_lock);
    return r;
}

static uint8_t vmouse_get_button_up(int32_t button)
{
    uint8_t orig = g_orig_get_mouse_button_up ? (g_orig_get_mouse_button_up(button) ? 1 : 0) : 0;
    if (button < 0 || button >= VMOUSE_BUTTONS)
        return orig;
    pthread_mutex_lock(&g_vmouse_lock);
    vmouse_advance_frame_locked();
    uint8_t r = (g_vmouse.up_this_frame[button] || orig) ? 1 : 0;
    pthread_mutex_unlock(&g_vmouse_lock);
    return r;
}

static uint8_t vkey_get_int(int32_t key)
{
    uint8_t orig = g_orig_get_key_int ? (g_orig_get_key_int(key) ? 1 : 0) : 0;
    if (key <= 0 || key >= VKEY_MAX)
        return orig;
    pthread_mutex_lock(&g_vmouse_lock);
    vmouse_advance_frame_locked();
    bool virt = g_vmouse.key_held[key] || g_vmouse.key_down_frame[key];
    if (key >= 323 && key <= 325)
                virt = virt || g_vmouse.held[key - 323] || g_vmouse.down_this_frame[key - 323];
    pthread_mutex_unlock(&g_vmouse_lock);
    return (virt || orig) ? 1 : 0;
}

static uint8_t vkey_get_down_int(int32_t key)
{
    uint8_t orig = g_orig_get_key_down_int ? (g_orig_get_key_down_int(key) ? 1 : 0) : 0;
    if (key <= 0 || key >= VKEY_MAX)
        return orig;
    pthread_mutex_lock(&g_vmouse_lock);
    vmouse_advance_frame_locked();
    bool virt = g_vmouse.key_down_frame[key];
    if (key >= 323 && key <= 325)
        virt = virt || g_vmouse.down_this_frame[key - 323];
    pthread_mutex_unlock(&g_vmouse_lock);
    return (virt || orig) ? 1 : 0;
}

static uint8_t vkey_get_up_int(int32_t key)
{
    uint8_t orig = g_orig_get_key_up_int ? (g_orig_get_key_up_int(key) ? 1 : 0) : 0;
    if (key <= 0 || key >= VKEY_MAX)
        return orig;
    pthread_mutex_lock(&g_vmouse_lock);
    vmouse_advance_frame_locked();
    bool virt = g_vmouse.key_up_frame[key];
    if (key >= 323 && key <= 325)
        virt = virt || g_vmouse.up_this_frame[key - 323];
    pthread_mutex_unlock(&g_vmouse_lock);
    return (virt || orig) ? 1 : 0;
}

static int32_t mono_str_to_keycode(void* mono_str)
{
    if (!mono_str || !p_mono_string_to_utf8 || !p_mono_free) return 0;
    char* utf8 = p_mono_string_to_utf8(mono_str);
    if (!utf8) return 0;
    int32_t code = unity_key_name_to_code(utf8);
    p_mono_free(utf8);
    return code;
}

static uint8_t vkey_get_str(void* mono_str)
{
    uint8_t orig = g_orig_get_key_str ? (g_orig_get_key_str(mono_str) ? 1 : 0) : 0;
    if (orig) return 1;
    int32_t code = mono_str_to_keycode(mono_str);
    if (code <= 0 || code >= VKEY_MAX) return 0;
    pthread_mutex_lock(&g_vmouse_lock);
    vmouse_advance_frame_locked();
    bool virt = g_vmouse.key_held[code] || g_vmouse.key_down_frame[code];
    pthread_mutex_unlock(&g_vmouse_lock);
    return virt ? 1 : 0;
}

static uint8_t vkey_get_down_str(void* mono_str)
{
    uint8_t orig = g_orig_get_key_down_str ? (g_orig_get_key_down_str(mono_str) ? 1 : 0) : 0;
    if (orig) return 1;
    int32_t code = mono_str_to_keycode(mono_str);
    if (code <= 0 || code >= VKEY_MAX) return 0;
    pthread_mutex_lock(&g_vmouse_lock);
    vmouse_advance_frame_locked();
    bool virt = g_vmouse.key_down_frame[code];
    pthread_mutex_unlock(&g_vmouse_lock);
    return virt ? 1 : 0;
}

static uint8_t vkey_get_up_str(void* mono_str)
{
    uint8_t orig = g_orig_get_key_up_str ? (g_orig_get_key_up_str(mono_str) ? 1 : 0) : 0;
    if (orig) return 1;
    int32_t code = mono_str_to_keycode(mono_str);
    if (code <= 0 || code >= VKEY_MAX) return 0;
    pthread_mutex_lock(&g_vmouse_lock);
    vmouse_advance_frame_locked();
    bool virt = g_vmouse.key_up_frame[code];
    pthread_mutex_unlock(&g_vmouse_lock);
    return virt ? 1 : 0;
}

static uint8_t vkey_get_any_key(void)
{
    uint8_t orig = g_orig_get_any_key ? (g_orig_get_any_key() ? 1 : 0) : 0;
    pthread_mutex_lock(&g_vmouse_lock);
    vmouse_advance_frame_locked();
    bool virt = g_vmouse.key_held_count > 0 || g_vmouse.any_key_down_frame;
    for (int b = 0; b < VMOUSE_BUTTONS && !virt; b++)
        virt = g_vmouse.held[b] || g_vmouse.down_this_frame[b];
    pthread_mutex_unlock(&g_vmouse_lock);
    return (virt || orig) ? 1 : 0;
}

static uint8_t vkey_get_any_key_down(void)
{
    uint8_t orig = g_orig_get_any_key_down ? (g_orig_get_any_key_down() ? 1 : 0) : 0;
    pthread_mutex_lock(&g_vmouse_lock);
    vmouse_advance_frame_locked();
    bool virt = g_vmouse.any_key_down_frame;
    for (int b = 0; b < VMOUSE_BUTTONS && !virt; b++)
        virt = g_vmouse.down_this_frame[b];
    pthread_mutex_unlock(&g_vmouse_lock);
    return (virt || orig) ? 1 : 0;
}

static void* vkey_get_input_string(void)
{
    void* orig = g_orig_get_input_string ? g_orig_get_input_string() : NULL;
    char buf[VKEY_STR_CAP];
    unsigned len = 0;
    pthread_mutex_lock(&g_vmouse_lock);
    vmouse_advance_frame_locked();
    len = g_vmouse.input_str_frame_len;
    if (len > 0)
        memcpy(buf, g_vmouse.input_str_frame, len + 1);
    pthread_mutex_unlock(&g_vmouse_lock);

    if (len == 0 || !p_mono_string_new_wrapper)
        return orig;
    if (!orig || !p_mono_string_length || p_mono_string_length(orig) == 0)
        return p_mono_string_new_wrapper(buf);
    return orig;
}

static int32_t vevent_get_count(void)
{
    int32_t orig = g_orig_event_get_count ? g_orig_event_get_count() : 0;
    pthread_mutex_lock(&g_vmouse_lock);
    int32_t virt = (int32_t)g_vmouse.ev_count;
    pthread_mutex_unlock(&g_vmouse_lock);
    return orig + virt;
}

static uint8_t vevent_pop(void* out_event)
{
    // Drain synthetic keyboard events first so UGUI InputField / TMP_InputField see them immediately.
    if (out_event && g_orig_event_set_type && g_orig_event_set_modifiers
        && g_orig_event_set_character && g_orig_event_set_key_code)
    {
        VEventItem item;
        bool has_item = false;
        unsigned log_n = 0;
        pthread_mutex_lock(&g_vmouse_lock);
        if (g_vmouse.ev_count > 0)
        {
            item = g_vmouse.ev_q[g_vmouse.ev_head];
            g_vmouse.ev_head = (g_vmouse.ev_head + 1) % VEVENT_CAP;
            g_vmouse.ev_count--;
            has_item = true;
            if (g_vmouse.log_ev_count < 80)
            {
                g_vmouse.log_ev_count++;
                log_n = g_vmouse.log_ev_count;
            }
        }
        pthread_mutex_unlock(&g_vmouse_lock);

        if (has_item)
        {
            g_orig_event_set_type(out_event, item.type);
            g_orig_event_set_modifiers(out_event, item.modifiers);
            g_orig_event_set_character(out_event, item.character);
            g_orig_event_set_key_code(out_event, item.key_code);
            if (log_n > 0)
            {
                LOGI("vevent pop #%u type=%d mods=%d ch=0x%04x key=%u",
                     log_n, item.type, item.modifiers, (unsigned)item.character, (unsigned)item.key_code);
            }
            return 1;
        }
    }
    return g_orig_event_pop ? (g_orig_event_pop(out_event) ? 1 : 0) : 0;
}

const void* il2mono_mouse_override_icall(const char* name, const void* method)
{
    if (!strcmp(name, "UnityEngine.Time::get_frameCount"))
    {
        g_orig_get_frame_count = (GetFrameCountFn)method;
        LOGI("icall capture: %s", name);
        return method;
    }
    if (!strcmp(name, "UnityEngine.Screen::get_width"))
    {
        g_orig_get_screen_width = (GetScreenDimFn)method;
        LOGI("icall capture: %s", name);
        return method;
    }
    if (!strcmp(name, "UnityEngine.Screen::get_height"))
    {
        g_orig_get_screen_height = (GetScreenDimFn)method;
        LOGI("icall capture: %s", name);
        return method;
    }
    if (!strcmp(name, "UnityEngine.Input::get_mousePresent"))
    {
        g_orig_get_mouse_present = (GetMousePresentFn)method;
        LOGI("icall override: %s -> virtual mouse", name);
        return (const void*)vmouse_get_present;
    }
    if (!strcmp(name, "UnityEngine.Input::get_touchCount"))
    {
        g_orig_get_touch_count = (GetTouchCountFn)method;
        LOGI("icall override: %s -> 0 when virtual mouse active", name);
        return (const void*)vmouse_get_touch_count;
    }
    if (!strcmp(name, "UnityEngine.Input::get_mousePosition_Injected"))
    {
        g_orig_get_mouse_pos = (GetMousePosInjectedFn)method;
        LOGI("icall override: %s -> virtual mouse", name);
        return (const void*)vmouse_get_position_injected;
    }
    if (!strcmp(name, "UnityEngine.Input::get_mouseScrollDelta_Injected"))
    {
        g_orig_get_mouse_scroll = (GetMouseScrollInjectedFn)method;
        LOGI("icall override: %s -> virtual mouse", name);
        return (const void*)vmouse_get_scroll_injected;
    }
    if (!strcmp(name, "UnityEngine.Input::GetMouseButton"))
    {
        g_orig_get_mouse_button = (GetMouseButtonFn)method;
        LOGI("icall override: %s -> virtual mouse", name);
        return (const void*)vmouse_get_button;
    }
    if (!strcmp(name, "UnityEngine.Input::GetMouseButtonDown"))
    {
        g_orig_get_mouse_button_down = (GetMouseButtonFn)method;
        LOGI("icall override: %s -> virtual mouse", name);
        return (const void*)vmouse_get_button_down;
    }
    if (!strcmp(name, "UnityEngine.Input::GetMouseButtonUp"))
    {
        g_orig_get_mouse_button_up = (GetMouseButtonFn)method;
        LOGI("icall override: %s -> virtual mouse", name);
        return (const void*)vmouse_get_button_up;
    }
    if (!strcmp(name, "UnityEngine.Input::GetKeyInt"))
    {
        g_orig_get_key_int = (GetKeyIntFn)method;
        LOGI("icall override: %s -> virtual keyboard", name);
        return (const void*)vkey_get_int;
    }
    if (!strcmp(name, "UnityEngine.Input::GetKeyDownInt"))
    {
        g_orig_get_key_down_int = (GetKeyIntFn)method;
        LOGI("icall override: %s -> virtual keyboard", name);
        return (const void*)vkey_get_down_int;
    }
    if (!strcmp(name, "UnityEngine.Input::GetKeyUpInt"))
    {
        g_orig_get_key_up_int = (GetKeyIntFn)method;
        LOGI("icall override: %s -> virtual keyboard", name);
        return (const void*)vkey_get_up_int;
    }
    if (!strcmp(name, "UnityEngine.Input::GetKeyString"))
    {
        g_orig_get_key_str = (GetKeyStringFn)method;
        LOGI("icall override: %s -> virtual keyboard", name);
        return (const void*)vkey_get_str;
    }
    if (!strcmp(name, "UnityEngine.Input::GetKeyDownString"))
    {
        g_orig_get_key_down_str = (GetKeyStringFn)method;
        LOGI("icall override: %s -> virtual keyboard", name);
        return (const void*)vkey_get_down_str;
    }
    if (!strcmp(name, "UnityEngine.Input::GetKeyUpString"))
    {
        g_orig_get_key_up_str = (GetKeyStringFn)method;
        LOGI("icall override: %s -> virtual keyboard", name);
        return (const void*)vkey_get_up_str;
    }
    if (!strcmp(name, "UnityEngine.Input::get_anyKey"))
    {
        g_orig_get_any_key = (GetAnyKeyFn)method;
        LOGI("icall override: %s -> virtual keyboard", name);
        return (const void*)vkey_get_any_key;
    }
    if (!strcmp(name, "UnityEngine.Input::get_anyKeyDown"))
    {
        g_orig_get_any_key_down = (GetAnyKeyFn)method;
        LOGI("icall override: %s -> virtual keyboard", name);
        return (const void*)vkey_get_any_key_down;
    }
    if (!strcmp(name, "UnityEngine.Input::get_inputString"))
    {
        g_orig_get_input_string = (GetInputStringFn)method;
        LOGI("icall override: %s -> virtual keyboard", name);
        return (const void*)vkey_get_input_string;
    }
    if (!strcmp(name, "UnityEngine.Event::GetEventCount"))
    {
        g_orig_event_get_count = (EventGetCountFn)method;
        LOGI("icall override: %s -> virtual keyboard events", name);
        return (const void*)vevent_get_count;
    }
    if (!strcmp(name, "UnityEngine.Event::PopEvent"))
    {
        g_orig_event_pop = (EventPopFn)method;
        LOGI("icall override: %s -> virtual keyboard events", name);
        return (const void*)vevent_pop;
    }
    if (!strcmp(name, "UnityEngine.Event::set_type"))
    {
        g_orig_event_set_type = (EventSetIntFn)method;
        LOGI("icall capture: %s", name);
        return method;
    }
    if (!strcmp(name, "UnityEngine.Event::set_modifiers"))
    {
        g_orig_event_set_modifiers = (EventSetIntFn)method;
        LOGI("icall capture: %s", name);
        return method;
    }
    if (!strcmp(name, "UnityEngine.Event::set_character"))
    {
        g_orig_event_set_character = (EventSetCharFn)method;
        LOGI("icall capture: %s", name);
        return method;
    }
    if (!strcmp(name, "UnityEngine.Event::set_keyCode"))
    {
        g_orig_event_set_key_code = (EventSetCharFn)method;
        LOGI("icall capture: %s", name);
        return method;
    }
    return method;
}

// ------------------------------------------------------------------ JNI (com.elindroid.nativeunity.NativeTouchOverlay)

IL2MONO_API void JNICALL Java_com_elindroid_nativeunity_NativeTouchOverlay_nativeMouseMove(
    JNIEnv* env, jclass cls, jfloat nx, jfloat ny)
{
    pthread_mutex_lock(&g_vmouse_lock);
    g_vmouse.touch_active = true;
    g_vmouse.has_pos = true;
    g_vmouse.nx = clamp01(nx);
    g_vmouse.ny = clamp01(ny);
    pthread_mutex_unlock(&g_vmouse_lock);
}

IL2MONO_API void JNICALL Java_com_elindroid_nativeunity_NativeTouchOverlay_nativeMouseButton(
    JNIEnv* env, jclass cls, jint button, jboolean down, jfloat nx, jfloat ny)
{
    if (button < 0 || button >= VMOUSE_BUTTONS) return;
    pthread_mutex_lock(&g_vmouse_lock);
    g_vmouse.touch_active = true;
    g_vmouse.has_pos = true;
    g_vmouse.nx = clamp01(nx);
    g_vmouse.ny = clamp01(ny);
    vmouse_push_edge_locked((int)button, down != 0);
    pthread_mutex_unlock(&g_vmouse_lock);
}

IL2MONO_API void JNICALL Java_com_elindroid_nativeunity_NativeTouchOverlay_nativeMouseScroll(
    JNIEnv* env, jclass cls, jfloat sx, jfloat sy, jfloat nx, jfloat ny)
{
    if (!isfinite(sx) || !isfinite(sy)) return;
    pthread_mutex_lock(&g_vmouse_lock);
    g_vmouse.touch_active = true;
    g_vmouse.has_pos = true;
    g_vmouse.nx = clamp01(nx);
    g_vmouse.ny = clamp01(ny);
    g_vmouse.scroll_x += sx;
    g_vmouse.scroll_y += sy;
    pthread_mutex_unlock(&g_vmouse_lock);
}

IL2MONO_API void JNICALL Java_com_elindroid_nativeunity_NativeTouchOverlay_nativeKey(
    JNIEnv* env, jclass cls, jint unityKeyCode, jboolean down)
{
    if (unityKeyCode <= 0 || unityKeyCode >= VKEY_MAX) return;
    pthread_mutex_lock(&g_vmouse_lock);
    g_vmouse.touch_active = true;
    vkey_push_edge_locked((int32_t)unityKeyCode, down != 0);
    int32_t mods = vkey_current_modifiers_locked();
    if (down)
    {
        bool shifted = (mods & VEVENT_MOD_SHIFT) != 0;
        char ch = keycode_to_input_char((int32_t)unityKeyCode, shifted);
        if (ch) vkey_push_input_char_locked(ch);
        vevent_push_locked(VEVENT_TYPE_KEY_DOWN, mods, (uint16_t)(unsigned char)ch, (uint16_t)unityKeyCode);
    }
    else
    {
        vevent_push_locked(VEVENT_TYPE_KEY_UP, mods, 0, (uint16_t)unityKeyCode);
    }
    pthread_mutex_unlock(&g_vmouse_lock);
}

IL2MONO_API void JNICALL Java_com_elindroid_nativeunity_NativeTouchOverlay_nativeInputChar(
    JNIEnv* env, jclass cls, jint ch)
{
    if (ch <= 0 || ch > 0xFFFF) return;
    uint16_t u16 = (uint16_t)ch;
    pthread_mutex_lock(&g_vmouse_lock);
    g_vmouse.touch_active = true;
    vkey_push_input_utf16_locked(u16);
    bool shifted = false;
    uint16_t kc = input_char_to_keycode(u16, &shifted);
    int32_t mods = vkey_current_modifiers_locked() | (shifted ? VEVENT_MOD_SHIFT : 0);
    // UGUI InputField / TMP_InputField consume KeyDown events via Event.PopEvent().
    vevent_push_locked(VEVENT_TYPE_KEY_DOWN, mods, u16, kc);
    vevent_push_locked(VEVENT_TYPE_KEY_UP, mods, 0, kc);
    pthread_mutex_unlock(&g_vmouse_lock);
}

IL2MONO_API void JNICALL Java_com_elindroid_nativeunity_NativeTouchOverlay_nativeReleaseAllKeys(
    JNIEnv* env, jclass cls)
{
    pthread_mutex_lock(&g_vmouse_lock);
    for (int k = 1; k < VKEY_MAX; k++)
    {
        if (g_vmouse.key_held[k])
            vkey_push_edge_locked(k, false);
    }
    for (int b = 0; b < VMOUSE_BUTTONS; b++)
    {
        if (g_vmouse.held[b])
            vmouse_push_edge_locked(b, false);
    }
    pthread_mutex_unlock(&g_vmouse_lock);
}
