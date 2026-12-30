"""Patch the Android libunity.so of Unity 2021.3.45f2 (il2cpp Release arm64-v8a).

Ported from StormDroid (https://github.com/udarmolota/StormDroid, GPL-3.0, Copyright (c) 2026
udarmolota), tools/unity/patch_libunity.py. ElinDroid's native module is GPL-3.0.

  * build-target check in SerializedFile::ReadMetadata<false> (little-endian files; found with Unity's own
    Symbols/arm64-v8a/libunity.sym.so), so the player accepts the game's Windows-tagged serialized files:
        0x5deab0  cmp  w1, #0xd   ->  mov w1, #0xd   (the file is treated as an Android file)
        0x5deab8  b.ne <error>    ->  nop
  * the one dlopen("libvulkan.so") name -> "libvkshim.so" (same length; the Vulkan shim in
    unity/src/main/cpp/vkshim loads the system libvulkan.so itself).
  * early-boot diagnostics: DebugStringToFile calls inside UnityInitApplication (0x60cab8..0x60df84)
    and the failure log inside CreateDirectory (0x4f8354) are redirected to a tiny logcat adapter in
    verified alignment padding. Release Unity otherwise discards those messages, including its IL2CPP
    resource-extraction and directory-creation failures.
  * Android 11+ FilesDir fix + diagnostics in CreateDirectoryRecursive (0x4fae6c) and createSpecialDir
    (0x606c44): Unity's CreateDirectoryRecursive checks/recurses on parent directories BEFORE checking
    whether the target directory itself already exists. On Android 14, app-owned directories are r/w
    while parent dirs (/data/user/0, /storage/emulated/0/Android/data) deny read/write. We check
    IsDirectoryCreated(self) first, and emit one-shot boot logcat lines showing the exact outcome of
    createSpecialDir / CreateDirectoryRecursive / CreateDirectory::IsDir / getSpecialDir.

The original bytes and the file's SHA-256 are verified first, so the script refuses any other libunity build.
usage: patch_libunity.py IN OUT
"""
import hashlib, struct, sys

# Variations/il2cpp/Release/Libs/arm64-v8a/libunity.so of UnitySetup-Android-Support-for-Editor-2021.3.45f2.pkg
ORIG_SHA256 = "dab8b8d67f215b8f8c83870a3ef4b118e5a0e0e2c225eb1f48e23ba9f1bc582c"
CMP_ADDR, BNE_ADDR = 0x5DEAB0, 0x5DEAB8
CMP_W1_13 = 0x7100343F   # cmp w1, #0xd
MOV_W1_13 = 0x528001A1   # mov w1, #0xd
NOP = 0xD503201F
VULKAN, SHIM = b"libvulkan.so\0", b"libvkshim.so\0"

# Addresses in this exact Unity build. All stubs + strings live in verified zero alignment padding
# at 0xBF2720..0xBF3714 (4084 bytes). __android_log_print@plt and the existing "Unity" tag are the
# same ones libunity uses for its own SystemInfo messages.
BOOT_LOG_STUB = 0xBF2720
UNITY_TAG = 0x141785E
ANDROID_LOG_PRINT_PLT = 0x14B9E0
DEBUG_STRING_TO_FILE = 0xD17B84
UNITY_INIT_START, UNITY_INIT_END = 0x60CAB8, 0x60DF84
CREATE_DIR_LOG_ADDR = 0x4F8354

