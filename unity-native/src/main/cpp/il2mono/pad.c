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
// Elin uses Unity's legacy mouse API (UnityEngine.Input.mousePosition, GetMouseButton*, StandaloneInputModule)
// rather than Input.GetTouch(). On Android, injecting synthetic SOURCE_MOUSE MotionEvents through
// UnityPlayer.injectEvent() failed to register clicks reliably. Instead, we intercept the legacy Input
// icalls directly and feed them from NativeTouchOverlay over JNI, scaled by Screen.width / Screen.height.
//
// Per-frame edge latching (keyed on Time.frameCount):
//   - Press and release edges are queued into per-button FIFOs (so a quick tap between two slow frames
//     still produces a distinct GetMouseButtonDown frame followed by a GetMouseButtonUp frame).
//   - At most one edge transition per button is popped per Unity frame.
//   - While a button's Down edge is active this frame, GetMouseButton(btn) also returns true so both
//     edge-based (GetMouseButtonDown) and level-based (GetMouseButton) UI checks agree.

#define VMOUSE_BUTTONS 3
#define VMOUSE_QUEUE_CAP 32

typedef struct { float x, y, z; } VMouseVec3;
typedef struct { float x, y; } VMouseVec2;

typedef int32_t (*GetFrameCountFn)(void);
typedef int32_t (*GetScreenDimFn)(void);
typedef uint8_t (*GetMousePresentFn)(void);
typedef int32_t (*GetTouchCountFn)(void);
typedef void (*GetMousePosInjectedFn)(VMouseVec3* out);
typedef void (*GetMouseScrollInjectedFn)(VMouseVec2* out);
typedef uint8_t (*GetMouseButtonFn)(int32_t button);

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
    unsigned log_poll_count;
    unsigned log_edge_count;
} VMouseState;

static VMouseState g_vmouse;
static pthread_mutex_t g_vmouse_lock = PTHREAD_MUTEX_INITIALIZER;

static float clamp01(float v)
{
    if (!isfinite(v)) return 0.5f;
    return v < 0.f ? 0.f : (v > 1.f ? 1.f : v);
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
    if (button < 0 || button >= VMOUSE_BUTTONS)
        return g_orig_get_mouse_button ? (g_orig_get_mouse_button(button) ? 1 : 0) : 0;
    pthread_mutex_lock(&g_vmouse_lock);
    vmouse_advance_frame_locked();
    uint8_t r = (g_vmouse.held[button] || g_vmouse.down_this_frame[button]) ? 1 : 0;
    pthread_mutex_unlock(&g_vmouse_lock);
    return r;
}

static uint8_t vmouse_get_button_down(int32_t button)
{
    if (button < 0 || button >= VMOUSE_BUTTONS)
        return g_orig_get_mouse_button_down ? (g_orig_get_mouse_button_down(button) ? 1 : 0) : 0;
    pthread_mutex_lock(&g_vmouse_lock);
    vmouse_advance_frame_locked();
    uint8_t r = g_vmouse.down_this_frame[button] ? 1 : 0;
    pthread_mutex_unlock(&g_vmouse_lock);
    return r;
}

static uint8_t vmouse_get_button_up(int32_t button)
{
    if (button < 0 || button >= VMOUSE_BUTTONS)
        return g_orig_get_mouse_button_up ? (g_orig_get_mouse_button_up(button) ? 1 : 0) : 0;
    pthread_mutex_lock(&g_vmouse_lock);
    vmouse_advance_frame_locked();
    uint8_t r = g_vmouse.up_this_frame[button] ? 1 : 0;
    pthread_mutex_unlock(&g_vmouse_lock);
    return r;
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
