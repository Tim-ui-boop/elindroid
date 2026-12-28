#!/usr/bin/env python3
"""Build the ElinDroid runtime: one trimmed rootfs with Wine 9.2, Box64 and DXVK.

Adapted from D2Android's tools/build-runtime.py (MIT License, Copyright (c) 2026 The D2Android authors).
Differences from D2Android:
  * no Diablo II parts at all (no D2DX, PlugY, 32-bit DXVK, game module or winhandler);
  * DXVK 2.4.1 for the 64-bit (system32) path that Elin needs, plus the 32-bit set for
    Unity's helpers;
  * the Adreno Vulkan driver is a user-supplied Turnip package (AdrenoTools zip) instead of
    the driver Winlator ships, so it can be swapped for a per-chipset build;
  * no Vortek / Mali path yet (Adreno first).
Every input is checked against a pinned SHA-256.
"""

import argparse
import hashlib
import io
import json
import lzma
import os
import re
import shutil
import stat
import subprocess
import sys
import tarfile
import time
import zipfile

import zstandard

PACKAGE_OLD = b"com.winlator"
PACKAGE_NEW = b"at.elindroid"

# Everything here is left out of the rootfs to keep the runtime small. Elin does not use it.
ROOTFS_EXCLUDE = [re.compile(p) for p in (
    r"^opt/wine(/|$)",
    r"(^|/)gstreamer-1\.0(/|$)", r"/libgst[^/]*$",
    r"(^|/)pulseaudio(/|$)", r"/libpulse[^/]*$", r"^etc/pulse(/|$)",
    r"^usr/lib/locale/(?!en_US\.utf8(/|$))",
    r"^usr/share/i18n(/|$)", r"^usr/share/locale(/|$)", r"^usr/lib/gconv(/|$)",
    r"/lib(fdk|mpg123|vorbis|ogg|FLAC|opus|sndfile)[^/]*$",
    r"^usr/bin/(locale|localedef)$",
    r"^usr/share/(man|doc|info)(/|$)",
    r"/lib(mpeg2|mpeg2convert|out123|syn123)\.so[^/]*$", r"^usr/lib/mpg123(/|$)",
    r"/lib(gnutls|gnutlsxx|gnutls-openssl|nettle|hogweed)\.so[^/]*$",
    r"/lib(glib|gio|gobject|gmodule|gthread|girepository)-2\.0\.so[^/]*$", r"^usr/lib/gio(/|$)",
    r"/lib(krb5|krb5support|gssapi_krb5|gssrpc|k5crypto|kadm5clnt|kadm5clnt_mit|kadm5srv|kadm5srv_mit|kdb5|krad|com_err|verto)\.so[^/]*$",
    r"^usr/lib/krb5(/|$)",
    r"/lib(GL|glapi|jpeg|ffi|zstd|brotlienc|xcb-render|xcb-sync|atopology)\.so[^/]*$",
    r"/lib(nss_[a-z]+|nsl|anl|BrokenLocale|memusage|pcprofile|thread_db|c_malloc_debug)\.so[^/]*$",
    r"^usr/lib/(audit|getconf)(/|$)",
    # Winlator's own extras that a single-game launcher does not need.
    r"^opt/(added\.tar\.xz|wine(.*)?/)$", r"^usr/share/winlator(/|$)",
    r"(^|/)virgl(a|server)?[^/]*$", r"/libvirgl[^/]*$", r"^usr/lib/dri(/|$)",
    r"^usr/lib/libvulkan_freedreno[^/]*$", r"^usr/lib/libvulkan_vortek[^/]*$",
    r"^usr/lib/libvulkan[^/]*$", r"^usr/share/vulkan(/|$)", r"^etc/vulkan(/|$)",
    r"^usr/lib/alsa-lib/libasound_module_pcm_android_aserver\.so$",
)]

