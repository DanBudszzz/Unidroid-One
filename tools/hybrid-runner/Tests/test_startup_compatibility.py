#!/usr/bin/env python3
"""Exercise emitted hook IL and CP932 against Unity's actual Mono profile."""
import argparse
from pathlib import Path
import shutil
import subprocess
import tempfile


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--mono-root", type=Path, required=True)
    parser.add_argument("--cecil", type=Path, required=True)
    parser.add_argument("--managed", type=Path, required=True)
    parser.add_argument("--original-patcher", type=Path)
    args = parser.parse_args()
    tests = Path(__file__).resolve().parent
    runtime = tests.parent / "Assets/Unidroid/Runtime"
    mono = str(args.mono_root / "bin/mono")
    profile = args.mono_root / "lib/mono/unityjit-linux"
    with tempfile.TemporaryDirectory(prefix="unidroid-startup-tests-") as directory:
        directory = Path(directory)
        shutil.copy2(args.cecil, directory / "Mono.Cecil.dll")
        cases = [("fixed", runtime / "AssemblyPatcher.cs")]
        if args.original_patcher:
            cases.insert(0, ("original", args.original_patcher))
        for label, patcher in cases:
            binary = directory / (label + ".exe")
            subprocess.run([mono, str(args.mono_root / "lib/mono/4.5/csc.exe"), "-nologo",
                            "-define:UNITY_EDITOR,UNIDROID_HYBRIDCLR", "-out:" + str(binary),
                            "-r:" + str(directory / "Mono.Cecil.dll"),
                            "-r:" + str(profile / "I18N.dll"), "-r:" + str(profile / "I18N.CJK.dll"),
                            str(tests / "StartupCompatibilityTests.cs"), str(patcher),
                            str(runtime / "CatSystemCompatibility.cs"), str(runtime / "UnidroidEncoding.cs")], check=True)
            subprocess.run([mono, str(binary), str(args.managed)] + (["--original"] if label == "original" else []),
                           check=True, timeout=120)


if __name__ == "__main__":
    main()