# CreateDirectoryRecursive / createSpecialDir / CreateDirectory / FilesDir addresses:
CDR_ENTRY_ADDR = 0x4FAE6C
CDR_ENTRY_ORIG = 0xD10183FF  # sub sp, sp, #0x60
CDR_RESUME_ADDR = 0x4FAE70   # stp x19, x30, [sp, #0x50]
IS_DIR_CREATED = 0x4F7760
CSD_NULL_ADDR = 0x606D04     # mov w19, wzr (null File or inner jobject)
CSD_EMPTY_ADDR = 0x606D30    # mov w19, wzr (empty path from File.getPath())
CSD_CDR_CALL = 0x606CF0      # bl CreateDirectoryRecursive
CSD_ENTRY_ADDR = 0x606C44    # createSpecialDir(File const&)
CSD_ENTRY_ORIG = 0xD10203FF  # sub sp, sp, #0x80
CSD_RESUME_ADDR = 0x606C48
CD_ISDIR_CALL = 0x4F82B8     # bl FileSystemEntry::IsDir (after Exists()==1)
CD_ISDIR_TARGET = 0x509020
FILESDIR_GSD_CALL = 0x600048 # bl getSpecialDir(externalFilesDir, filesDir)
GET_SPECIAL_DIR = 0x600DF8
GET_EXT_FILES_DIR_CALL = 0x600010  # bl Context::getExternalFilesDir(null)
GET_EXT_FILES_DIR = 0x12BC9C8
GET_FILES_DIR_CALL = 0x600038      # bl Context::getFilesDir()
GET_FILES_DIR = 0x12BCAC4
JNI_TLS_KEY_PAGE = 0x193F000
JNI_TLS_KEY_OFF = 0xB40            # pthread_key_t for Unity's JNI error struct {int code; char msg[256];}
PTHREAD_GETSPECIFIC_PLT = 0x14CE60
S_CONTEXT_PAGE = 0x18FF000
S_CONTEXT_OFF = 0xEC0              # s_Context (GlobalRef<jobject>*)
CTX_EXT_MID_PAGE = 0x193C000
CTX_EXT_MID_OFF = 0x858            # cached jmethodID for getExternalFilesDir
CTX_INT_MID_OFF = 0x868            # cached jmethodID for getFilesDir
MOV_W19_WZR = 0x2A1F03F3

# Layout inside verified zero padding (0xBF2720..0xBF3714)
STUB_POOL = 0xBF2800


def branch(opcode: int, source: int, target: int) -> int:
    delta = target - source
    if delta % 4 or not -(1 << 27) <= delta < (1 << 27):
        raise SystemExit(f"branch out of range: {source:#x} -> {target:#x}")
    return opcode | ((delta >> 2) & 0x03FFFFFF)


def adrp(rd: int, source: int, target: int) -> int:
    pages = ((target & ~0xFFF) - (source & ~0xFFF)) >> 12
    if not -(1 << 20) <= pages < (1 << 20):
        raise SystemExit("ADRP target out of range")
    return 0x90000000 | ((pages & 3) << 29) | (((pages >> 2) & 0x7FFFF) << 5) | rd


def add_imm(rd: int, rn: int, imm12: int) -> int:
    if not 0 <= imm12 < 0x1000:
        raise SystemExit(f"imm12 out of range: {imm12:#x}")
    return 0x91000000 | (imm12 << 10) | (rn << 5) | rd


def adr_load(rd: int, pc: int, target: int) -> list:
    return [adrp(rd, pc, target), add_imm(rd, rd, target & 0xFFF)]


def mov_reg(rd: int, rm: int) -> int:
    return 0xAA0003E0 | (rm << 16) | rd


def mov_w_imm(rd: int, imm16: int) -> int:
    return 0x52800000 | (imm16 << 5) | rd


