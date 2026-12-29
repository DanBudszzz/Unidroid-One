using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;

/// <summary>Repair HybridCLR's exported-type dispatch and implement forwarded type resolution.</summary>
public static class UnidroidHybridClrForwarders
{
    public static readonly string[] Files = {
        "hybridclr/metadata/RawImageBase.h", "hybridclr/metadata/RawImageBase.cpp",
        "hybridclr/metadata/InterpreterImage.h", "hybridclr/metadata/InterpreterImage.cpp",
        "vm/GlobalMetadata.cpp",
    };

    public static bool Apply(string il2cppDirectory, string resolverFile)
    {
        var root = Path.Combine(il2cppDirectory, "libil2cpp");
        var sources = Files.ToDictionary(f => f, f => File.ReadAllText(Path.Combine(root, f)));
        var patched = PatchSources(sources, File.ReadAllText(resolverFile));
        bool changed = false;
        // Validate all inputs before changing any installed source.
        foreach (var file in Files)
            if (sources[file] != patched[file])
            {
                File.WriteAllText(Path.Combine(root, file), patched[file]);
                changed = true;
            }
        return changed;
    }

    public static Dictionary<string, string> PatchSources(IDictionary<string, string> sources, string resolver)
    {
        var result = sources.ToDictionary(p => p.Key, p => p.Value.Replace("\r\n", "\n"));
        var path = Files[0];
        const string row = "\tTABLE2(NestedClass, TableType::NESTEDCLASS, nestedClass, enclosingClass)";
        const string exportedRow = "\tTABLE5(ExportedType, TableType::EXPORTEDTYPE, flags, typeDefId, typeName, typeNamespace, implementation)\n";
        if (result[path].Contains("TABLE5(ExportedType,") && !result[path].Contains(exportedRow + row))
            throw new InvalidOperationException("Partially modified exported-type reader");
        result[path] = Replace(result[path], row,
            exportedRow + row);
        path = Files[1];
        result[path] = Replace(result[path],
            "ComputTableIndexByte(TableType::FILE, TableType::EXPORTEDTYPE, TableType::ASSEMBLY, TagBits::Implementation)",
            "ComputTableIndexByte(TableType::FILE, TableType::EXPORTEDTYPE, TableType::ASSEMBLYREF, TagBits::Implementation)", 2);
        path = Files[2];
        result[path] = Replace(result[path],
            "\t\tIl2CppMetadataTypeHandle GetAssemblyExportedTypeHandleFromRawIndex(AssemblyTypeIndex index) const\n\t\t{\n"
            + "\t\t\tIL2CPP_ASSERT(DecodeImageIndex(index) == 0);\n"
            + "\t\t\tIL2CPP_ASSERT(index >= 0 && (size_t)index < _typesDefines.size());\n"
            + "\t\t\treturn (Il2CppMetadataTypeHandle)&_exportedTypeDefines[index];\n\t\t}",
            "\t\tIl2CppMetadataTypeHandle GetAssemblyExportedTypeHandleFromRawIndex(AssemblyTypeIndex index);");
        path = Files[3];
        const string init = "\tvoid InterpreterImage::InitRuntimeMetadatas()\n\t{\n";
        result[path] = Replace(result[path], init + "\t\tIL2CPP_ASSERT(_rawImage->GetTable(TableType::EXPORTEDTYPE).rowNum == 0);",
            resolver.Replace("\r\n", "\n").TrimEnd() + "\n\n" + init
            + "\t\t// Exported forwarders are resolved lazily to the destination type handle.");
        path = Files[4];
        const string exported = "Il2CppMetadataTypeHandle il2cpp::vm::GlobalMetadata::GetAssemblyExportedTypeHandle(const Il2CppImage* image, AssemblyExportedTypeIndex index)\n{\n";
        const string dispatch = exported
            + "    // Unidroid: dispatch image-relative exported indexes (v1).\n"
            + "    if (index == kTypeDefinitionIndexInvalid)\n        return NULL;\n"
            + "    if (hybridclr::metadata::IsInterpreterIndex(image->token))\n    {\n"
            + "        return hybridclr::metadata::MetadataModule::GetImage(image)->GetAssemblyExportedTypeHandleFromRawIndex(index);\n    }\n";
        if (result[path].Contains("// Unidroid: dispatch image-relative exported indexes") && !result[path].Contains(dispatch))
            throw new InvalidOperationException("Partially modified exported-type dispatch");
        result[path] = Replace(result[path], exported, dispatch);
        return result;
    }

    static int Count(string text, string value)
    {
        int count = 0, index = 0;
        while ((index = text.IndexOf(value, index, StringComparison.Ordinal)) >= 0) { count++; index += value.Length; }
        return count;
    }

    static string Replace(string text, string before, string after, int count = 1)
    {
        if (Count(text, after) == count)
        {
            if (Count(text.Replace(after, ""), before) != 0)
                throw new InvalidOperationException("Partially applied exported-type repair");
            return text;
        }
        if (Count(text, before) != count)
            throw new InvalidOperationException("Unrecognized HybridCLR source; exported-type repair cannot be verified");
        return text.Replace(before, after);
    }
}
