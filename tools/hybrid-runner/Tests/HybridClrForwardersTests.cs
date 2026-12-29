using System;
using System.IO;
using System.Linq;
using System.Collections.Generic;

class HybridClrForwardersTests
{
    static void Main(string[] args)
    {
        var source = UnidroidHybridClrForwarders.Files.ToDictionary(f => f, f => File.ReadAllText(Path.Combine(args[0], f)));
        var resolver = File.ReadAllText(args[1]);
        var patched = UnidroidHybridClrForwarders.PatchSources(source, resolver);
        var twice = UnidroidHybridClrForwarders.PatchSources(patched, resolver);
        if (patched.Any(p => p.Value != twice[p.Key])) throw new Exception("Not idempotent");
        foreach (var partial in new[] { false, true })
        {
            var invalid = new Dictionary<string,string>(partial ? patched : source);
            if (partial) invalid["vm/GlobalMetadata.cpp"] = invalid["vm/GlobalMetadata.cpp"].Replace("GetImage(image)->GetAssemblyExportedTypeHandleFromRawIndex(index)", "GetImage(image)->Wrong(index)");
            else invalid["hybridclr/metadata/RawImageBase.cpp"] = invalid["hybridclr/metadata/RawImageBase.cpp"].Replace("TableType::ASSEMBLY, TagBits::Implementation", "TableType::TYPEDEF, TagBits::Implementation");
            bool rejected = false;
            try { UnidroidHybridClrForwarders.PatchSources(invalid, resolver); }
            catch (InvalidOperationException) { rejected = true; }
            if (!rejected) throw new Exception("Unknown or partially patched source accepted");
        }
        foreach (var pair in patched)
        {
            var path = Path.Combine(args[2], pair.Key);
            Directory.CreateDirectory(Path.GetDirectoryName(path)); File.WriteAllText(path, pair.Value);
        }
        Console.WriteLine("PASS: exported-type source patches, idempotence and partial/unknown source rejection");
    }
}
