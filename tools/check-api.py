#!/usr/bin/env python3
"""Static cross-check kept as a lightweight stub now that com.winlator has been removed.
Run from the repository root (the folder that contains winlator/)."""
import glob
import os
import re
import sys

root = os.path.join("winlator", "app", "src", "main", "java")
errors = []

for path in glob.glob(os.path.join(root, "com", "elindroid", "**", "*.java"), recursive=True):
    src = open(path, encoding="utf-8", errors="replace").read()
    rel = os.path.relpath(path, root)
    for bad in re.findall(r"import\s+(com\.winlator\.[\w.]+);", src):
        errors.append(f"{rel}: removed Wine import still present: {bad}")

print("com.elindroid java files checked:", len(glob.glob(os.path.join(root, "com", "elindroid", "**", "*.java"), recursive=True)))
print("errors:", len(errors))
for e in sorted(set(errors)):
    print("  ", e)
sys.exit(1 if errors else 0)
