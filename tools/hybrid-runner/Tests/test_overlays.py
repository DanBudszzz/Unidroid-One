#!/usr/bin/env python3
import argparse
from pathlib import Path
import subprocess
import tempfile
p = argparse.ArgumentParser(); p.add_argument('--mono-root', type=Path, required=True); args = p.parse_args()
tests = Path(__file__).resolve().parent
with tempfile.TemporaryDirectory() as directory:
    binary = str(Path(directory) / 'OverlayTests.exe'); mono = str(args.mono_root / 'bin/mono')
    subprocess.run([mono, str(args.mono_root / 'lib/mono/4.5/csc.exe'), '-nologo', '-out:' + binary,
                    str(tests / 'OverlayTests.cs'), str(tests.parent / 'Assets/Unidroid/Runtime/UnidroidFiles.cs')], check=True)
    subprocess.run([mono, binary], check=True)
