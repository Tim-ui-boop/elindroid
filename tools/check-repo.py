#!/usr/bin/env python3
"""Repository hygiene checks for ElinDroid. Run from the repository root.
Fails on: Diablo-specific code in shipped sources, game files or driver binaries inside the
repository, missing resources referenced from Java/manifest, or missing manifest classes.
Comments and provenance markers are ignored; strings saying "no Diablo" are not leftovers.
"""
import glob
import os
import re
import sys

errors = []

# 1. No Diablo-specific code in shipped sources. Allowed: the LGPL provenance marker
#    "Modified by D2Android", and comments. The com.winlator.d2 package holds two tiny
#    helper shims, not Diablo code.
banned = re.compile(r"\b(D2DX|PlugY|Game\.exe|Diablo|Blizzard|d2dx|plugy|bncsutil|at\.d2android|d2andrpub)\b", re.I)
for path in glob.glob("winlator/app/src/**/*.*", recursive=True) + glob.glob("tools/**/*.*", recursive=True):
    if not os.path.isfile(path) or path.endswith((".pyc", ".jar", ".png", ".webp")) or os.path.basename(path).startswith("check-"):
        continue
    try:
        lines = open(path, encoding="utf-8", errors="ignore").read().splitlines()
    except OSError:
        continue
    in_block = False
    for n, line in enumerate(lines, 1):
        s = line.strip()
        if in_block:
            if "*/" in s: in_block = False
            continue
        if s.startswith("/*") and "*/" not in s:
            in_block = True
            continue
        if s.startswith(("//", "#", "*", "/*", "<!--")) or "Modified by D2Android" in line:
            continue
        if banned.search(line):
            errors.append(f"{path}:{n}: Diablo leftover: {s[:100]}")

# 2. No game files, driver binaries or keystores inside the repository.
for pattern in ("**/Elin.exe", "**/UnityPlayer.dll", "**/Elin_Data/**", "**/BepInEx/**", "**/MonoBleedingEdge/**",
                "**/resources.assets*", "driver/*.zip", "driver/*.so", "**/*.keystore", "**/*.jks"):
    for hit in glob.glob(pattern, recursive=True):
        errors.append(f"must not be committed: {hit}")

# 3. Every resource referenced from manifest and Java exists (resValue 'app_name' comes from Gradle).
res = "winlator/app/src/main/res"
defined = {"app_name"}
for path in glob.glob(res + "/**/*.xml", recursive=True):
    text = open(path, encoding="utf-8").read()
    defined |= set(re.findall(r'<(?:string|color|style|drawable|item)\s+name="([\w.]+)"', text))
    defined |= {os.path.splitext(os.path.basename(p))[0] for p in glob.glob(res + "/drawable*/*")}
    defined |= {os.path.splitext(os.path.basename(p))[0] for p in glob.glob(res + "/mipmap*/*")}
    defined |= {os.path.splitext(os.path.basename(p))[0] for p in glob.glob(res + "/xml/*")}
    defined |= {os.path.splitext(os.path.basename(p))[0] for p in glob.glob(res + "/layout/*")}
    for m in re.finditer(r'android:id="@\+id/(\w+)"', text):
        defined.add(m.group(1))
for path in ["winlator/app/src/main/AndroidManifest.xml"] + glob.glob("winlator/app/src/main/java/**/*.java", recursive=True):
    text = open(path, encoding="utf-8").read()
    for kind, name in re.findall(r'@(string|drawable|style|mipmap|xml|color)/([\w.]+)', text):
        if name.startswith("android:") or kind == "style" and name.startswith(("Theme.", "Base.")):
            continue
        if name not in defined:
            errors.append(f"{path}: unresolved @{kind}/{name}")
    for kind, name in re.findall(r'(?<!android\.)R\.(string|drawable|layout|id|xml|color)\.(\w+)', text):
        if name not in defined:
            errors.append(f"{path}: unresolved R.{kind}.{name}")

# 4. Manifest classes (resolved against Gradle namespace) and native sources exist.
manifest_text = open("winlator/app/src/main/AndroidManifest.xml", encoding="utf-8").read()
gradle_text = open("winlator/app/build.gradle", encoding="utf-8").read()
ns_match = re.search(r"namespace\s+'([\w.]+)'", gradle_text)
namespace = ns_match.group(1) if ns_match else ""
for cls in re.findall(r'<(?:activity|service|receiver|provider)\s+[^>]*android:name="([\w.$]+)"', manifest_text):
    if cls.startswith("androidx.") or cls.startswith("android."):
        continue
    if cls.startswith("."):
        fqcn = namespace + cls
    elif "." not in cls and namespace:
        fqcn = namespace + "." + cls
    else:
        fqcn = cls
    java_path = os.path.join("winlator/app/src/main/java", fqcn.replace(".", "/") + ".java")
    if not os.path.isfile(java_path):
        errors.append(f"manifest class missing: {cls} -> {java_path}")
for intent_cat in re.findall(r'<category\s+android:name="([^"]+)"', manifest_text):
    if " " in intent_cat:
        errors.append(f"manifest category contains whitespace: {intent_cat!r}")
for src in re.findall(r"src/[\w./]+\.c", open("winlator/app/src/main/cpp/winlator/CMakeLists.txt").read()):
    if not os.path.isfile(os.path.join("winlator/app/src/main/cpp/winlator", src)):
        errors.append("CMake source missing: " + src)

print("hygiene errors:", len(errors))
for e in errors:
    print("  ", e)
sys.exit(1 if errors else 0)