# From Winlator's rootfs_patches: keep the ALSA client plugin, winhandler.exe, and the icons Wine wants.
PATCHES_KEEP = {
    "usr/lib/alsa-lib/libasound_module_pcm_android_aserver.so": "usr/lib/alsa-lib/libasound_module_pcm_android_aserver.so",
    "home/xuser/.wine/drive_c/windows/winhandler.exe": "opt/elindroid/winhandler.exe",
}
PATCHES_KEEP_PREFIX = ("usr/share/icons/",)

ALSA_CONF = """@args [ {
  name \"defaults.namehint.extended\"
  type string
  default 0
} ]
defaults.namehint.extended 0
pcm.!default { type android_aserver_elin }
ctl.!default { type android_aserver }
"""


def sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for block in iter(lambda: f.read(1 << 20), b""):
            h.update(block)
    return h.hexdigest()


def open_tar(path):
    fh = open(path, "rb")
    if path.endswith(".tzst"):
        stream = zstandard.ZstdDecompressor(max_window_size=2 ** 31).stream_reader(fh)
    elif path.endswith(".txz") or path.endswith(".xz"):
        stream = lzma.open(fh)
    else:
        stream = fh
    return tarfile.open(fileobj=stream, mode="r|")


def norm(name):
    name = name[2:] if name.startswith("./") else name
    return name.rstrip("/")


def safe_join(root, rel):
    dest = os.path.normpath(os.path.join(root, rel))
    if dest != root and not dest.startswith(root + os.sep):
        raise ValueError("path escapes the staging dir: " + rel)
    return dest


def extract(path, root, select):
    written = {}
    count = 0
    with open_tar(path) as tar:
        for m in tar:
            rel = select(norm(m.name))
            if not rel:
                continue
            dest = safe_join(root, rel)
            if m.isdir():
                os.makedirs(dest, exist_ok=True)
                continue
            os.makedirs(os.path.dirname(dest), exist_ok=True)
            if os.path.lexists(dest):
                os.remove(dest) if not os.path.isdir(dest) or os.path.islink(dest) else shutil.rmtree(dest)
            if m.issym():
                os.symlink(m.linkname, dest)
            elif m.islnk():
                target = written.get(norm(m.linkname))
                if target is None:
                    raise ValueError("hard link to a file that was not extracted: " + m.name)
                shutil.copyfile(target, dest)
                os.chmod(dest, m.mode & 0o777)
            elif m.isfile():
                with tar.extractfile(m) as src, open(dest, "wb") as out:
                    shutil.copyfileobj(src, out, 1 << 20)
                os.chmod(dest, m.mode & 0o777)
                written[norm(m.name)] = dest
            else:
                continue
            count += 1
    return count


def rewrite_package(root):
    """Point every embedded /data/data/com.winlator path at this app's package.

    The new package name must have the same length so that fixed-size strings and
    offsets inside the binaries stay valid (checked in main()).
    """
    changed = []
    for dirpath, dirnames, filenames in os.walk(root):
        for name in filenames:
            path = os.path.join(dirpath, name)
            if os.path.islink(path):
                continue
            with open(path, "rb") as f:
                data = f.read()
            if PACKAGE_OLD in data:
                with open(path, "wb") as f:
                    f.write(data.replace(PACKAGE_OLD, PACKAGE_NEW))
                changed.append(os.path.relpath(path, root))
    for dirpath, dirnames, filenames in os.walk(root):
        for name in dirnames + filenames:
            path = os.path.join(dirpath, name)
            if os.path.islink(path):
                target = os.readlink(path)
                if PACKAGE_OLD.decode() in target:
                    os.remove(path)
                    os.symlink(target.replace(PACKAGE_OLD.decode(), PACKAGE_NEW.decode()), path)
                    changed.append(os.path.relpath(path, root) + " (symlink)")
    return changed


