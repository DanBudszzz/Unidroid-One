#include <cassert>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <stdexcept>
#include <string>
#include <vector>

#define IL2CPP_ASSERT(x) ((void)0)
#define TYPE_ATTRIBUTE_FORWARDER 0x00200000
using Il2CppMetadataTypeHandle = const void*;
using AssemblyTypeIndex = int32_t;
using AssemblyExportedTypeIndex = int32_t;
using TypeDefinitionIndex = int32_t;
constexpr int kTypeDefinitionIndexInvalid = -1;
struct Il2CppClass {
    const char* name;
    Il2CppMetadataTypeHandle typeMetadataHandle;
    std::vector<Il2CppClass*> nested;
};
struct Il2CppType { Il2CppClass* klass; };
struct TbExportedType { uint32_t flags, typeDefId, typeName, typeNamespace, implementation; };
enum class TableType { EXPORTEDTYPE, ASSEMBLYREF };
struct RawImage {
    std::vector<TbExportedType> rows;
    std::vector<std::string> strings{"", "DynamicStackFrame", "Microsoft.Scripting.Runtime", "Nested", "Missing"};
    uint32_t refs = 1;
    uint32_t GetTableRowNum(TableType t) { return t == TableType::EXPORTEDTYPE ? rows.size() : refs; }
    TbExportedType ReadExportedType(uint32_t i) { return rows.at(i - 1); }
    const char* GetStringFromRawIndex(uint32_t i) { return strings.at(i).c_str(); }
};
void RaiseBadImageException(const char* msg) { throw std::runtime_error(msg); }
void RaiseNotSupportedException(const char* msg) { throw std::runtime_error(msg); }
struct InterpreterImage {
    RawImage* _rawImage;
    Il2CppType target;
    const Il2CppType* GetIl2CppType(uint32_t assembly, uint32_t ns, uint32_t name, bool) {
        if (assembly != 1 || ns != 2 || !target.klass || _rawImage->strings.at(name) != target.klass->name)
            throw std::runtime_error("Forwarded destination type not found");
        return &target;
    }
    Il2CppMetadataTypeHandle GetAssemblyExportedTypeHandleFromRawIndex(AssemblyTypeIndex);
};
struct Il2CppImageGlobalMetadata { int32_t exportedTypeStart; };
struct Il2CppImage { int32_t token; uint32_t exportedTypeCount; const Il2CppImageGlobalMetadata* metadataHandle; };
static const Il2CppImageGlobalMetadata* GetImageMetadata(const Il2CppImage* image) { return image->metadataHandle; }
static int aotDefinitions[] = {7, 8};
static void* s_GlobalMetadata = aotDefinitions;
static struct Header { int exportedTypeDefinitionsOffset = 0, exportedTypeDefinitionsSize = sizeof(aotDefinitions); } header;
static Header* s_GlobalMetadataHeader = &header;
static InterpreterImage* activeImage;
static int aotHandles[10];
namespace hybridclr { namespace metadata {
bool IsInterpreterIndex(int32_t index) { return index >= 0x10000000; }
struct MetadataModule {
    static InterpreterImage* GetImage(const Il2CppImage*) { return activeImage; }
    static Il2CppMetadataTypeHandle GetAssemblyExportedTypeHandleFromEncodeIndex(int32_t) { return &aotHandles[9]; }
};
}}
namespace il2cpp { namespace vm {
struct Class {
    static Il2CppClass* FromIl2CppType(const Il2CppType* t) { return t->klass; }
    static Il2CppClass* GetNestedTypes(Il2CppClass* type, void** iterator) {
        uintptr_t i = reinterpret_cast<uintptr_t>(*iterator);
        if (i >= type->nested.size()) return nullptr;
        *iterator = reinterpret_cast<void*>(i + 1);
        return type->nested[i];
    }
};
struct GlobalMetadata {
    static Il2CppMetadataTypeHandle GetAssemblyExportedTypeHandle(const Il2CppImage*, AssemblyExportedTypeIndex);
    static Il2CppMetadataTypeHandle GetTypeHandleFromIndex(int32_t index) { return &aotHandles[index]; }
};
}}

// These includes contain the actual patched resolver and original/patched dispatch bodies.
#include "resolver.inc"
#include "dispatch.inc"

template<class F> void reject(F f) {
    bool rejected = false;
    try { f(); } catch (const std::runtime_error&) { rejected = true; }
    assert(rejected);
}
int main(int argc, char**) {
    int realHandle, nestedHandle;
    Il2CppClass child{"Nested", &nestedHandle, {}};
    Il2CppClass destination{"DynamicStackFrame", &realHandle, {&child}};
    RawImage raw;
    const TbExportedType top{TYPE_ATTRIBUTE_FORWARDER, 0, 1, 2, (1 << 2) | 1};
    raw.rows = {top};
    InterpreterImage interpreter{&raw, {&destination}}; activeImage = &interpreter;
    Il2CppImageGlobalMetadata meta{0};
    Il2CppImage image{0x10000001, 1, &meta};
    auto dispatch = [&] (int index) { return il2cpp::vm::GlobalMetadata::GetAssemblyExportedTypeHandle(&image, index); };
    if (argc > 1) {
        assert(dispatch(0) == &aotHandles[7]);
        std::puts("PASS: original dispatch wrongly uses the AOT exported-type table for an interpreted image");
        return 0;
    }
    assert(dispatch(0) == &realHandle);
    assert(dispatch(-1) == nullptr);
    reject([&] { dispatch(1); });
    image.token = 0; assert(dispatch(0) == &aotHandles[7]);
    meta.exportedTypeStart = 1; assert(dispatch(0) == &aotHandles[8]);
    image.token = 0x10000001; meta.exportedTypeStart = 0x10000000;
    assert(dispatch(0) == &realHandle); // encoded interpreter starts must never index the AOT table
    raw.rows.push_back({0,0,3,0,(1 << 2) | 2}); image.exportedTypeCount = 2;
    assert(dispatch(1) == &nestedHandle);
    raw.rows[1].typeName = 4; reject([&] { dispatch(1); });
    raw.rows[1].typeName = 3; raw.rows[1].implementation = (2 << 2) | 2;
    reject([&] { dispatch(1); }); // self-cycle
    raw.rows[1].implementation = (3 << 2) | 2; reject([&] { dispatch(1); });
    for (uint32_t implementation : {0u, 1u, 3u, (2u << 2) | 1u}) {
        raw.rows[0] = top; raw.rows[0].implementation = implementation;
        reject([&] { dispatch(0); });
    }
    raw.rows[0] = top; raw.rows[0].flags = 0; reject([&] { dispatch(0); });
    raw.rows[0] = top; interpreter.target.klass = nullptr; reject([&] { dispatch(0); });
    std::puts("PASS: forwarded type identity, nested lookup, AOT/interpreter routing and invalid metadata under ASan/UBSan");
}
