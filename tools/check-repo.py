#!/usr/bin/env python3
"""Repository hygiene checks for ElinDroid (Native Unity). Run from the repository root.
Fails on: leftover legacy/Wine references in shipped sources, game files or driver binaries
inside the repository, missing resources referenced from Java/Kotlin/manifest, or missing
manifest classes.
"""
import glob
import os
import re
import sys

errors = []

# 1. No legacy Wine/Winlator references or foreign game identifiers in shipped sources.
banned = re.compile(
    r"\b(D2Android|D2DX|PlugY|Game\.exe|Diablo|Blizzard|d2dx|plugy|bncsutil|at\.d2android|d2andrpub|com\.winlator)\b",
    re.I,
)
scan_files = (
    glob.glob("winlator/app/src/**/*.*", recursive=True)
    + glob.glob("tools/**/*.*", recursive=True)
    + glob.glob("unity-native/src/main/java/**/*.*", recursive=True)
)
for path in scan_files:
    if not os.path.isfile(path) or path.endswith((".pyc", ".jar", ".png", ".webp")) or os.path.basename(path).startswith("check-"):
        continue
    try:
        lines = open(path, encoding="utf-8", errors="ignore").read().splitlines()
    except OSError:
        continue
    for n, line in enumerate(lines, 1):
        if banned.search(line):
            errors.append(f"{path}:{n}: leftover reference: {line.strip()[:100]}")

# 2. No game files, driver binaries or keystores inside the repository.
for pattern in (
    "**/Elin.exe",
    "**/UnityPlayer.dll",
    "**/Elin_Data/**",
    "**/BepInEx/**",
    "**/MonoBleedingEdge/**",
    "driver/*.so",
    "driver/*.zip",
    "**/*.keystore",
    "**/*.jks",
    ".harness/ci/**",
):
    for hit in glob.glob(pattern, recursive=True):
        if os.path.isfile(hit):
            errors.append(f"forbidden file in repo: {hit}")

# 3. Resource definitions exist for @kind/name and R.kind.name references.
defined = set()
res_root = "winlator/app/src/main/res"
for path in glob.glob(os.path.join(res_root, "**", "*.*"), recursive=True):
    rel = os.path.relpath(path, res_root)
    parts = rel.split(os.sep)
    if len(parts) >= 2 and not parts[0].startswith("values"):
        defined.add(os.path.splitext(parts[-1])[0].split(".")[0])
    if parts[0].startswith("values") and path.endswith(".xml"):
        text = open(path, encoding="utf-8", errors="ignore").read()
        for m in re.finditer(r'name="([\w.]+)"', text):
            defined.add(m.group(1))
gradle_text = open("winlator/app/build.gradle", encoding="utf-8").read()
for m in re.finditer(r"resValue\s+'[\w]+',\s*'([\w.]+)'", gradle_text):
    defined.add(m.group(1))

res_code_files = (
    glob.glob("winlator/app/src/main/AndroidManifest.xml")
    + glob.glob("winlator/app/src/main/res/**/*.xml", recursive=True)
    + glob.glob("winlator/app/src/main/java/com/elindroid/**/*.java", recursive=True)
    + glob.glob("winlator/app/src/main/java/com/elindroid/**/*.kt", recursive=True)
)
for path in res_code_files:
    text = open(path, encoding="utf-8", errors="ignore").read()
    for kind, name in re.findall(r"@(string|drawable|mipmap|layout|id|xml|color|style)/([\w.]+)", text):
        if kind == "style" and name.startswith(("Theme.", "Base.")):
            continue
        if name not in defined:
            errors.append(f"{path}: unresolved @{kind}/{name}")
    for kind, name in re.findall(r"(?<!android\.)R\.(string|drawable|mipmap|layout|id|xml|color)\.(\w+)", text):
        if name not in defined:
            errors.append(f"{path}: unresolved R.{kind}.{name}")

# 4. Manifest classes exist.
manifest_text = open("winlator/app/src/main/AndroidManifest.xml", encoding="utf-8").read()
ns_match = re.search(r"namespace\s+'([\w.]+)'", gradle_text)
namespace = ns_match.group(1) if ns_match else ""
for cls in re.findall(r'<(?:activity|service|receiver|provider)\s+[^>]*android:name="([\w.$]+)"', manifest_text):
    if cls.startswith(("androidx.", "android.")):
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

print("hygiene errors:", len(errors))
for e in errors:
    print("  ", e)
sys.exit(1 if errors else 0)