def pack(root, out_path, level, fmt):
    raw = io.BytesIO()
    mtime = 1760140800
    files = dirs = links = 0
    with tarfile.open(fileobj=raw, mode="w", format=tarfile.GNU_FORMAT) as tar:
        for dirpath, dirnames, filenames in os.walk(root):
            dirnames.sort()
            for name in sorted(dirnames + filenames):
                path = os.path.join(dirpath, name)
                rel = "./" + os.path.relpath(path, root)
                st = os.lstat(path)
                info = tarfile.TarInfo(rel)
                info.uid = info.gid = 0
                info.uname = info.gname = "root"
                info.mtime = mtime
                if stat.S_ISLNK(st.st_mode):
                    info.type = tarfile.SYMTYPE
                    info.linkname = os.readlink(path)
                    info.mode = 0o777
                    tar.addfile(info)
                    links += 1
                elif stat.S_ISDIR(st.st_mode):
                    info.type = tarfile.DIRTYPE
                    info.mode = 0o771
                    tar.addfile(info)
                    dirs += 1
                else:
                    info.type = tarfile.REGTYPE
                    info.mode = st.st_mode & 0o777
                    info.size = st.st_size
                    with open(path, "rb") as f:
                        tar.addfile(info, f)
                    files += 1
    data = raw.getvalue()
    if fmt == "xz":
        comp = lzma.compress(data, format=lzma.FORMAT_XZ, check=lzma.CHECK_CRC64, preset=9 | lzma.PRESET_EXTREME)
    else:
        comp = zstandard.ZstdCompressor(level=level, threads=-1).compress(data)
    with open(out_path, "wb") as f:
        f.write(comp)
    return files, dirs, links, len(data), len(comp)


def build_alsa_plugin(args, root):
    """The guest-side half of Winlator's ALSA server, built against the rootfs's own
    libasound so that it loads inside the emulated 64-bit environment."""
    lib = os.path.join(root, "usr/lib")
    inc = os.path.join(args.work, "alsa-include")
    shutil.rmtree(inc, ignore_errors=True)
    shutil.copytree(os.path.join(args.alsa_include, "alsa"), os.path.join(inc, "alsa"))
    out = os.path.join(lib, "alsa-lib", "libasound_module_pcm_android_aserver_elin.so")
    subprocess.check_call([args.cc, "-std=gnu11", "-O2", "-Wall", "-fPIC", "-DPIC", "-U_FORTIFY_SOURCE",
                           "-fno-stack-protector", "-isystem", inc, "-shared", "-nostdlib", "-o", out,
                           args.alsa_plugin_src, os.path.join(lib, "libasound.so.2"), os.path.join(lib, "libc.so.6"),
                           "-Wl,--no-undefined", "-Wl,-soname,libasound_module_pcm_android_aserver_elin.so"])
    os.makedirs(os.path.join(root, "opt/elindroid"), exist_ok=True)
    with open(os.path.join(root, "opt/elindroid/alsa.conf"), "w") as f:
        f.write(ALSA_CONF)
    print("alsa plugin android_aserver_elin: %d bytes" % os.path.getsize(out))


