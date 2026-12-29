#!/usr/bin/env python3
"""Build the ElinDroid bionic Proton runtime: trimmed bionic imagefs + Proton 11.0-3 arm64ec
+ FEXCore 2612 + DXVK arm64ec 2.7.1-1 (gplasync) + wrapper-gamenative (AdrenoTools).

No proprietary game files or Vulkan drivers are bundled by default. Every input is verified
against its pinned SHA-256 by tools/build-runtime.sh.
"""

import argparse
import hashlib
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

# Trim unneeded media/SVG/doc/dev bloat from imagefs_bionic.txz (~873 MB raw).
# IMPORTANT: keep libvulkan*, libgnutls*, libnettle*, libhogweed*, TLS certs, fonts,
# X11/xcb, libandroid-shmem*, libandroid-sysvshm*, libasound*, alsa-lib, alsa confs,
# and libpulse* (tiny, kept so winepulse can load if ever enabled).
IMAGEFS_EXCLUDE = [re.compile(p) for p in (
    r"^opt/wine(/|$)",
    r"^usr/lib/librsvg-2\.so[^/]*$",
    r"^usr/bin/rsvg-convert$",
    r"(^|/)gstreamer-1\.0(/|$)",
    r"/libgst[^/]*$",
    r"^usr/lib/libaom\.so[^/]*$",
    r"^usr/bin/aom(enc|dec)$",
    r"^usr/lib/libSvtAv1[^/]*$",
    r"^usr/lib/libharfbuzz-subset\.so[^/]*$",
    r"^usr/lib/gdk-pixbuf-2\.0(/|$)",
    r"^usr/lib/libgdk_pixbuf[^/]*$",
    r"^usr/lib/libopenal\.so[^/]*$",
    r"^usr/share/openal(/|$)",
    r"^usr/lib/libav(codec|filter|format|device)[^/]*$",
    r"^usr/lib/libopenh264[^/]*$",
    r"^usr/lib/libx26[45][^/]*$",
    r"^usr/lib/librubberband[^/]*$",
    r"^usr/lib/mangohud(/|$)",
    r"^usr/share/vulkan/implicit_layer\.d/MangoHud[^/]*$",
    r"^usr/share/metainfo(/|$)",
    r"^usr/lib/libVkLayer_api_dump\.so$",
    r"^usr/lib/libVkLayer_MESA_overlay\.so$",
    r"^usr/share/vulkan/explicit_layer\.d(/|$)",
    r"^usr/share/(man|doc|info|locale|i18n|vala|zsh|fish|bash-completion|pkgconfig|gtk-doc)(/|$)",
    r"^usr/include(/|$)",
    r"^usr/lib/pkgconfig(/|$)",
    r"^usr/lib/cmake(/|$)",
    r"^usr/lib/tcl8\.6(/|$)",
    r"\.a$",
    r"\.la$",
    r"(^|/)\._",  # macOS AppleDouble entries
)]

# Trim unneeded static libs and macOS metadata from Proton WCP.
PROTON_EXCLUDE = [re.compile(p) for p in (
    r"^prefixPack\.txz$",
    r"^profile\.json$",
    r"\.a$",
    r"(^|/)\._",
)]


def sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for block in iter(lambda: f.read(1 << 20), b""):
            h.update(block)
    return h.hexdigest()


def open_tar(path):
    fh = open(path, "rb")
    if path.endswith(".tzst") or path.endswith(".wcp"):
        stream = zstandard.ZstdDecompressor(max_window_size=2 ** 31).stream_reader(fh)
    elif path.endswith(".txz") or path.endswith(".xz"):
        stream = lzma.open(fh)
    else:
        stream = fh
    return tarfile.open(fileobj=stream, mode="r|")


def norm(name):
    if name.startswith("./"):
        name = name[2:]
    return name.rstrip("/")


def safe_join(root, rel):
    dest = os.path.normpath(os.path.join(root, rel))
    if dest != root and not dest.startswith(root + os.sep):
        raise ValueError("path escapes staging dir: " + rel)
    return dest


