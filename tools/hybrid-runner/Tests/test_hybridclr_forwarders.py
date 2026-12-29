#!/usr/bin/env python3
"""Compile and test the actual forwarder resolver and IL2CPP dispatch body with native sanitizers."""
import argparse
import os
from pathlib import Path
import subprocess
import tempfile


def function(source, signature):
    start = source.index(signature)
    end = source.index("{", start) + 1
    depth = 1
    while depth:
        depth += (source[end] == "{") - (source[end] == "}")
        end += 1
    return source[start:end]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--libil2cpp", type=Path, required=True)
    parser.add_argument("--mono-root", type=Path, required=True)
    args = parser.parse_args()
    tests = Path(__file__).resolve().parent
    editor = tests.parent / "Assets/Unidroid/Editor"
    resolver = editor / "Patches/ForwardedTypes.cpp.txt"
    with tempfile.TemporaryDirectory(prefix="unidroid-forwarder-tests-") as temp:
        temp = Path(temp)
        exe = temp / "patch.exe"
        mono = str(args.mono_root / "bin/mono")
        subprocess.run([mono, str(args.mono_root / "lib/mono/4.5/csc.exe"), "-nologo", "-out:" + str(exe),
                        str(tests / "HybridClrForwardersTests.cs"), str(editor / "UnidroidHybridClrForwarders.cs")], check=True)
        patched = temp / "patched"
        subprocess.run([mono, str(exe), str(args.libil2cpp), str(resolver), str(patched)], check=True)
        (temp / "resolver.inc").write_text(resolver.read_text())
        signature = "Il2CppMetadataTypeHandle il2cpp::vm::GlobalMetadata::GetAssemblyExportedTypeHandle("
        env = dict(os.environ, ASAN_OPTIONS="detect_leaks=0:halt_on_error=1:symbolize=0")
        for label, root in [("original", args.libil2cpp), ("fixed", patched)]:
            (temp / "dispatch.inc").write_text(function((root / "vm/GlobalMetadata.cpp").read_text(), signature))
            binary = temp / label
            subprocess.run(["clang++", "-std=c++14", "-g", "-O1", "-fsanitize=address,undefined",
                            "-fno-omit-frame-pointer", "-I" + str(temp), str(tests / "ForwardedTypesHarness.cpp"),
                            "-o", str(binary)], check=True)
            result = subprocess.run([str(binary)] + (["original"] if label == "original" else []),
                                    capture_output=True, text=True, env=env, timeout=30)
            if result.returncode:
                raise RuntimeError(result.stderr[-2000:])
            print(result.stdout.strip())


if __name__ == "__main__":
    main()