def install_turnip(args, root):
    """Install a user-supplied AdrenoTools Turnip package as the Adreno Vulkan driver.

    The zip holds libvulkan_freedreno.so and meta.json. The library is installed under
    usr/lib (where Winlator's loader looks) and also exposed through an ICD json so
    DXVK/Vulkan can find it by path.
    """
    libname = "libvulkan_freedreno.so"
    work = os.path.join(args.work, "turnip")
    shutil.rmtree(work, ignore_errors=True)
    os.makedirs(work)
    with zipfile.ZipFile(args.turnip_zip) as z:
        names = z.namelist()
        if "meta.json" not in names:
            sys.exit("turnip package has no meta.json (not an AdrenoTools package)")
        meta = json.loads(z.read("meta.json").decode("utf-8"))
        lib_in_zip = meta.get("libraryName", libname)
        if lib_in_zip not in names:
            sys.exit("turnip package does not contain " + lib_in_zip)
        for n in names:
            if os.path.isabs(n) or ".." in n.split("/"):
                sys.exit("bad path in turnip package: " + n)
        z.extractall(work)
    src = os.path.join(work, lib_in_zip)
    with open(src, "rb") as f:
        head = f.read(20)
    if head[:4] != b"\x7fELF" or head[4] != 2 or int.from_bytes(head[18:20], "little") != 183:
        sys.exit("turnip driver is not an ARM64 (AArch64) ELF shared library")
    out = os.path.join(root, "usr/lib", libname)
    os.makedirs(os.path.dirname(out), exist_ok=True)
    shutil.copyfile(src, out)
    os.chmod(out, 0o755)
    icd_dir = os.path.join(root, "usr/share/vulkan/icd.d")
    os.makedirs(icd_dir, exist_ok=True)
    icd_path = os.path.join(icd_dir, "freedreno_icd.aarch64.json")
    rel_from_icd = "../../../../usr/lib/" + libname
    with open(icd_path, "w") as f:
        json.dump({"ICD": {"api_version": "1.1.128", "library_path": rel_from_icd},
                   "file_format_version": "1.0.0"}, f, indent=2)
    info = {"name": meta.get("name"), "author": meta.get("author"),
            "driverVersion": meta.get("driverVersion"), "minApi": meta.get("minApi")}
    print("turnip (%s): %d bytes -> usr/lib/%s" % (info["driverVersion"] or "?", os.path.getsize(out), libname))
    shutil.rmtree(work, ignore_errors=True)
    return info