def boot_log_stub() -> list:
    """AArch64 adapter: DebugStringToFile(fmt, ...) -> __android_log_print(4, "Unity", fmt, ...).

    Saves x29/x30 across the PLT call (otherwise `ret` loops forever on the epilogue). All
    redirected startup calls in UnityInitApplication and CreateDirectory pass at most 3 format
    arguments (x0..x3), so shifting x0..x5 -> x2..x7 forwards every argument cleanly.
    """
    code = [
        0xA9BF7BFD,             # stp x29, x30, [sp, #-16]!
        mov_reg(7, 5), mov_reg(6, 4), mov_reg(5, 3), mov_reg(4, 2), mov_reg(3, 1), mov_reg(2, 0),
    ]
    pc = BOOT_LOG_STUB + len(code) * 4
    code += [
        adrp(1, pc, UNITY_TAG & ~0xFFF),  # adrp x1, <Unity tag page>
        add_imm(1, 1, UNITY_TAG & 0xFFF),
        mov_w_imm(0, 4),                  # ANDROID_LOG_INFO
        branch(0x94000000, pc + 12, ANDROID_LOG_PRINT_PLT),
        0xA8C17BFD,                       # ldp x29, x30, [sp], #16
        0xD65F03C0,                       # ret
    ]
    return code


def file_offset(d: bytes, va: int) -> int:
    ph = struct.unpack_from("<Q", d, 0x20)[0]
    n = struct.unpack_from("<H", d, 0x38)[0]
    for k in range(n):
        t, f, o, v, p, fs = struct.unpack_from("<IIQQQQ", d, ph + k * 56)
        if t == 1 and v <= va < v + fs and f & 1:
            return o + va - v
    raise SystemExit("address not in an executable segment")


class StubBuilder:
    """Packs AArch64 stubs and null-terminated format strings into zero padding."""

    def __init__(self, base_va: int, max_bytes: int):
        self.base_va = base_va
        self.max_bytes = max_bytes
        self.strings = {}
        self.chunks = []  # list of (va, bytes)
        self.cursor = base_va

    def align4(self):
        rem = self.cursor & 3
        if rem:
            pad = 4 - rem
            self.chunks.append((self.cursor, bytes(pad)))
            self.cursor += pad

    def add_str(self, s: str) -> int:
        if s in self.strings:
            return self.strings[s]
        raw = s.encode("ascii") + b"\0"
        va = self.cursor
        self.chunks.append((va, raw))
        self.cursor += len(raw)
        self.strings[s] = va
        return va

    def emit_code(self, fn) -> int:
        self.align4()
        va = self.cursor
        insns = fn(va)
        raw = struct.pack(f"<{len(insns)}I", *insns)
        self.chunks.append((va, raw))
        self.cursor += len(raw)
        return va

    def log_call(self, pc: int, fmt_va: int) -> list:
        """Emit adrp/add x0, fmt; bl BOOT_LOG_STUB (expects caller args in x1..x5)."""
        c = adr_load(0, pc, fmt_va)
        c.append(branch(0x94000000, pc + len(c) * 4, BOOT_LOG_STUB))
        return c

    def total_bytes(self) -> int:
        return self.cursor - self.base_va

    def apply(self, d: bytearray):
        if self.total_bytes() > self.max_bytes:
            raise SystemExit(f"stub pool overflow: {self.total_bytes()} > {self.max_bytes}")
        base_off = file_offset(d, self.base_va)
        if d[base_off:base_off + self.max_bytes] != bytes(self.max_bytes):
            raise SystemExit("stub pool padding is not empty in the analysed libunity")
        for va, raw in self.chunks:
            off = file_offset(d, va)
            d[off:off + len(raw)] = raw