def extract(path, root, select):
    written = {}
    count = 0
    with open_tar(path) as tar:
        for m in tar:
            raw_name = norm(m.name)
            if not raw_name or os.path.basename(raw_name).startswith("._"):
                continue
            rel = select(raw_name)
            if not rel:
                continue
            dest = safe_join(root, rel)
            if m.isdir():
                os.makedirs(dest, exist_ok=True)
                continue
            os.makedirs(os.path.dirname(dest), exist_ok=True)
            if os.path.lexists(dest):
                if os.path.isdir(dest) and not os.path.islink(dest):
                    shutil.rmtree(dest)
                else:
                    os.remove(dest)
            if m.issym():
                os.symlink(m.linkname, dest)
            elif m.islnk():
                target = written.get(norm(m.linkname))
                if target is None:
                    continue
                shutil.copyfile(target, dest)
                os.chmod(dest, m.mode & 0o777)
            elif m.isfile():
                with tar.extractfile(m) as src, open(dest, "wb") as out:
                    shutil.copyfileobj(src, out, 1 << 20)
                os.chmod(dest, m.mode & 0o777)
                written[raw_name] = dest
            else:
                continue
            count += 1
    return count


def extract_single(path, member_name, dest):
    with open_tar(path) as tar:
        for m in tar:
            if norm(m.name) == member_name and m.isfile():
                os.makedirs(os.path.dirname(dest), exist_ok=True)
                with tar.extractfile(m) as src, open(dest, "wb") as out:
                    shutil.copyfileobj(src, out, 1 << 20)
                return True
    return False


def rewrite_package(root):
    """Replace embedded com.winlator package strings (same length: 12 bytes) with at.elindroid."""
    changed = []
    for dirpath, _, filenames in os.walk(root):
        for name in filenames:
            path = os.path.join(dirpath, name)
            if os.path.islink(path):
                continue
            # Skip huge PE DLLs inside Wine windows dirs to keep builds fast; they don't reference com.winlator.
            if "/lib/wine/" in path and path.endswith((".dll", ".exe", ".drv", ".cpl", ".ocx", ".sys", ".nls")):
                continue
            with open(path, "rb") as f:
                data = f.read()
            if PACKAGE_OLD not in data:
                continue
            updated = data.replace(PACKAGE_OLD, PACKAGE_NEW)
            st = os.stat(path)
            with open(path, "wb") as f:
                f.write(updated)
            os.chmod(path, stat.S_IMODE(st.st_mode))
            changed.append(os.path.relpath(path, root))
    return changed


def verify_needed(root, rel_paths):
    readelf = shutil.which("llvm-readelf") or shutil.which("readelf")
    if not readelf:
        print("note: readelf not found; skipping ELF NEEDED check")
        return
    for rel in rel_paths:
        p = os.path.join(root, rel)
        if not os.path.isfile(p):
            print("ELF check missing:", rel)
            continue
        try:
            out = subprocess.check_output([readelf, "-d", p], text=True, stderr=subprocess.DEVNULL)
            deps = [l.split("[", 1)[1].rstrip("]") for l in out.splitlines() if "(NEEDED)" in l]
            rpath = [l.strip() for l in out.splitlines() if "RPATH" in l or "RUNPATH" in l]
            print("ELF %s: NEEDED=%s %s" % (rel, deps, rpath))
        except Exception as e:
            print("ELF check failed for %s: %s" % (rel, e))


def install_turnip(args, root):
    """Optional: bake a user-supplied AdrenoTools Turnip zip into driver/current/."""
    work = os.path.join(root, "driver/current")
    shutil.rmtree(work, ignore_errors=True)
    os.makedirs(work, exist_ok=True)
    with zipfile.ZipFile(args.turnip_zip) as z:
        names = z.namelist()
        if "meta.json" not in names:
            sys.exit("turnip package has no meta.json (not an AdrenoTools package)")
        meta = json.loads(z.read("meta.json").decode("utf-8"))
        lib_in_zip = meta.get("libraryName", "libvulkan_freedreno.so")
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
    os.chmod(src, 0o755)
    info = {"name": meta.get("name"), "author": meta.get("author"),
            "driverVersion": meta.get("driverVersion"), "libraryName": lib_in_zip}
    print("turnip baked (%s): %s" % (info["driverVersion"] or "?", lib_in_zip))
    return info


