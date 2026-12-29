#!/usr/bin/env python3
"""Exercise the actual upstream/patched reader bodies under AddressSanitizer.

Requires an installed HybridCLR Image.cpp and Unity's MonoBleedingEdge directory.
The small harness substitutes type resolution/caching; the generic readers are
extracted verbatim from Image.cpp. No game assemblies are needed or distributed.
"""
import argparse
import os
from pathlib import Path
import subprocess
import tempfile


def method(source, name):
    start = source.index("    const Il2CppGeneric" + ("Class*" if name == "ReadGenericClass" else "Inst*") + " Image::" + name)
    brace = source.index("{", start)
    depth = 1
    end = brace + 1
    while depth:
        depth += (source[end] == "{") - (source[end] == "}")
        end += 1
    return source[start:end]


HARNESS = r'''
#include <cassert>
#include <cstdint>
#include <cstdio>
#include <stdexcept>
#include <vector>
// Unity release players omit the upstream assertions that hide the overflow.
#define IL2CPP_ASSERT(x) ((void)0)
using uint8_t = std::uint8_t;
using uint32_t = std::uint32_t;
struct Il2CppType { int type = 1; } values[256];
struct Il2CppGenericContainer {};
struct Il2CppGenericInst { std::vector<const Il2CppType*> args; } cached;
struct Il2CppGenericClass { const Il2CppGenericInst* inst; } klass;
enum { IL2CPP_TYPE_CLASS = 1, IL2CPP_TYPE_VALUETYPE = 2 };
void RaiseExecutionEngineException(const char* message) { throw std::runtime_error(message); }
struct BlobReader {
    const std::vector<uint8_t>& bytes;
    uint32_t pos = 0;
    uint32_t GetReadPosition() const { return pos; }
    uint32_t GetLength() const { return bytes.size(); }
    uint8_t ReadByte() { return bytes.at(pos++); }
    uint32_t ReadCompressedUint32() {
        uint32_t b = ReadByte();
        if (b < 128) return b;
        if (b < 192) return ((b & 63) << 8) | ReadByte();
        uint32_t b2 = ReadByte(), b3 = ReadByte(), b4 = ReadByte();
        return ((b & 31) << 24) | (b2 << 16) | (b3 << 8) | b4;
    }
};
struct RawImage {
    std::vector<uint8_t> bytes;
    BlobReader GetBlobReaderByRawIndex(uint32_t) { return {bytes}; }
};
namespace il2cpp { namespace vm {
struct MetadataCache {
    static const Il2CppGenericInst* GetGenericInst(const Il2CppType** types, uint32_t count) {
        cached.args.assign(types, types + count); return &cached;
    }
};
} namespace metadata {
struct GenericMetadata {
    static const Il2CppGenericClass* GetGenericClass(const Il2CppType*, const Il2CppGenericInst* inst) {
        klass.inst = inst; return &klass;
    }
};
}}
struct Image {
    RawImage* _rawImage;
    const Il2CppType* ReadType(BlobReader& reader, const Il2CppGenericContainer*, const Il2CppGenericContainer*) {
        return &values[reader.ReadByte()];
    }
    const Il2CppGenericClass* ReadGenericClass(BlobReader&, const Il2CppGenericContainer*, const Il2CppGenericContainer*);
    const Il2CppGenericInst* ReadMethodSpecInstantiation(uint32_t, const Il2CppGenericContainer*, const Il2CppGenericContainer*);
};
// READERS
std::vector<uint8_t> signature(uint32_t count, bool method, uint32_t available) {
    std::vector<uint8_t> data{static_cast<uint8_t>(method ? 0xA : 0)};
    if (count < 128) data.push_back(count);
    else { data.push_back(0x80 | (count >> 8)); data.push_back(count & 255); }
    for (uint32_t i = 0; i < available; ++i) data.push_back(i % 256);
    return data;
}
void run(uint32_t count, bool method, uint32_t available) {
    RawImage raw{signature(count, method, available)};
    Image image{&raw};
    BlobReader reader{raw.bytes};
    const Il2CppGenericInst* inst = method ? image.ReadMethodSpecInstantiation(0, nullptr, nullptr)
        : image.ReadGenericClass(reader, nullptr, nullptr)->inst;
    if (method && count == 0) { assert(inst == nullptr); return; }
    assert(inst->args.size() == count);
    for (uint32_t i = 0; i < count; ++i) assert(inst->args[i] == &values[i % 256]);
}
int main(int argc, char** argv) {
    if (argc > 1) { run(64, argv[1][0] == 'm', 64); return 0; }
    for (bool method : {false, true}) {
        for (uint32_t count : {1, 32, 33, 64, 128, 256}) run(count, method, count);
        for (auto counts : {std::pair<uint32_t,uint32_t>{64,32}, {128,127}, {1000,0}}) {
            bool rejected = false;
            try { run(counts.first, method, counts.second); }
            catch (const std::runtime_error&) { rejected = true; }
            assert(rejected);
        }
    }
    bool rejected = false;
    try { run(0, false, 0); } catch (const std::runtime_error&) { rejected = true; }
    assert(rejected);
    run(0, true, 0);
    std::puts("PASS: class/method arities 1/32/33/64/128/256 and invalid counts under ASan/UBSan");
}
'''


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--image-cpp", type=Path, required=True)
    parser.add_argument("--mono-root", type=Path, required=True)
    args = parser.parse_args()
    tests = Path(__file__).resolve().parent
    with tempfile.TemporaryDirectory(prefix="unidroid-generic-tests-") as tmp:
        tmp = Path(tmp)
        exe = tmp / "patch.exe"
        patched = tmp / "Image.cpp"
        mono = str(args.mono_root / "bin/mono")
        subprocess.run([mono, str(args.mono_root / "lib/mono/4.5/csc.exe"), "-nologo", "-out:" + str(exe),
                        str(tests / "HybridClrPatchesTests.cs"),
                        str(tests.parent / "Assets/Unidroid/Editor/UnidroidHybridClrPatches.cs")], check=True)
        subprocess.run([mono, str(exe), str(args.image_cpp), str(patched)], check=True)
        env = dict(os.environ, ASAN_OPTIONS="detect_leaks=0:halt_on_error=1:symbolize=0")
        for label, source in [("upstream", args.image_cpp.read_text()), ("fixed", patched.read_text())]:
            bodies = "\n".join(method(source, n) for n in ("ReadGenericClass", "ReadMethodSpecInstantiation"))
            cpp = tmp / (label + ".cpp")
            cpp.write_text(HARNESS.replace("// READERS", bodies))
            binary = tmp / label
            subprocess.run(["clang++", "-std=c++14", "-g", "-O1", "-fsanitize=address,undefined",
                            "-fno-omit-frame-pointer", str(cpp), "-o", str(binary)], check=True)
            for mode in (["class", "method"] if label == "upstream" else [None]):
                result = subprocess.run([str(binary)] + ([mode] if mode else []), env=env, capture_output=True, text=True, timeout=30)
                if label == "upstream":
                    if result.returncode == 0 or "stack-buffer-overflow" not in result.stderr:
                        raise RuntimeError("Expected original native overflow was not reproduced: " + result.stderr[-1500:])
                    print("PASS: reproduced upstream " + mode + " reader stack-buffer-overflow at 64 arguments", flush=True)
                else:
                    if result.returncode:
                        raise RuntimeError(result.stderr[-2000:])
                    print(result.stdout.strip())


if __name__ == "__main__":
    main()
