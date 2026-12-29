using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using Unidroid;
namespace Unidroid
{
    public static class UnidroidEnv
    {
        public class PathOverride { public string source, destination; }
        public class Manifest { public List<PathOverride> pathOverrides = new List<PathOverride>(); }
        public static Manifest M;
    }
}
class OverlayTests
{
    static void Check(bool result, string message) { if (!result) throw new Exception(message); }
    static void Main()
    {
        var root = Path.Combine(Path.GetTempPath(), "overlay-test-" + Guid.NewGuid().ToString("N"));
        Directory.CreateDirectory(root);
        try
        {
            var source = Path.Combine(root, "game/Android/sub/test bundle");
            var output = Path.Combine(root, "generation1"); File.WriteAllText(output, "prepared1");
            var second = Path.Combine(root, "generation2"); File.WriteAllText(second, "prepared2");
            Func<string, UnidroidEnv.Manifest> manifest = path => new UnidroidEnv.Manifest { pathOverrides = new List<UnidroidEnv.PathOverride> { new UnidroidEnv.PathOverride { source = source, destination = path } } };
            UnidroidEnv.M = manifest(output);
            Check(!File.Exists(source) && UnidroidFiles.Exists(source), "Virtual file missing");
            Check(!UnidroidFiles.Exists("\0bad") && !UnidroidFiles.Exists(null), "Exists must return false for invalid paths");
            Check(UnidroidDirectories.Exists(Path.GetDirectoryName(source)), "Virtual directory missing");
            Check(UnidroidDirectories.GetFiles(Path.Combine(root, "game"), "test*", SearchOption.AllDirectories).Single() == source, "Recursive overlay search failed");
            Check(UnidroidDirectories.GetDirectories(Path.Combine(root, "game")).Single().EndsWith("Android"), "Parent directory enumeration failed");
            Check(UnidroidFiles.ReadAllText(source) == "prepared1", "Read overlay failed");
            using (var stream = UnidroidFiles.Create(source, FileMode.Open, FileAccess.Read)) Check(new StreamReader(stream).ReadToEnd() == "prepared1", "FileStream factory failed");
            var uri = new Uri(source).AbsoluteUri;
            Check(new Uri(UnidroidFiles.ReadUrl(uri)).LocalPath == output, "file URI overlay failed");
            Check(UnidroidFiles.ReadUrl("https://example.com/game") == "https://example.com/game", "HTTP URL changed");
            Directory.CreateDirectory(Path.GetDirectoryName(source)); File.WriteAllText(source, "original");
            Check(UnidroidDirectories.GetFiles(Path.GetDirectoryName(source)).Length == 1, "Duplicate real/virtual paths");
            using (var stream = UnidroidFiles.Open(source, FileMode.Open)) stream.WriteByte((byte)'O');
            Check(File.ReadAllText(source) == "Original" && File.ReadAllText(output) == "prepared1", "Read/write FileMode.Open changed prepared data");
            UnidroidEnv.M = manifest(second); Check(UnidroidFiles.ReadAllText(source) == "prepared2", "Generation switch failed");
            UnidroidEnv.M = manifest(output); Check(UnidroidFiles.ReadAllText(source) == "prepared1", "Generation rollback failed");
            UnidroidEnv.M = null; Check(UnidroidFiles.ReadAllText(source) == "Original", "Clearing manifest retained overlay");
            Console.WriteLine("PASS: file, stream, directory and URI overlays; writes preserve prepared files; update and rollback");
        }
        finally { Directory.Delete(root, true); }
    }
}