def pack_tar_xz(root, out_path):
    """Pack root into a .txz archive. Uses multi-threaded xz CLI when available."""
    files = dirs = links = raw = 0
    for dirpath, dirnames, filenames in os.walk(root):
        dirs += len(dirnames)
        for name in filenames:
            p = os.path.join(dirpath, name)
            if os.path.islink(p):
                links += 1
            else:
                files += 1
                raw += os.path.getsize(p)

    xz_bin = shutil.which("xz")
    tar_tmp = out_path + ".tar"
    if os.path.exists(out_path):
        os.remove(out_path)
    if os.path.exists(tar_tmp):
        os.remove(tar_tmp)

    def reset_meta(info):
        info.uid = 0
        info.gid = 0
        info.uname = "root"
        info.gname = "root"
        if info.isfile():
            info.mode = 0o755 if (info.mode & 0o111) else 0o644
        elif info.isdir():
            info.mode = 0o755
        return info

    if xz_bin:
        tar_proc = subprocess.Popen(["tar", "--numeric-owner", "--owner=0", "--group=0",
                                     "--sort=name", "-C", root, "-cf", "-", "."],
                                    stdout=subprocess.PIPE)
        with open(out_path, "wb") as out_f:
            xz_proc = subprocess.Popen([xz_bin, "-T0", "-6", "-c"],
                                       stdin=tar_proc.stdout, stdout=out_f)
            tar_proc.stdout.close()
            xz_rc = xz_proc.wait()
            tar_rc = tar_proc.wait()
        if tar_rc != 0 or xz_rc != 0:
            sys.exit("pack failed (tar=%d, xz=%d)" % (tar_rc, xz_rc))
    else:
        with lzma.open(out_path, "wb", preset=6) as comp:
            with tarfile.open(fileobj=comp, mode="w|") as tar:
                tar.add(root, arcname=".", filter=reset_meta)

    comp_size = os.path.getsize(out_path)
    return files, dirs, links, raw, comp_size


