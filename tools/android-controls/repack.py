#!/usr/bin/env python3
"""Add the original controls host to a local Unity runner, preserving its engine payloads.

The Unity class JAR is a compile-time reference only. It is never packaged here.
"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import struct
import subprocess
import tempfile
import zipfile

OLD_ACTIVITY = 'com.unity3d.player.UnityPlayerActivity'
NEW_ACTIVITY = 'dev.unidroid.controls.ControlsPlayerActivity'


def digest(data):
    return hashlib.sha256(data).hexdigest()


def replace_activity(data):
    """Replace a binary XML string without altering XML nodes or resource IDs."""
    kind, header, total = struct.unpack_from('<HHI', data)
    if kind != 3 or header != 8 or total != len(data):
        raise ValueError('Expected a complete Android binary XML manifest')
    chunks, position, changed, existing = [], header, 0, 0
    while position < len(data):
        kind, size_header, size = struct.unpack_from('<HHI', data, position)
        if size < size_header or size_header < 8 or position + size > len(data):
            raise ValueError('Invalid manifest chunk bounds')
        chunk = data[position:position+size]
        if kind == 1:
            if size_header != 28:
                raise ValueError('Unsupported string-pool header')
            count, styles, flags, start, style_start = struct.unpack_from('<5I', chunk, 8)
            if styles or style_start or start < 28+count*4:
                raise ValueError('Unexpected styled manifest strings')
            utf8 = bool(flags & 256)

            def length(at):
                if utf8:
                    n = chunk[at]
                    return (((n & 127) << 8) | chunk[at+1], at+2) if n & 128 else (n, at+1)
                n = struct.unpack_from('<H', chunk, at)[0]
                return (((n & 32767) << 16) | struct.unpack_from('<H', chunk, at+2)[0], at+4) if n & 32768 else (n, at+2)

            def encoded_length(n):
                if utf8:
                    if n > 32767: raise ValueError('Manifest string is too long')
                    return bytes([128 | (n >> 8), n & 255]) if n > 127 else bytes([n])
                return struct.pack('<HH', 32768 | (n >> 16), n & 65535) if n > 32767 else struct.pack('<H', n)

            offsets, strings = [], bytearray()
            for i in range(count):
                at = start + struct.unpack_from('<I', chunk, 28+4*i)[0]
                units, at = length(at)
                if utf8:
                    size_text, at = length(at)
                    text = chunk[at:at+size_text].decode('utf-8')
                else:
                    size_text = units*2
                    text = chunk[at:at+size_text].decode('utf-16-le')
                if at+size_text+(1 if utf8 else 2) > len(chunk): raise ValueError('Truncated manifest string')
                if text == NEW_ACTIVITY: existing += 1
                if text == OLD_ACTIVITY:
                    text = NEW_ACTIVITY; changed += 1
                offsets.append(len(strings))
                raw = text.encode('utf-8' if utf8 else 'utf-16-le')
                strings += encoded_length(len(text.encode('utf-16-le'))//2)
                if utf8: strings += encoded_length(len(raw))
                strings += raw + (b'\0' if utf8 else b'\0\0')
            strings += bytes((-len(strings)) % 4)
            start = 28+4*count
            chunk = struct.pack('<HHI5I', 1, 28, start+len(strings), count, 0, flags & ~1, start, 0)
            chunk += struct.pack('<'+'I'*count, *offsets) + strings
        chunks.append(chunk); position += size
    if changed == 0 and existing == 1: return data
    if changed != 1 or existing: raise ValueError('Expected exactly one supported Unity activity string')
    body = b''.join(chunks)
    return struct.pack('<HHI', 3, 8, len(body)+8) + body


def dex_classes(data):
    if not data.startswith(b'dex\n'): raise ValueError('Not a DEX file')
    string_offset, type_offset = struct.unpack_from('<I', data, 60)[0], struct.unpack_from('<I', data, 68)[0]
    count, start = struct.unpack_from('<II', data, 96)
    result = set()
    for i in range(count):
        cls = struct.unpack_from('<I', data, start+32*i)[0]
        name = struct.unpack_from('<I', data, type_offset+4*cls)[0]
        at = struct.unpack_from('<I', data, string_offset+4*name)[0]
        while data[at] & 128: at += 1
        at += 1
        result.add(data[at:data.index(b'\0', at)])
    return result


def signature(name):
    return name.upper() == 'META-INF/MANIFEST.MF' or bool(re.fullmatch(r'META-INF/[^/]+\.(SF|RSA|DSA|EC)', name.upper()))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--input', type=Path, required=True)
    parser.add_argument('--input-sha256', required=True)
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--android-jar', type=Path, required=True)
    parser.add_argument('--unity-classes', type=Path, action='append', required=True,
                        help='Compile-time Unity/player activity JAR; repeat for separate engine and activity JARs')
    parser.add_argument('--build-tools', type=Path, required=True)
    parser.add_argument('--keystore', type=Path, required=True)
    args = parser.parse_args()
    assert args.input.resolve() != args.output.resolve(), 'Keep the original APK for rollback'
    assert not args.output.exists(), 'Preserve existing release artifacts'
    assert digest(args.input.read_bytes()) == args.input_sha256, 'Input APK does not match the pinned baseline'
    root = Path(__file__).resolve().parent
    source = sorted((root/'src/main/java').rglob('*.java')) + sorted((root/'runner').rglob('*.java'))
    args.output.parent.mkdir(parents=True, exist_ok=True)
    def run(command):
        result = subprocess.run(list(map(str, command)), stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
        if result.returncode: raise RuntimeError(result.stdout.decode(errors='replace')[-4000:])
        return result.stdout.decode(errors='replace')
    def certificate(apk):
        text = run([args.build_tools/'apksigner', 'verify', '--print-certs', apk])
        return re.search(r'Signer #1 certificate SHA-256 digest: (\w+)', text).group(1)
    signer = certificate(args.input)
    with tempfile.TemporaryDirectory(prefix='controls-build-', dir=args.output.parent) as directory:
        temporary = Path(directory); classes = temporary/'classes'; classes.mkdir()
        run(['javac', '-encoding', 'UTF-8', '-source', '8', '-target', '8', '-classpath',
             ':'.join(map(str, [args.android_jar, *args.unity_classes])), '-d', classes, *source])
        jar = temporary/'controls.jar'; run(['jar', 'cf', jar, '-C', classes, '.'])
        dex = temporary/'dex'; dex.mkdir()
        references = [v for path in args.unity_classes for v in ['--classpath', path]]
        run([args.build_tools/'d8', '--min-api', '24', '--lib', args.android_jar, *references, '--output', dex, jar])
        dex_files = sorted(dex.glob('*.dex')); assert len(dex_files) == 1
        extra = dex_files[0].read_bytes(); added = dex_classes(extra)
        assert ('L'+NEW_ACTIVITY.replace('.', '/')+';').encode() in added
        assert all(name.startswith(b'Ldev/unidroid/controls/') for name in added), 'Unexpected classes in controls payload'
        unsigned = temporary/'unsigned.apk'
        with zipfile.ZipFile(args.input) as original, zipfile.ZipFile(unsigned, 'w') as target:
            names = original.namelist(); assert len(names) == len(set(names)), 'Duplicate APK entries'
            before = set(); replacements = []
            for name in names:
                if re.fullmatch(r'classes\d*\.dex', name):
                    classes_in_dex = dex_classes(original.read(name))
                    if any(c.startswith(b'Ldev/unidroid/controls/') for c in classes_in_dex):
                        assert all(c.startswith(b'Ldev/unidroid/controls/') for c in classes_in_dex), 'Refuse to replace a mixed game/controls DEX'
                        replacements.append(name)
                    else: before.update(classes_in_dex)
            assert len(replacements) <= 1, 'Expected one isolated controls DEX'
            assert not before.intersection(added), 'Duplicate controls classes in input APK'
            index = 2
            while f'classes{index}.dex' in names: index += 1
            dex_name = replacements[0] if replacements else f'classes{index}.dex'
            manifest = replace_activity(original.read('AndroidManifest.xml'))
            for entry in original.infolist():
                if not signature(entry.filename) and entry.filename != dex_name:
                    target.writestr(entry, manifest if entry.filename == 'AndroidManifest.xml' else original.read(entry))
            target.writestr(dex_name, extra, compress_type=zipfile.ZIP_STORED)
        aligned, signed = temporary/'aligned.apk', temporary/'signed.apk'
        run([args.build_tools/'zipalign', '-P', '16', '-f', '4', unsigned, aligned])
        run([args.build_tools/'apksigner', 'sign', '--ks', args.keystore, '--ks-key-alias', 'androiddebugkey',
             '--ks-pass', 'pass:android', '--key-pass', 'pass:android', '--out', signed, aligned])
        assert certificate(signed) == signer, 'APK signing identity changed'
        run([args.build_tools/'zipalign', '-c', '-P', '16', '4', signed])
        with zipfile.ZipFile(args.input) as original, zipfile.ZipFile(signed) as target:
            before = {n for n in original.namelist() if not signature(n)}
            after = {n for n in target.namelist() if not signature(n)}
            assert after == before | {dex_name}
            for name in before:
                expected = extra if name == dex_name else manifest if name == 'AndroidManifest.xml' else original.read(name)
                assert target.read(name) == expected, 'Unexpected payload change: '+name
        before_badging = run([args.build_tools/'aapt', 'dump', 'badging', args.input])
        badging = run([args.build_tools/'aapt', 'dump', 'badging', signed])
        assert before_badging.splitlines()[0] == badging.splitlines()[0], 'Package metadata changed'
        assert "launchable-activity: name='"+NEW_ACTIVITY+"'" in badging, 'New controls host is not the launch activity'
        signed.replace(args.output)
    report = {'inputSha256':args.input_sha256, 'apkSha256':digest(args.output.read_bytes()), 'certificateSha256':signer,
              'activity':NEW_ACTIVITY, 'dex':dex_name, 'replacedControls':bool(replacements), 'classCount':len(added), 'engineAndNativePayloadsPreserved':True,
              'sourceSha256':{str(p.relative_to(root)):digest(p.read_bytes()) for p in source}, 'phoneTested':False}
    args.output.with_suffix('.controls.json').write_text(json.dumps(report,indent=2)+'\n')
    print('PASS: controls host compiled; manifest, DEX classes, signature, alignment and original engine/native payloads verified')
    print(args.output)


if __name__ == '__main__': main()