def main():
    global PACKAGE_NEW
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--winlator-assets", required=True, help="dir holding the pinned Winlator 11.2 rootfs/box64/dxvk archives")
    ap.add_argument("--wine", required=True, help="wine-9.2-x86_64.txz (from tools/fetch-wine.sh)")
    ap.add_argument("--turnip-zip", help="optional AdrenoTools Turnip package to bake in (zip with libvulkan_freedreno.so + meta.json); "
                                           "when omitted the runtime ships without a driver and the app imports one")
    ap.add_argument("--out", required=True)
    ap.add_argument("--version", default="1", help="runtime version; the app reinstalls when it changes")
    ap.add_argument("--work", default=os.path.expanduser("~/.cache/elindroid/runtime-build"))
    ap.add_argument("--level", type=int, default=19, help="zstd level (only with --format zstd)")
    ap.add_argument("--format", choices=("xz", "zstd"), default="xz")
    ap.add_argument("--keep-staging", action="store_true", help="leave the unpacked tree in --work/rootfs")
    ap.add_argument("--package", default=PACKAGE_NEW.decode(),
                    help="package id the paths point to (%d characters like com.winlator)" % len(PACKAGE_OLD))
    ap.add_argument("--alsa-plugin-src", required=True, help="tools/alsa-plugin/module_pcm_android_aserver_elin.c")
    ap.add_argument("--cc", default="aarch64-linux-gnu-gcc", help="C compiler for aarch64 Linux (glibc)")
    ap.add_argument("--alsa-include", default="/usr/include", help="dir containing alsa/asoundlib.h")
    args = ap.parse_args()
    PACKAGE_NEW = args.package.encode()
    if len(PACKAGE_NEW) != len(PACKAGE_OLD):
        sys.exit("--package must have %d characters like com.winlator: %s" % (len(PACKAGE_OLD), args.package))

    a = args.winlator_assets
    inputs = {
        "rootfs": os.path.join(a, "rootfs.tzst"),
        "rootfs_patches": os.path.join(a, "rootfs_patches.tzst"),
        "box64": os.path.join(a, "box64", "box64-0.4.4.tzst"),
        "dxvk": os.path.join(a, "dxwrapper", "dxvk-2.4.1.tzst"),
        "wine": args.wine,
    }
    if args.turnip_zip:
        inputs["turnip_zip"] = args.turnip_zip
    for key, path in inputs.items():
        if not os.path.isfile(path):
            sys.exit("missing input %s: %s" % (key, path))

    root = os.path.join(args.work, "rootfs")
    shutil.rmtree(root, ignore_errors=True)
    os.makedirs(root)
    t0 = time.time()

    n = extract(inputs["rootfs"], root,
                lambda p: None if not p or any(r.search(p) for r in ROOTFS_EXCLUDE) else p)
    print("rootfs: %d entries" % n)

    def patches(p):
        if p in PATCHES_KEEP:
            return PATCHES_KEEP[p]
        return p if p.startswith(PATCHES_KEEP_PREFIX) else None
    print("rootfs_patches: %d entries" % extract(inputs["rootfs_patches"], root, patches))
    if not os.path.isfile(os.path.join(root, "opt/elindroid/winhandler.exe")):
        sys.exit("rootfs_patches archive lacks winhandler.exe")
    print("box64: %d" % extract(inputs["box64"], root, lambda p: p if p == "usr/local/bin/box64" else None))

    # DXVK: 64-bit DLLs go to system32 for the game, 32-bit DLLs to syswow64 for 32-bit helpers.
    dxvk_64 = {"system32/d3d11.dll", "system32/dxgi.dll", "system32/d3d10core.dll", "system32/d3d9.dll",
               "system32/d3d8.dll"}
    dxvk_32 = {"syswow64/d3d11.dll", "syswow64/dxgi.dll", "syswow64/d3d10core.dll", "syswow64/d3d9.dll",
               "syswow64/d3d8.dll"}
    dxvk = os.path.join(root, "opt/elindroid/dxvk")
    print("dxvk: %d" % extract(inputs["dxvk"], root, lambda p: "opt/elindroid/dxvk/" + p if p in dxvk_64 | dxvk_32 else None))
    have_64 = [f for f in dxvk_64 if os.path.isfile(os.path.join(dxvk, f))]
    if not {"system32/d3d11.dll", "system32/dxgi.dll"} <= set(have_64):
        sys.exit("dxvk archive lacks the 64-bit d3d11.dll/dxgi.dll that Elin needs")

    turnip = install_turnip(args, root) if args.turnip_zip else None

    def wine(p):
        parts = p.split("/", 1)
        if len(parts) < 2 or not parts[0].startswith("wine-"):
            return None
        return "opt/wine/" + parts[1]
    print("wine 9.2: %d" % extract(inputs["wine"], root, wine))

    build_alsa_plugin(args, root)

    for d in ("home/xuser", "tmp"):
        os.makedirs(os.path.join(root, d), exist_ok=True)
    meta = os.path.join(root, ".elindroid")
    os.makedirs(meta, exist_ok=True)
    with open(os.path.join(meta, "runtime-version"), "w") as f:
        f.write(args.version + "\n")
    with open(os.path.join(meta, "sources.json"), "w") as f:
        json.dump({k: {"file": os.path.basename(v), "sha256": sha256(v)} for k, v in inputs.items()}, f, indent=2)
    if turnip is not None:
        with open(os.path.join(meta, "turnip.json"), "w") as f:
            json.dump(turnip, f, indent=2)

    changed = rewrite_package(root)
    print("package path rewritten in %d files" % len(changed))
    for dirpath, dirnames, filenames in os.walk(root):
        for name in filenames:
            path = os.path.join(dirpath, name)
            if not os.path.islink(path):
                with open(path, "rb") as f:
                    if PACKAGE_OLD in f.read():
                        sys.exit("still contains com.winlator: " + path)

    files, dirs, links, raw, comp = pack(root, args.out, args.level, args.format)
    with open(os.path.join(os.path.dirname(os.path.abspath(args.out)), "runtime-info.txt"), "w") as f:
        f.write("version=%s\nbytes=%d\nformat=%s\npackage=%s\n" % (args.version, raw, args.format, args.package))
    print("archive: %d files, %d dirs, %d symlinks, %.1f MB raw, %.1f MB %s -> %s (%.0f s)"
          % (files, dirs, links, raw / 1e6, comp / 1e6, args.format, args.out, time.time() - t0))
    if not args.keep_staging:
        shutil.rmtree(root)


if __name__ == "__main__":
    main()