def main():
    global PACKAGE_NEW
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--imagefs", required=True)
    ap.add_argument("--proton", required=True)
    ap.add_argument("--fex", required=True)
    ap.add_argument("--dxvk", required=True)
    ap.add_argument("--dxvk-sarek", help="optional DXVK Sarek 1.x arm64ec WCP for A/B testing")
    ap.add_argument("--wrapper", required=True)
    ap.add_argument("--gnaudio", help="optional gamenative-audio-guest.tzst (direct AAudio ALSA plugin)")
    ap.add_argument("--turnip-zip", help="optional AdrenoTools Turnip zip to bake in")
    ap.add_argument("--out", required=True)
    ap.add_argument("--version", default="3")
    ap.add_argument("--work", default=os.path.expanduser("~/.cache/elindroid/runtime-build"))
    ap.add_argument("--package", default=PACKAGE_NEW.decode())
    ap.add_argument("--keep-staging", action="store_true")
    args = ap.parse_args()

    PACKAGE_NEW = args.package.encode()
    if len(PACKAGE_NEW) != len(PACKAGE_OLD):
        sys.exit("--package must be %d chars like com.winlator: %s" % (len(PACKAGE_OLD), args.package))

    inputs = {
        "imagefs": args.imagefs,
        "proton": args.proton,
        "fex": args.fex,
        "dxvk": args.dxvk,
        "wrapper": args.wrapper,
    }
    if args.dxvk_sarek:
        inputs["dxvk_sarek"] = args.dxvk_sarek
    if args.gnaudio:
        inputs["gnaudio"] = args.gnaudio
    if args.turnip_zip:
        inputs["turnip_zip"] = args.turnip_zip
    for k, p in inputs.items():
        if not os.path.isfile(p):
            sys.exit("missing input %s: %s" % (k, p))

    root = os.path.join(args.work, "rootfs")
    shutil.rmtree(root, ignore_errors=True)
    os.makedirs(root)
    t0 = time.time()

    # 1. Base bionic rootfs (trimmed).
    n = extract(inputs["imagefs"], root,
                lambda p: None if any(r.search(p) for r in IMAGEFS_EXCLUDE) else p)
    print("imagefs_bionic: %d entries" % n)

    # 2. Overlay bionic Vulkan wrapper + AdrenoTools hooks (skip ._ macOS entries).
    n = extract(inputs["wrapper"], root,
                lambda p: p if p.startswith("usr/") else None)
    print("wrapper-gamenative: %d entries" % n)

    # 3. Proton-Wine 11.0-3 arm64ec under opt/wine/.
    n = extract(inputs["proton"], root,
                lambda p: None if any(r.search(p) for r in PROTON_EXCLUDE) else "opt/wine/" + p)
    print("proton-wine 11.0-3 arm64ec: %d entries" % n)

    # Unpack Proton's bundled prefixPack directly into home/xuser/.wine/ (stripping .wine/
    # and macOS ._ entries) so the app ships a ready-to-use prefix with ZERO second unpack step!
    prefix_stage = os.path.join(root, "home/xuser/.wine")
    has_prefix_pack = False
    tmp_pp = os.path.join(args.work, "raw-prefixPack.txz")
    if extract_single(inputs["proton"], "prefixPack.txz", tmp_pp):
        shutil.rmtree(prefix_stage, ignore_errors=True)
        os.makedirs(prefix_stage, exist_ok=True)
        def pp_select(p):
            if p == ".wine":
                return None
            if p.startswith(".wine/"):
                p = p[len(".wine/"):]
            if not p or os.path.basename(p).startswith("._"):
                return None
            if p.startswith("dosdevices/"):
                return None
            return p
        pp_count = extract(tmp_pp, prefix_stage, pp_select)
        os.makedirs(os.path.join(prefix_stage, "dosdevices"), exist_ok=True)
        os.remove(tmp_pp)
        # Ensure prefix system.reg points font paths at this runtime instead of com.termux.
        sys_reg = os.path.join(prefix_stage, "system.reg")
        if os.path.isfile(sys_reg):
            reg_txt = open(sys_reg, "r", encoding="utf-8", errors="replace").read()
            reg_txt = reg_txt.replace(
                "Z:\\\\data\\\\data\\\\com.termux\\\\files\\\\home\\\\proton-10-arm64ec\\\\share\\\\wine\\\\fonts\\\\",
                "Z:\\\\opt\\\\wine\\\\share\\\\wine\\\\fonts\\\\",
            )
            with open(sys_reg, "w", encoding="utf-8") as rf:
                rf.write(reg_txt)
        # Pre-install FEXCore and DXVK DLLs right into the prefix during CI build.
        win_sys32 = os.path.join(prefix_stage, "drive_c/windows/system32")
        win_wow64 = os.path.join(prefix_stage, "drive_c/windows/syswow64")
        os.makedirs(win_sys32, exist_ok=True)
        os.makedirs(win_wow64, exist_ok=True)
        has_prefix_pack = os.path.isfile(sys_reg)
        print("prefix baked into home/xuser/.wine: %d entries (system.reg=%s)" % (pp_count, has_prefix_pack))
    else:
        print("prefixPack.txz: missing from Proton WCP")

    # 4. FEXCore arm64ec DLLs: copy to opt/elindroid/fex/, Proton's aarch64-windows/, AND prefix system32/.
    fex_keep = {
        "wine/aarch64-windows/libarm64ecfex.dll",
        "wine/aarch64-windows/libwow64fex.dll",
    }
    n = extract(inputs["fex"], root,
                lambda p: "opt/elindroid/fex/" + os.path.basename(p) if p in fex_keep else None)
    print("FEXCore: %d files" % n)
    wine_a64 = os.path.join(root, "opt/wine/lib/wine/aarch64-windows")
    os.makedirs(wine_a64, exist_ok=True)
    for dll in ("libarm64ecfex.dll", "libwow64fex.dll"):
        src = os.path.join(root, "opt/elindroid/fex", dll)
        if not os.path.isfile(src):
            sys.exit("FEXCore archive missing " + dll)
        shutil.copyfile(src, os.path.join(wine_a64, dll))
        if has_prefix_pack:
            shutil.copyfile(src, os.path.join(prefix_stage, "drive_c/windows/system32", dll))

    # 5. DXVK arm64ec DLLs (64-bit system32 + 32-bit syswow64).
    dxvk_keep = {
        "system32/d3d11.dll", "system32/dxgi.dll", "system32/d3d10core.dll",
        "system32/d3d9.dll", "system32/d3d8.dll",
        "syswow64/d3d11.dll", "syswow64/dxgi.dll", "syswow64/d3d10core.dll",
        "syswow64/d3d9.dll", "syswow64/d3d8.dll",
    }
    n = extract(inputs["dxvk"], root,
                lambda p: "opt/elindroid/dxvk/" + p if p in dxvk_keep else None)
    print("DXVK arm64ec: %d files" % n)
    if args.dxvk_sarek:
        ns = extract(inputs["dxvk_sarek"], root,
                     lambda p: "opt/elindroid/dxvk-sarek/" + p if p in dxvk_keep else None)
        print("DXVK Sarek 1.x arm64ec: %d files" % ns)
    if args.gnaudio:
        def gnaudio_select(p):
            if p == "alsa-lib/libasound_module_pcm_gamenative.so":
                return "usr/lib/alsa-lib/libasound_module_pcm_gamenative.so"
            if p == "gamenative.conf":
                return "usr/share/alsa/gamenative.conf"
            return None
        ng = extract(inputs["gnaudio"], root, gnaudio_select)
        print("gamenative-audio: %d files" % ng)
    if has_prefix_pack:
        for rel in dxvk_keep:
            src = os.path.join(root, "opt/elindroid/dxvk", rel)
            if os.path.isfile(src):
                dst = os.path.join(prefix_stage, "drive_c/windows", rel)
                os.makedirs(os.path.dirname(dst), exist_ok=True)
                shutil.copyfile(src, dst)

    # Symlink Proton's built-in Windows DLLs/EXEs into the pre-baked prefix so Wine can load
    # kernel32.dll, winedevice.exe, explorer.exe, etc. when .update-timestamp is disabled.
    # Relative symlinks keep the APK and extracted rootfs small while preserving FEX/DXVK copies.
    if has_prefix_pack:
        def link_wine_builtins(src_rel, dst_rel):
            src_dir = os.path.join(root, src_rel)
            dst_dir = os.path.join(root, dst_rel)
            os.makedirs(dst_dir, exist_ok=True)
            linked = 0
            if not os.path.isdir(src_dir):
                return 0
            for name in os.listdir(src_dir):
                if name.endswith((".a", ".def")) or name.startswith("._"):
                    continue
                src_path = os.path.join(src_dir, name)
                if not os.path.isfile(src_path):
                    continue
                dst_path = os.path.join(dst_dir, name)
                if os.path.lexists(dst_path):
                    continue
                target = os.path.relpath(src_path, dst_dir)
                os.symlink(target, dst_path)
                linked += 1
            return linked

        n64 = link_wine_builtins("opt/wine/lib/wine/aarch64-windows",
                                 "home/xuser/.wine/drive_c/windows/system32")
        n32 = link_wine_builtins("opt/wine/lib/wine/i386-windows",
                                 "home/xuser/.wine/drive_c/windows/syswow64")
        print("prefix builtins symlinked: system32=%d, syswow64=%d" % (n64, n32))

    # Check prefixPack fallback & ensure runtime also keeps a copy of .update-timestamp disabled.
    if has_prefix_pack:
        with open(os.path.join(prefix_stage, ".update-timestamp"), "w") as uf:
            uf.write("disable\n")

    # Sanity checks so CI catches broken layouts immediately.
    required = [
        "opt/wine/bin/wine",
        "opt/wine/bin/wineserver",
        "opt/wine/lib/wine/aarch64-unix/ntdll.so",
        "opt/wine/lib/wine/aarch64-unix/winex11.so",
        "opt/wine/lib/wine/aarch64-unix/winevulkan.so",
        "usr/lib/libvulkan.so.1",
        "usr/lib/libvulkan_wrapper.so",
        "usr/lib/libadrenotools.so",
        "usr/share/vulkan/icd.d/wrapper_icd.aarch64.json",
        "opt/elindroid/fex/libarm64ecfex.dll",
        "opt/elindroid/fex/libwow64fex.dll",
        "opt/elindroid/dxvk/system32/d3d11.dll",
        "opt/elindroid/dxvk/system32/dxgi.dll",
        "home/xuser/.wine/system.reg",
        "home/xuser/.wine/drive_c/windows/system32/libarm64ecfex.dll",
        "home/xuser/.wine/drive_c/windows/system32/d3d11.dll",
        "home/xuser/.wine/drive_c/windows/system32/kernel32.dll",
        "home/xuser/.wine/drive_c/windows/system32/kernelbase.dll",
        "home/xuser/.wine/drive_c/windows/system32/ntdll.dll",
        "home/xuser/.wine/drive_c/windows/system32/winedevice.exe",
        "home/xuser/.wine/drive_c/windows/system32/explorer.exe",
        "home/xuser/.wine/drive_c/windows/syswow64/kernel32.dll",
    ]
    missing = [r for r in required if not os.path.lexists(os.path.join(root, r))]
    if missing:
        sys.exit("missing required runtime files: " + ", ".join(missing))
    broken_links = [r for r in required if os.path.islink(os.path.join(root, r)) and not os.path.exists(os.path.join(root, r))]
    if broken_links:
        sys.exit("broken required symlinks: " + ", ".join(broken_links))

    for audio_drv in ("winealsa.so", "winepulse.so"):
        p = os.path.join(root, "opt/wine/lib/wine/aarch64-unix", audio_drv)
        print("audio driver %s: %s" % (audio_drv, "present" if os.path.isfile(p) else "missing"))
    for alsa_f in ("usr/lib/alsa-lib/libasound_module_pcm_android_aserver.so",
                   "usr/lib/alsa-lib/libasound_module_pcm_gamenative.so",
                   "usr/share/alsa/alsa.conf",
                   "usr/share/alsa/gamenative.conf",
                   "usr/etc/alsa/conf.d/android_aserver.conf",
                   "usr/etc/tls/cert.pem",
                   "usr/lib/libandroid-sysvshm.so",
                   "usr/lib/libandroid-shmem.so"):
        print("check %s: %s" % (alsa_f, "present" if os.path.lexists(os.path.join(root, alsa_f)) else "missing"))
    if args.dxvk_sarek:
        print("check opt/elindroid/dxvk-sarek/system32/d3d11.dll: %s" % (
            "present" if os.path.isfile(os.path.join(root, "opt/elindroid/dxvk-sarek/system32/d3d11.dll")) else "missing"))

    # Optional: inspect ELF NEEDED for key bionic libraries in CI log.
    verify_needed(root, [
        "usr/lib/libvulkan_wrapper.so",
        "usr/lib/libadrenotools.so",
        "usr/lib/libvulkan.so.1.4.315",
        "usr/lib/libandroid-sysvshm.so",
        "usr/lib/alsa-lib/libasound_module_pcm_android_aserver.so",
        "usr/lib/alsa-lib/libasound_module_pcm_gamenative.so",
        "opt/wine/lib/wine/aarch64-unix/ntdll.so",
        "opt/wine/lib/wine/aarch64-unix/winex11.so",
        "opt/wine/lib/wine/aarch64-unix/winevulkan.so",
        "opt/wine/lib/wine/aarch64-unix/winealsa.so",
    ])

    turnip = install_turnip(args, root) if args.turnip_zip else None

    for d in ("home/xuser", "tmp", "usr/tmp", "driver"):
        os.makedirs(os.path.join(root, d), exist_ok=True)
    # Replace absolute /data/data/com.winlator strings in configs/scripts/bionic RUNPATHs.
    changed = rewrite_package(root)
    print("package path rewritten in %d files" % len(changed))

    meta = os.path.join(root, ".elindroid")
    os.makedirs(meta, exist_ok=True)
    with open(os.path.join(meta, "runtime-version"), "w") as f:
        f.write(args.version + "\n")
    with open(os.path.join(meta, "sources.json"), "w") as f:
        json.dump({k: {"file": os.path.basename(v), "sha256": sha256(v)} for k, v in inputs.items()}, f, indent=2)
    if turnip is not None:
        with open(os.path.join(meta, "turnip.json"), "w") as f:
            json.dump(turnip, f, indent=2)

    files, dirs, links, raw, comp = pack_tar_xz(root, args.out)
    info_path = os.path.join(os.path.dirname(os.path.abspath(args.out)), "runtime-info.txt")
    with open(info_path, "w") as f:
        f.write("version=%s\nbytes=%d\nformat=xz\npackage=%s\nruntime=proton-11.0-3-arm64ec\n"
                % (args.version, raw, args.package))
    print("archive: %d files, %d dirs, %d symlinks, %.1f MB raw, %.1f MB xz -> %s (%.0f s)"
          % (files, dirs, links, raw / 1e6, comp / 1e6, args.out, time.time() - t0))
    if not args.keep_staging:
        shutil.rmtree(root)


if __name__ == "__main__":
    main()
