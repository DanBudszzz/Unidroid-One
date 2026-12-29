using System;
using System.IO;

/// <summary>Local fixes applied after HybridCLR installation, including cached installations.</summary>
public static class UnidroidHybridClrPatches
{
    const string Marker = "// Unidroid: dynamically sized generic arguments (v1)";

    public static bool Apply(string il2cppDirectory)
    {
        var path = Path.Combine(il2cppDirectory, "libil2cpp/hybridclr/metadata/Image.cpp");
        var original = File.ReadAllText(path);
        var patched = PatchImage(original);
        if (patched == original) return false;
        File.WriteAllText(path, patched);
        return true;
    }

    // Fail closed on unfamiliar source instead of silently shipping the original stack overflow.
    public static string PatchImage(string source)
    {
        var text = source.Replace("\r\n", "\n");
        if (text.Contains(Marker))
        {
            RequireOnce(text, ClassGuard);
            RequireOnce(text, MethodGuard);
            RequireOnce(text, "GetGenericInst(types.data(), argc)");
            RequireOnce(text, "GetGenericInst(types.data(), argCount)");
            if (text.Contains("const Il2CppType* types[32]"))
                throw new InvalidOperationException("HybridCLR generic argument patch is incomplete");
            return source;
        }
        text = ReplaceOnce(text, "#include \"Image.h\"", "#include \"Image.h\"\n#include <vector>\n" + Marker);
        text = ReplaceOnce(text, @"        IL2CPP_ASSERT(argc > 0 && argc <= 32);
        const Il2CppType* types[32];
        //const Il2CppType** types = (const Il2CppType**)alloca(argc * sizeof(const Il2CppType*));", ClassGuard);
        text = ReplaceOnce(text, "GetGenericInst(types, argc)", "GetGenericInst(types.data(), argc)");
        text = ReplaceOnce(text, "        IL2CPP_ASSERT(argCount >= 0 && argCount < 100);\n", "");
        text = ReplaceOnce(text, @"        IL2CPP_ASSERT(argCount > 0 && argCount <= 32);
        const Il2CppType* types[32];", MethodGuard);
        text = ReplaceOnce(text, "GetGenericInst(types, argCount)", "GetGenericInst(types.data(), argCount)");
        // Also validate the result on the first application.
        PatchImage(text);
        return text;
    }

    const string ClassGuard = @"        // Each encoded argument consumes at least one remaining signature byte.
        if (argc == 0 || reader.GetReadPosition() > reader.GetLength()
            || argc > reader.GetLength() - reader.GetReadPosition())
        {
            RaiseExecutionEngineException(""Invalid generic class argument count"");
            return nullptr;
        }
        std::vector<const Il2CppType*> types(argc);";

    const string MethodGuard = @"        if (reader.GetReadPosition() > reader.GetLength()
            || argCount > reader.GetLength() - reader.GetReadPosition())
        {
            RaiseExecutionEngineException(""Invalid generic method argument count"");
            return nullptr;
        }
        std::vector<const Il2CppType*> types(argCount);";

    static void RequireOnce(string text, string expected)
    {
        var index = text.IndexOf(expected, StringComparison.Ordinal);
        if (index < 0 || text.IndexOf(expected, index + expected.Length, StringComparison.Ordinal) >= 0)
            throw new InvalidOperationException("Unrecognized HybridCLR Image.cpp; required generic argument fix cannot be verified");
    }

    static string ReplaceOnce(string text, string before, string after)
    {
        RequireOnce(text, before);
        return text.Replace(before, after);
    }
}
