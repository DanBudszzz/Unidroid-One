#!/usr/bin/env python3
"""Check freshly patched sample dependencies against Unity's actual stripped AOT DLLs."""
import argparse
from pathlib import Path
import shutil
import subprocess
import tempfile

p = argparse.ArgumentParser(description=__doc__)
p.add_argument('--mono-root', type=Path, required=True)
p.add_argument('--cecil', type=Path, required=True)
p.add_argument('--managed', type=Path, required=True)
p.add_argument('--aot', type=Path, required=True)
p.add_argument('--hot-update-names', type=Path, required=True, help='One hot-update assembly name per line, without .dll')
args = p.parse_args()
tests = Path(__file__).resolve().parent
runtime = tests.parent / 'Assets/Unidroid/Runtime'
mono = str(args.mono_root / 'bin/mono')
profile = args.mono_root / 'lib/mono/unityjit-linux'
with tempfile.TemporaryDirectory(prefix='unidroid-dependency-check-') as temp:
    temp = Path(temp)
    shutil.copy2(args.cecil, temp / 'Mono.Cecil.dll')
    # Fixture hook types substitute only the Unity host boundary; references to
    # this test executable are mapped back to Unidroid.Runtime for the graph.
    binary = temp / 'BuildGraph.exe'
    subprocess.run([mono, str(args.mono_root / 'lib/mono/4.5/csc.exe'), '-nologo',
                    '-define:UNITY_EDITOR,UNIDROID_HYBRIDCLR', '-main:BuildGraph', '-out:' + str(binary),
                    '-r:' + str(temp / 'Mono.Cecil.dll'), '-r:' + str(profile / 'I18N.dll'), '-r:' + str(profile / 'I18N.CJK.dll'),
                    str(tests / 'BuildDependencyGraphTests.cs'), str(tests / 'StartupCompatibilityTests.cs')] +
                   [str(runtime / (name + '.cs')) for name in ['AssemblyPatcher', 'CatSystemCompatibility', 'UnidroidEncoding']], check=True)
    subprocess.run([mono, str(binary), str(args.managed), str(args.aot), str(args.hot_update_names)], check=True, timeout=180)
