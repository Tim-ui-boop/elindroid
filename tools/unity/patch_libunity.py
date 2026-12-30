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
    resource-extraction and directory-creation failures. This does not create per-frame log spam.

The original bytes and the file's SHA-256 are verified first, so the script refuses any other libunity build.
usage: patch_libunity.py IN OUT
"""
import hashlib, struct, sys

# Variations/il2cpp/Release/Libs/arm64-v8a/libunity.so of UnitySetup-Android-Support-for-Editor-2021.3.45f2.pkg
ORIG_SHA256 = "dab8b8d67f215b8f8c83870a3ef4b118e5a0e0e2c225eb1f48e23ba9f1bc582c"
CMP_ADDR, BNE_ADDR = 0x5deab0, 0x5deab8
CMP_W1_13 = 0x7100343F   # cmp w1, #0xd
MOV_W1_13 = 0x528001A1   # mov w1, #0xd
NOP = 0xD503201F
VULKAN, SHIM = b"libvulkan.so\0", b"libvkshim.so\0"

# Addresses in this exact Unity build. The stub occupies zero alignment padding at the end of a
# text subsection, not a string or an instruction. __android_log_print@plt and the existing "Unity"
# tag are the same ones libunity uses for its own SystemInfo messages.
BOOT_LOG_STUB = 0xBF2720
UNITY_TAG = 0x141785E
ANDROID_LOG_PRINT_PLT = 0x14B9E0
DEBUG_STRING_TO_FILE = 0xD17B84
UNITY_INIT_START, UNITY_INIT_END = 0x60CAB8, 0x60DF84
# CreateDirectory(core::basic_string_ref<char>) failure log:
#   "CreateDirectory '%s' failed: %s (current dir: %s)"
CREATE_DIR_LOG_ADDR = 0x4F8354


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


def boot_log_stub() -> list:
    """AArch64 adapter: DebugStringToFile(fmt, ...) -> __android_log_print(4, "Unity", fmt, ...).

    Saves x29/x30 across the PLT call (otherwise `ret` loops forever on the epilogue). All 11
    redirected startup calls in UnityInitApplication pass at most 3 format arguments (x0..x3),
    so shifting x0..x5 -> x2..x7 forwards every argument without altering caller stack layout.
    """
    mov = lambda rd, rm: 0xAA0003E0 | (rm << 16) | rd
    code = [
        0xA9BF7BFD,             # stp x29, x30, [sp, #-16]!
        mov(7, 5), mov(6, 4), mov(5, 3), mov(4, 2), mov(3, 1), mov(2, 0),
    ]
    pc = BOOT_LOG_STUB + len(code) * 4
    code += [
        adrp(1, pc, UNITY_TAG & ~0xFFF),  # adrp x1, <Unity tag page>
        0x91217821,             # add x1, x1, #0x85e
        0x52800080,             # mov w0, #4 (ANDROID_LOG_INFO)
        branch(0x94000000, pc + 12, ANDROID_LOG_PRINT_PLT),
        0xA8C17BFD,             # ldp x29, x30, [sp], #16
        0xD65F03C0,             # ret
    ]
    return code


def file_offset(d: bytes, va: int) -> int:
    ph = struct.unpack_from("<Q", d, 0x20)[0]; n = struct.unpack_from("<H", d, 0x38)[0]
    for k in range(n):
        t, f, o, v, p, fs = struct.unpack_from("<IIQQQQ", d, ph + k * 56)
        if t == 1 and v <= va < v + fs and f & 1:
            return o + va - v
    raise SystemExit("address not in an executable segment")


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

    open(dst, "wb").write(d)
    print(f"patched {dst} ({call_count} boot/dir log calls)")


if __name__ == "__main__":
    main()
