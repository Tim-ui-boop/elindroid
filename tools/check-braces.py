#!/usr/bin/env python3
"""Brace/paren balance check for Java sources (catches structural damage an SDK-less edit can
cause). Run from the repository root. Ignores braces inside strings, chars and comments."""
import glob
import sys

bad = 0
for path in glob.glob("winlator/app/src/main/java/com/elindroid/**/*.java", recursive=True):
    src = open(path, encoding="utf-8").read()
    stack = []
    i, n = 0, len(src)
    line = 1
    ok = True
    while i < n:
        c = src[i]
        if c == "\n":
            line += 1
            i += 1
        elif src.startswith("//", i):
            j = src.find("\n", i)
            i = n if j < 0 else j
        elif src.startswith("/*", i):
            j = src.find("*/", i + 2)
            if j < 0:
                print(f"{path}: unterminated comment at line {line}")
                ok = False
                break
            line += src.count("\n", i, j)
            i = j + 2
        elif c in "\"'":
            q = c
            i += 1
            while i < n and src[i] != q:
                if src[i] == "\\":
                    i += 1
                if src[i] == "\n":
                    print(f"{path}: newline inside string at line {line}")
                    ok = False
                i += 1
            i += 1
        elif c in "{([":
            stack.append((c, line))
            i += 1
        elif c in "})]":
            if not stack or {"{": "}", "(": ")", "[": "]"}[stack[-1][0]] != c:
                print(f"{path}: unexpected '{c}' at line {line}")
                ok = False
                break
            stack.pop()
            i += 1
        else:
            i += 1
    if ok and stack:
        print(f"{path}: unclosed '{stack[-1][0]}' opened at line {stack[-1][1]}")
        ok = False
    if not ok:
        bad += 1
print("java files with brace problems:", bad)
sys.exit(1 if bad else 0)
