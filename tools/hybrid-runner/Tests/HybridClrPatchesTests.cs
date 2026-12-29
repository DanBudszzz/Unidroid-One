using System;
using System.IO;

class HybridClrPatchesTests
{
    static void Main(string[] args)
    {
        var original = File.ReadAllText(args[0]);
        var patched = UnidroidHybridClrPatches.PatchImage(original);
        if (patched == original) throw new Exception("Expected unpatched upstream source");
        if (UnidroidHybridClrPatches.PatchImage(patched) != patched) throw new Exception("Patch is not idempotent");
        foreach (var invalid in new[] { original.Replace("types[32]", "types[31]"), patched.Replace("types.data(), argc", "types, argc") })
        {
            bool rejected = false;
            try { UnidroidHybridClrPatches.PatchImage(invalid); }
            catch (InvalidOperationException) { rejected = true; }
            if (!rejected) throw new Exception("Unknown or partially patched native source accepted");
        }
        File.WriteAllText(args[1], patched);
        Console.WriteLine("PASS: native source patch, idempotence, unknown/partial source rejection");
    }
}
