#!/usr/bin/env python3
"""Update and roll back module/recipe payloads without recompiling the host runner."""
import argparse
import hashlib
from pathlib import Path
import shutil
import subprocess
import tempfile


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--mono-root", type=Path, required=True)
    parser.add_argument("--cecil", type=Path, required=True)
    args = parser.parse_args()
    tests = Path(__file__).resolve().parent
    runtime = tests.parent / "Assets/Unidroid/Runtime"
    mono = str(args.mono_root / "bin/mono")
    profile = args.mono_root / "lib/mono/unityjit-linux"
    compiler = [mono, str(args.mono_root / "lib/mono/4.5/csc.exe"), "-nologo"]
    with tempfile.TemporaryDirectory(prefix="unidroid-pack-tests-") as temp:
        temp = Path(temp); shutil.copy2(args.cecil, temp / "Mono.Cecil.dll")
        executable = temp / "CompatibilityPackTests.exe"
        refs = ["-r:" + str(temp / "Mono.Cecil.dll")] + ["-r:" + str(profile / (name + ".dll")) for name in ["I18N", "I18N.CJK", "System.Web.Extensions"]]
        subprocess.run(compiler + refs + ["-define:UNITY_EDITOR,UNIDROID_HYBRIDCLR", "-main:CompatibilityPackTests", "-out:" + str(executable),
                       str(tests / "CompatibilityPackTests.cs"), str(tests / "StartupCompatibilityTests.cs")] +
                       [str(runtime / (name + ".cs")) for name in ["AssemblyPatcher", "CatSystemCompatibility", "UnidroidEncoding", "UnidroidCompatibility", "UnidroidAssemblyRules"]], check=True)
        host_hash = hashlib.sha256(executable.read_bytes()).hexdigest()
        source = (tests.parents[1] / "compatibility-sdk/JapaneseAliases.cs").read_text()
        modules = []
        for version in (1, 2):
            directory = temp / str(version); directory.mkdir()
            cs = directory / "Aliases.cs"; cs.write_text(source if version == 1 else source.replace('"cp-932"', '"cp932-new"'))
            module = directory / "Unidroid.Compat.Japanese.dll"
            subprocess.run(compiler + refs + ["-target:library", "-r:" + str(executable), "-out:" + str(module), str(cs)], check=True)
            modules.append(module)
        for module, value, alias in [(modules[0], 6, "cp-932"), (modules[1], 7, "cp932-new"), (modules[0], 6, "cp-932")]:
            subprocess.run([mono, str(executable), str(temp / "game"), str(module), str(value), alias], check=True, timeout=60)
            assert hashlib.sha256(executable.read_bytes()).hexdigest() == host_hash, "Foundation changed during pack update"
        print("PASS: independent module/recipe update and rollback; foundation executable SHA256 unchanged")


if __name__ == "__main__":
    main()
