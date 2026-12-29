#!/usr/bin/env python3
"""Static cross-check: every com.winlator member that com.elindroid code touches must exist.
Run from the repository root (the folder that contains winlator/). Not a compiler, but it
catches the common mistakes (renamed method, wrong constant, missing import) without an SDK.
"""
import glob
import os
import re
import sys

root = os.path.join("winlator", "app", "src", "main", "java")
classes = {}
for path in glob.glob(os.path.join(root, "com", "winlator", "**", "*.java"), recursive=True):
    src = open(path, encoding="utf-8", errors="replace").read()
    pkg = re.search(r"^\s*package\s+([\w.]+)\s*;", src, re.M).group(1)
    members = set(re.findall(r"\b(\w+)\s*(?:\(|=\s|;\s*$)", src, re.M))
    members |= set(re.findall(r"\b(\w+)\s*\(", src))
    # Also capture comma-separated field declarations and enum constants (e.g. Binding.KEY_W).
    for m_enum in re.finditer(r"\benum\s+\w+\s*\{([^;]+);", src):
        for tok in re.findall(r"\b([A-Z][A-Z0-9_]*)\b", m_enum.group(1)):
            members.add(tok)
    for m in re.finditer(r"\b(?:class|interface|enum)\s+(\w+)", src):
        # nested types are reachable as Outer.Inner and Outer.Inner.MEMBER
        for outer in re.finditer(r"(?:class|interface|enum)\s+(\w+)[^{\n]*\{", src[:m.start()]):
            classes.setdefault(outer.group(1), (pkg, set()))[1].add(m.group(1))
        classes.setdefault(m.group(1), (pkg, set()))[1].update(members)

ANDROID = set("""R BuildConfig View MotionEvent KeyEvent Intent Uri File Gravity Color Toast Build
Manifest Environment PackageManager ContextCompat ActivityCompat WindowManager Bundle Log TextUtils
Math String Integer System Thread Exception IOException FrameLayout LinearLayout TextView Button
ProgressBar HapticFeedbackConstants Looper Handler Process OsConstants MathUtils InputMethodManager
PreferenceManager AppCompatActivity AlertDialog Nullable NonNull ArrayList List""".split())

errors, checked = [], 0
for path in glob.glob(os.path.join(root, "com", "elindroid", "**", "*.java"), recursive=True):
    src = open(path, encoding="utf-8").read()
    rel = os.path.relpath(path, root)
    for full in re.findall(r"import\s+(com\.winlator\.[\w.]+);", src):
        if full.rsplit(".", 1)[1] not in classes and not full.endswith("*"):
            errors.append(f"{rel}: imported class missing: {full}")
    for simple, member in re.findall(r"\b([A-Z]\w+)\.(\w+)\b", src):
        if simple in ANDROID or simple not in classes:
            continue
        checked += 1
        if member not in classes[simple][1]:
            errors.append(f"{rel}: {simple}.{member} not found in {classes[simple][0]}.{simple}")

print("winlator member references checked:", checked)
print("errors:", len(errors))
for e in sorted(set(errors)):
    print("  ", e)
sys.exit(1 if errors else 0)