def build_diag_and_fix_stubs(sb: StubBuilder) -> dict:
    s_csd_enter = sb.add_str("DIAG createSpecialDir enter fileObj=%p inner=%p")
    s_csd_null = sb.add_str("DIAG createSpecialDir FAILED: null java File/jobject")
    s_csd_empty = sb.add_str("DIAG createSpecialDir FAILED: empty path from File.getPath()")
    s_csd_cdr = sb.add_str("DIAG createSpecialDir CreateDirectoryRecursive('%.*s') -> %d")
    s_cd_isdir = sb.add_str("DIAG CreateDirectory Exists=1 IsDir('%s') -> %d")
    s_cdr_self = sb.add_str("FIX CreateDirectoryRecursive self-exists ok='%.*s'")
    s_gsd = sb.add_str("DIAG getSpecialDir(ext, int) -> '%.*s' (len=%zu)")
    # Keep total stub bytes small; add_str packs tightly.
    # Replace the first `cbz x9` check: use ldr x10, [x9] / ...? No, we already read ctx directly!
    s_jni_err = sb.add_str("DIAG %s ctx=%p mid=%p file=%p inner=%p")
    s_jni_tls = sb.add_str("DIAG %s tlsErr=%d msg='%s'")
    s_name_ext = sb.add_str("getExternalFilesDir")
    s_name_int = sb.add_str("getFilesDir")
    s_empty_msg = sb.add_str("")

    def emit_csd_enter(va: int) -> list:
        # At 0x606c44: x0 = java::io::File const& (non-clobbered across call via save)
        c = [
            0xA9BD7BFD,         # stp x29, x30, [sp, #-48]!
            0xA90107E0,         # stp x0, x1, [sp, #16]
            0xA9020FE2,         # stp x2, x3, [sp, #32]
            0xD2800001,         # mov x1, #0
            0xD2800002,         # mov x2, #0
            0xB4000080,         # cbz x0, +16
            0xF9400001,         # ldr x1, [x0] (fileObj ptr)
            0xB4000041,         # cbz x1, +8
            0xF9400022,         # ldr x2, [x1] (inner jobject)
        ]
        c += sb.log_call(va + len(c) * 4, s_csd_enter)
        c += [
            0xA9420FE2,         # ldp x2, x3, [sp, #32]
            0xA94107E0,         # ldp x0, x1, [sp, #16]
            0xA8C37BFD,         # ldp x29, x30, [sp], #48
            CSD_ENTRY_ORIG,     # sub sp, sp, #0x80
            branch(0x14000000, va + (len(c) + 4) * 4, CSD_RESUME_ADDR),
        ]
        return c

    def emit_csd_null(va: int) -> list:
        c = [0xA9BF7BFD]  # stp x29, x30, [sp, #-16]!
        c += sb.log_call(va + len(c) * 4, s_csd_null)
        c += [
            0xA8C17BFD,   # ldp x29, x30, [sp], #16
            MOV_W19_WZR,  # mov w19, wzr
            branch(0x14000000, va + (len(c) + 2) * 4, CSD_NULL_ADDR + 4),
        ]
        return c

    def emit_csd_empty(va: int) -> list:
        c = [0xA9BF7BFD]  # stp x29, x30, [sp, #-16]!
        c += sb.log_call(va + len(c) * 4, s_csd_empty)
        c += [
            0xA8C17BFD,   # ldp x29, x30, [sp], #16
            MOV_W19_WZR,  # mov w19, wzr
            branch(0x14000000, va + (len(c) + 2) * 4, CSD_EMPTY_ADDR + 4),
        ]
        return c

    def emit_csd_cdr(va: int) -> list:
        # At 0x606cf0: x0 = sp, [sp] = (ptr, len). Call CreateDirectoryRecursive, log (len, ptr, ret), return w0.
        c = [
            0xA9BD7BFD,         # stp x29, x30, [sp, #-48]!
            0xA9402809,         # ldp x9, x10, [x0] (ptr, len)
            0xA9012BE9,         # stp x9, x10, [sp, #16]
            branch(0x94000000, va + 12, CDR_ENTRY_ADDR),
            0xF90013E0,         # str x0, [sp, #32] (save ret)
            0xA94107E2,         # ldp x2, x1, [sp, #16] (x2=ptr, x1=len for %.*s)
            0x2A0003E3,         # mov w3, w0 (ret)
        ]
        c += sb.log_call(va + len(c) * 4, s_csd_cdr)
        c += [
            0xF94013E0,         # ldr x0, [sp, #32]
            0xA8C37BFD,         # ldp x29, x30, [sp], #48
            0xD65F03C0,         # ret
        ]
        return c

    def emit_cd_isdir(va: int) -> list:
        # At 0x4f82b8: x0 = &FileSystemEntry (path starts at offset 0 of FileSystemEntry)
        c = [
            0xA9BE7BFD,         # stp x29, x30, [sp, #-32]!
            0xF9000BE0,         # str x0, [sp, #16] (path ptr)
            branch(0x94000000, va + 8, CD_ISDIR_TARGET),
            0xF9000FE0,         # str x0, [sp, #24] (save ret)
            0xF9400BE1,         # ldr x1, [sp, #16] (path)
            0x2A0003E2,         # mov w2, w0 (isDir)
        ]
        c += sb.log_call(va + len(c) * 4, s_cd_isdir)
        c += [
            0xF9400FE0,         # ldr x0, [sp, #24]
            0xA8C27BFD,         # ldp x29, x30, [sp], #32
            0xD65F03C0,         # ret
        ]
        return c

    def emit_cdr_fix(va: int) -> list:
        # At 0x4fae6c: x0 = core::basic_string_ref<char> const* ({const char* ptr, size_t len}).
        # If len != 0 and IsDirectoryCreated(*x0) returns true, log once and return 1 immediately
        # without recursing into restricted Android parent dirs (/data/user/0, .../Android/data).
        c = [
            0xA9BD7BFD,         # stp x29, x30, [sp, #-48]!
            0xF9000BE0,         # str x0, [sp, #16] (save x0)
            0xF9400408,         # ldr x8, [x0, #8] (len)
            0xB4000008,         # cbz x8, -> fallback (patched below)
            0x3DC00000,         # ldr q0, [x0]
            0x3D800BE0,         # str q0, [sp, #32]
            0x910083E0,         # add x0, sp, #32
            branch(0x94000000, va + 28, IS_DIR_CREATED),
            0x36000000,         # tbz w0, #0, -> fallback (patched below)
            0xF9400BE8,         # ldr x8, [sp, #16]
            0xA9400502,         # ldp x2, x1, [x8] (x2=ptr, x1=len for %.*s)
        ]
        cbz_idx, tbz_idx = 3, 8
        c += sb.log_call(va + len(c) * 4, s_cdr_self)
        c += [
            0x52800020,         # mov w0, #1
            0xA8C37BFD,         # ldp x29, x30, [sp], #48
            0xD65F03C0,         # ret
        ]
        fallback_idx = len(c)
        c += [
            0xF9400BE0,         # ldr x0, [sp, #16]
            0xA8C37BFD,         # ldp x29, x30, [sp], #48
            CDR_ENTRY_ORIG,     # sub sp, sp, #0x60
            branch(0x14000000, va + (fallback_idx + 3) * 4, CDR_RESUME_ADDR),
        ]
        c[cbz_idx] = 0xB4000008 | (((fallback_idx - cbz_idx) & 0x7FFFF) << 5)
        c[tbz_idx] = 0x36000000 | (((fallback_idx - tbz_idx) & 0x3FFF) << 5)
        return c

    def emit_gsd_wrap(va: int) -> list:
        # At 0x600048: getSpecialDir(x0=ext, x1=int, x8=out core::basic_string*).
        # core::basic_string layout (32 bytes+):
        #   [x8+0]    = heap ptr (when inline flag [x8+0x20] == 0), else inline buf at x8
        #   [x8+0x10] = heap len, else inline unused = [x8+0x18] (len = 24 - [x8+0x18])
        #   [x8+0x20] = 1 if inline, 0 if heap
        c = [
            0xA9BE7BFD,         # stp x29, x30, [sp, #-32]!
            0xF9000BE8,         # str x8, [sp, #16] (save out string ptr)
            branch(0x94000000, va + 8, GET_SPECIAL_DIR),
            0xF9400BE8,         # ldr x8, [sp, #16]
            0x39408109,         # ldrb w9, [x8, #0x20] (isInline)
            0xF940010A,         # ldr x10, [x8, #0x0] (heap ptr)
            0x7100053F,         # cmp w9, #1
            0x9A8A0102,         # csel x2, x8, x10, eq (ptr for %.*s)
            0x3940610B,         # ldrb w11, [x8, #0x18] (inline unused)
            0xF940090C,         # ldr x12, [x8, #0x10] (heap len)
            0x5280030D,         # mov w13, #24
            0xCB0B01AB,         # sub x11, x13, x11
            0x7100053F,         # cmp w9, #1
            0x9A8C0163,         # csel x3, x11, x12, eq (len for %zu)
            0x2A0303E1,         # mov w1, w3 (len for %.*s)
        ]
        c += sb.log_call(va + len(c) * 4, s_gsd)
        c += [
            0xA8C27BFD,         # ldp x29, x30, [sp], #32
            0xD65F03C0,         # ret
        ]
        return c

    # At 0x600010 / 0x600038, x0 = s_Context (*0x18ffec0) and x8 = out File*.
    # Check that [x0] / [x8] don't rely on x0 after the call.
    def emit_jni_dir_wrap(va: int, target_va: int, name_va: int, mid_off: int) -> list:
        # Wraps Context::getExternalFilesDir(x0=ctx, x1=null, x8=out) or Context::getFilesDir(x0=ctx, x8=out).
        # Calls the real method, then emits TWO log lines (so every call fits in BOOT_LOG_STUB's x0..x5 -> x2..x7):
        #   1) "DIAG %s ctx=%p mid=%p file=%p inner=%p"
        #   2) "DIAG %s tlsErr=%d msg='%s'"
        # Note: allocate 32 bytes (sp+16 = saved Context*, sp+24 = saved out File*).
        c = [
            0xA9BE7BFD,  # stp x29, x30, [sp, #-32]!
            0xA90123E0,  # stp x0, x8, [sp, #16]  (save Context*, out File*)
            branch(0x94000000, va + 8, target_va),
        ]
        # Arg 1: %s name
        c += adr_load(1, va + len(c) * 4, name_va)
        c += [
            # Arg 2: ctx jobject (deref GlobalRefWrapper -> ref -> jobject)
            0xF9400BE9,  # ldr x9, [sp, #16]
            0xD2800002,  # mov x2, #0
            0xB4000089,  # cbz x9, +16
            0xF9400129,  # ldr x9, [x9]
            0xB4000049,  # cbz x9, +8
            0xF9400122,  # ldr x2, [x9]
        ]
        # Arg 3: cached jmethodID
        c += adr_load(9, va + len(c) * 4, CTX_EXT_MID_PAGE + mid_off)
        c += [
            0xF9400123,  # ldr x3, [x9]
            # Arg 4 & 5: returned File* wrapper and inner jobject
            0xF9400FE9,  # ldr x9, [sp, #24]
            0xD2800004,  # mov x4, #0
            0xD2800005,  # mov x5, #0
            0xB4000089,  # cbz x9, +16
            0xF9400124,  # ldr x4, [x9]
            0xB4000044,  # cbz x4, +8
            0xF9400085,  # ldr x5, [x4]
        ]
        c += sb.log_call(va + len(c) * 4, s_jni_err)
        # Second line: read Unity's JNI TLS error slot (pthread_key at 0x193fb40)
        c += adr_load(9, va + len(c) * 4, JNI_TLS_KEY_PAGE + JNI_TLS_KEY_OFF)
        c += [
            0xB9400120,  # ldr w0, [x9]
            branch(0x94000000, va + (len(c) + 1) * 4, PTHREAD_GETSPECIFIC_PLT),
            0xAA0003E9,  # mov x9, x0
        ]
        c += adr_load(1, va + len(c) * 4, name_va)
        c += [0x2A1F03E2]  # mov w2, wzr
        c += adr_load(3, va + len(c) * 4, s_empty_msg)
        c += [
            0xB4000069,  # cbz x9, +12
            0xB9400122,  # ldr w2, [x9]
            0x91001123,  # add x3, x9, #4
        ]
        c += sb.log_call(va + len(c) * 4, s_jni_tls)
        c += [
            0xA8C27BFD,  # ldp x29, x30, [sp], #32
            0xD65F03C0,  # ret
        ]
        return c

    return {
        "csd_enter": sb.emit_code(emit_csd_enter),
        "csd_null": sb.emit_code(emit_csd_null),
        "csd_empty": sb.emit_code(emit_csd_empty),
        "csd_cdr": sb.emit_code(emit_csd_cdr),
        "cd_isdir": sb.emit_code(emit_cd_isdir),
        "cdr_fix": sb.emit_code(emit_cdr_fix),
        "gsd_wrap": sb.emit_code(emit_gsd_wrap),
        "ext_wrap": sb.emit_code(lambda va: emit_jni_dir_wrap(va, GET_EXT_FILES_DIR, s_name_ext, CTX_EXT_MID_OFF)),
        "int_wrap": sb.emit_code(lambda va: emit_jni_dir_wrap(va, GET_FILES_DIR, s_name_int, CTX_INT_MID_OFF)),
    }


