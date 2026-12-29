#!/usr/bin/env python3
"""
Renames the game's Assembly-CSharp*.dll to Assembly-GameCS*.dll (same length, in place).

The Unity editor treats an assembly called Assembly-CSharp as its own script assembly and makes
no script assets for a precompiled one, so its MonoBehaviours/ScriptableObjects can't be used in
the runner. Only names in the #Strings metadata heap are changed (the assembly/module name and
references to it), so nothing else in the file moves. Unidroid renames the game's MonoScripts the
same way during Prepare.

usage: rename-assembly.py <folder with the game's DLLs>
"""
import os, struct, sys

PAIRS = [(b"Assembly-CSharp-firstpass", b"Assembly-GameCS-firstpass"), (b"Assembly-CSharp", b"Assembly-GameCS")]


def strings_heap(d):
    """(offset, size) of the #Strings heap, from the CLI metadata root."""
    m = d.find(b"BSJB")
    if m < 0:
        return None
    p = m + 12
    vlen = struct.unpack_from("<I", d, p)[0]; p += 4 + vlen
    p += 2
    n = struct.unpack_from("<H", d, p)[0]; p += 2
    for _ in range(n):
        off, size = struct.unpack_from("<II", d, p); p += 8
        e = d.index(b"\0", p); name = d[p:e]; p = (e + 4) & ~3
        if name == b"#Strings":
            return m + off, size
    return None


def patch(path):
    d = bytearray(open(path, "rb").read())
    h = strings_heap(d)
    if not h:
        return 0
    start, size = h
    count = 0
    for frm, to in PAIRS:
        for suffix in (b".dll\0", b"\0"):
            a, b = frm + suffix, to + suffix
            i = start
            while True:
                i = d.find(a, i, start + size)
                if i < 0:
                    break
                # whole string only: the previous byte ends another string
                if i == start or d[i - 1] == 0:
                    d[i:i + len(b)] = b; count += 1
                i += len(a)
    if count:
        open(path, "wb").write(d)
    return count


def main(folder):
    for f in sorted(os.listdir(folder)):
        if not f.endswith(".dll"):
            continue
        p = os.path.join(folder, f)
        n = patch(p)
        if n:
            print(f"{f}: {n} name(s) renamed")
        if f.startswith("Assembly-CSharp"):
            new = os.path.join(folder, f.replace("Assembly-CSharp", "Assembly-GameCS"))
            os.rename(p, new)
            print(f"{f} -> {os.path.basename(new)}")


if __name__ == "__main__":
    main(sys.argv[1])