def main():
    src, dst = sys.argv[1], sys.argv[2]
    d = bytearray(open(src, "rb").read())
    if ORIG_SHA256 and hashlib.sha256(d).hexdigest() != ORIG_SHA256:
        raise SystemExit("not the analysed libunity (SHA-256 differs)")
    a, b = file_offset(d, CMP_ADDR), file_offset(d, BNE_ADDR)
    cur_a, cur_b = struct.unpack_from("<I", d, a)[0], struct.unpack_from("<I", d, b)[0]
    if cur_a != CMP_W1_13 or (cur_b & 0xFF00001F) != 0x54000001:
        raise SystemExit(f"unexpected bytes: {cur_a:#x} {cur_b:#x} - not the analysed libunity")
    struct.pack_into("<I", d, a, MOV_W1_13)
    struct.pack_into("<I", d, b, NOP)
    if d.count(VULKAN) != 1:
        raise SystemExit(f"expected one {VULKAN!r} in libunity, found {d.count(VULKAN)}")
    v = d.find(VULKAN)
    d[v:v + len(SHIM)] = SHIM

    # Make Unity's existing early-boot messages visible. Verify both the untouched padding and every
    # original call instruction before changing anything; a different Unity build must fail closed.
    stub = boot_log_stub()
    stub_off = file_offset(d, BOOT_LOG_STUB)
    if d[stub_off:stub_off + len(stub) * 4] != bytes(len(stub) * 4):
        raise SystemExit("boot-log padding is not empty in the analysed libunity")
    call_count = 0
    for va in range(UNITY_INIT_START, UNITY_INIT_END, 4):
        off = file_offset(d, va)
        if struct.unpack_from("<I", d, off)[0] == branch(0x94000000, va, DEBUG_STRING_TO_FILE):
            struct.pack_into("<I", d, off, branch(0x94000000, va, BOOT_LOG_STUB))
            call_count += 1
    if call_count != 12:
        raise SystemExit(f"unexpected UnityInitApplication layout: expected 12 debug calls, got {call_count}")
    cd_off = file_offset(d, CREATE_DIR_LOG_ADDR)
    if struct.unpack_from("<I", d, cd_off)[0] != branch(0x94000000, CREATE_DIR_LOG_ADDR, DEBUG_STRING_TO_FILE):
        raise SystemExit("unexpected CreateDirectory log call instruction in the analysed libunity")
    struct.pack_into("<I", d, cd_off, branch(0x94000000, CREATE_DIR_LOG_ADDR, BOOT_LOG_STUB))
    call_count += 1
    for i, insn in enumerate(stub):
        struct.pack_into("<I", d, stub_off + i * 4, insn)

    # Verify every patch target before writing fix + diagnostic stubs.
    def expect_insn(va: int, expected: int, label: str):
        got = struct.unpack_from("<I", d, file_offset(d, va))[0]
        if got != expected:
            raise SystemExit(f"unexpected {label} at {va:#x}: got {got:#010x}, expected {expected:#010x}")

    expect_insn(CSD_ENTRY_ADDR, CSD_ENTRY_ORIG, "createSpecialDir entry")
    expect_insn(CSD_NULL_ADDR, MOV_W19_WZR, "createSpecialDir null")
    expect_insn(CSD_EMPTY_ADDR, MOV_W19_WZR, "createSpecialDir empty")
    expect_insn(CSD_CDR_CALL, branch(0x94000000, CSD_CDR_CALL, CDR_ENTRY_ADDR), "createSpecialDir->CDR")
    expect_insn(CD_ISDIR_CALL, branch(0x94000000, CD_ISDIR_CALL, CD_ISDIR_TARGET), "CreateDirectory->IsDir")
    expect_insn(CDR_ENTRY_ADDR, CDR_ENTRY_ORIG, "CreateDirectoryRecursive entry")
    expect_insn(FILESDIR_GSD_CALL, branch(0x94000000, FILESDIR_GSD_CALL, GET_SPECIAL_DIR), "FilesDir->getSpecialDir")
    expect_insn(GET_EXT_FILES_DIR_CALL, branch(0x94000000, GET_EXT_FILES_DIR_CALL, GET_EXT_FILES_DIR), "FilesDir->getExternalFilesDir")
    expect_insn(GET_FILES_DIR_CALL, branch(0x94000000, GET_FILES_DIR_CALL, GET_FILES_DIR), "FilesDir->getFilesDir")

    sb = StubBuilder(STUB_POOL, 0xBF3714 - STUB_POOL)
    stubs = build_diag_and_fix_stubs(sb)
    sb.apply(d)

    struct.pack_into("<I", d, file_offset(d, CSD_ENTRY_ADDR), branch(0x14000000, CSD_ENTRY_ADDR, stubs["csd_enter"]))
    struct.pack_into("<I", d, file_offset(d, CSD_NULL_ADDR), branch(0x14000000, CSD_NULL_ADDR, stubs["csd_null"]))
    struct.pack_into("<I", d, file_offset(d, CSD_EMPTY_ADDR), branch(0x14000000, CSD_EMPTY_ADDR, stubs["csd_empty"]))
    struct.pack_into("<I", d, file_offset(d, CSD_CDR_CALL), branch(0x94000000, CSD_CDR_CALL, stubs["csd_cdr"]))
    struct.pack_into("<I", d, file_offset(d, CD_ISDIR_CALL), branch(0x94000000, CD_ISDIR_CALL, stubs["cd_isdir"]))
    struct.pack_into("<I", d, file_offset(d, CDR_ENTRY_ADDR), branch(0x14000000, CDR_ENTRY_ADDR, stubs["cdr_fix"]))
    struct.pack_into("<I", d, file_offset(d, FILESDIR_GSD_CALL), branch(0x94000000, FILESDIR_GSD_CALL, stubs["gsd_wrap"]))
    struct.pack_into("<I", d, file_offset(d, GET_EXT_FILES_DIR_CALL), branch(0x94000000, GET_EXT_FILES_DIR_CALL, stubs["ext_wrap"]))
    struct.pack_into("<I", d, file_offset(d, GET_FILES_DIR_CALL), branch(0x94000000, GET_FILES_DIR_CALL, stubs["int_wrap"]))

    open(dst, "wb").write(d)
    print(f"patched {dst} ({call_count} boot/dir log calls, {len(stubs)} diag/fix stubs, {sb.total_bytes()} bytes)")


if __name__ == "__main__":
    main()
