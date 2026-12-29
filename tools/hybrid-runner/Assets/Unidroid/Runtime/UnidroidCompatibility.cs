#if UNITY_EDITOR || UNIDROID_HYBRIDCLR
using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Reflection;
using System.Security.Cryptography;
using System.Text;
using System.Text.RegularExpressions;
using UnityEngine;

namespace Unidroid
{
    /// <summary>API 1 for trusted, independently installed managed compatibility modules.</summary>
    public interface ICompatibilityModule
    {
        void Initialize();
        byte[] RewriteAssembly(string assemblyName, byte[] original);
    }

    public static class UnidroidCompatibility
    {
        public static readonly string[] Features = { "patch.api/2", "preload.rules/1", "modules.managed/1", "layout.ush1/1", "encoding.cp932", "diagnostics.jsonl/1" };
        [Serializable] public class Target { public string unity = "", gameSha256 = ""; }
        [Serializable] public class Payload { public string path = "", sha256 = ""; }
        [Serializable] public class Dependency { public string id = "", version = ""; }
        [Serializable] public class Module { public string file = "", assembly = "", type = ""; }
        [Serializable] public class Meta
        {
            public int schemaVersion = 1, patchApi = 1;
            public bool enabled = true;
            public string id = "", name = "", version = "";
            public Target target;
            public List<string> requires = new List<string>(), conflicts = new List<string>();
            public List<Dependency> dependencies = new List<Dependency>();
            public List<Payload> files = new List<Payload>();
            public List<Module> modules = new List<Module>();
        }
        public sealed class Pack { public string dir, digest; public Meta meta; }
        static readonly List<Pack> selected = new List<Pack>();
        static readonly List<ICompatibilityModule> modules = new List<ICompatibilityModule>();
        public static IEnumerable<Pack> Packs => selected;
        public static string Fingerprint { get; private set; } = "";
        public static string GlobalDirectory => Path.GetFullPath(Path.Combine(Path.GetDirectoryName(UnidroidEnv.FilePath), "../../compatibility/packs"));

        public static string Hash(byte[] bytes)
        { using (var sha = SHA256.Create()) return BitConverter.ToString(sha.ComputeHash(bytes)).Replace("-", "").ToLowerInvariant(); }
        public static string HashFile(string file)
        { using (var sha = SHA256.Create()) using (var stream = File.OpenRead(file)) return BitConverter.ToString(sha.ComputeHash(stream)).Replace("-", "").ToLowerInvariant(); }
        public static byte[] ReadPayload(Pack pack, string relative)
        {
            var declaration = pack.meta.files.SingleOrDefault(f => f.path == relative);
            if (declaration == null) throw new InvalidDataException("Undeclared compatibility payload: " + relative);
            var path = PayloadPath(pack.dir, relative);
            if (new FileInfo(path).Length > 256L * 1024 * 1024) throw new InvalidDataException("Compatibility payload is too large");
            var bytes = File.ReadAllBytes(path);
            if (Hash(bytes) != declaration.sha256) throw new InvalidDataException("Compatibility payload changed during startup; restart after finishing the update: " + relative);
            return bytes;
        }
        public static string PayloadPath(string dir, string relative)
        {
            if (string.IsNullOrEmpty(relative) || Path.IsPathRooted(relative) || relative.IndexOf('\\') >= 0 || relative.Split('/').Any(s => s.Length == 0 || s == "." || s == ".."))
                throw new InvalidDataException("Invalid compatibility payload path");
            var root = Path.GetFullPath(dir).TrimEnd(Path.DirectorySeparatorChar) + Path.DirectorySeparatorChar;
            var path = Path.GetFullPath(Path.Combine(root, relative));
            if (!path.StartsWith(root, StringComparison.Ordinal)) throw new InvalidDataException("Compatibility payload escaped its pack");
            var cursor = root.TrimEnd(Path.DirectorySeparatorChar);
            foreach (var part in relative.Split('/'))
            {
                cursor = Path.Combine(cursor, part);
                if ((File.GetAttributes(cursor) & FileAttributes.ReparsePoint) != 0) throw new InvalidDataException("Compatibility payload links are unsupported");
            }
            return path;
        }

        public static List<Pack> Resolve(IEnumerable<string> directories, string unity, string gameHash)
        {
            var byId = new Dictionary<string, Pack>(StringComparer.Ordinal);
            foreach (var dir in directories.OrderBy(d => d, StringComparer.Ordinal))
            {
                var manifest = Path.Combine(dir, "patch.json");
                if (!File.Exists(manifest)) continue;
                if (new FileInfo(manifest).Length > 1024 * 1024) throw new InvalidDataException("Compatibility manifest is too large");
                var text = File.ReadAllText(manifest); var meta = new Meta();
                JsonUtility.FromJsonOverwrite(text, meta); // preserve API 1 defaults for legacy Lua metadata
                if (!meta.enabled || meta.patchApi == 1) continue;
                if (meta.schemaVersion != 2 || meta.patchApi != 2 || meta.target == null) throw new InvalidDataException("Unsupported compatibility pack API");
                // JsonUtility does not guarantee field initializers for omitted
                // fields. Layout-only packs legitimately omit all code lists.
                meta.requires = meta.requires ?? new List<string>();
                meta.conflicts = meta.conflicts ?? new List<string>();
                meta.dependencies = meta.dependencies ?? new List<Dependency>();
                meta.files = meta.files ?? new List<Payload>();
                meta.modules = meta.modules ?? new List<Module>();
                if (meta.target.unity != unity || (!string.IsNullOrEmpty(meta.target.gameSha256) && meta.target.gameSha256 != gameHash)) continue;
                if (string.IsNullOrWhiteSpace(meta.id) || string.IsNullOrWhiteSpace(meta.version) || byId.ContainsKey(meta.id)) throw new InvalidDataException("Missing or duplicate active compatibility pack id: " + meta.id);
                if (meta.files.Count > 1000) throw new InvalidDataException("Too many compatibility payloads");
                var declared = new HashSet<string>(StringComparer.Ordinal); long size = 0;
                foreach (var payload in meta.files)
                {
                    if (!declared.Add(payload.path) || payload.path == "patch.json") throw new InvalidDataException("Duplicate compatibility payload");
                    var path = PayloadPath(dir, payload.path); var info = new FileInfo(path);
                    if (!info.Exists || info.Length > 256L * 1024 * 1024 || (size += info.Length) > 1024L * 1024 * 1024)
                        throw new InvalidDataException("Missing or oversized compatibility payload: " + payload.path);
                    if (HashFile(path) != payload.sha256) throw new InvalidDataException("Compatibility checksum mismatch: " + payload.path);
                }
                foreach (var required in new[] { "prepare.json", "patch.lua" })
                    if (File.Exists(Path.Combine(dir, required)) && !declared.Contains(required)) throw new InvalidDataException("Undeclared compatibility payload: " + required);
                foreach (var module in meta.modules)
                    if (!declared.Contains(module.file) || !Regex.IsMatch(module.assembly ?? "", @"^Unidroid\.Compat\.[A-Za-z_][A-Za-z0-9_]*(\.[A-Za-z_][A-Za-z0-9_]*)*$") || !Regex.IsMatch(module.type ?? "", @"^[A-Za-z_][A-Za-z0-9_]*(\.[A-Za-z_][A-Za-z0-9_]*)*$"))
                        throw new InvalidDataException("Invalid compatibility module declaration");
                var digest = Hash(Encoding.UTF8.GetBytes(text + "\n" + string.Join("\n", meta.files.OrderBy(f => f.path, StringComparer.Ordinal).Select(f => f.path + ":" + f.sha256))));
                byId.Add(meta.id, new Pack { dir = dir, meta = meta, digest = digest });
            }
            var result = new List<Pack>(); var visiting = new HashSet<string>(); var done = new HashSet<string>();
            Action<Pack> visit = null;
            visit = pack =>
            {
                var m = pack.meta;
                if (done.Contains(m.id)) return;
                if (!visiting.Add(m.id)) throw new InvalidDataException("Compatibility dependency cycle: " + m.id);
                foreach (var feature in m.requires) if (!Features.Contains(feature)) throw new NotSupportedException(m.id + " needs runner capability " + feature);
                foreach (var conflict in m.conflicts) if (byId.ContainsKey(conflict)) throw new InvalidDataException(m.id + " conflicts with " + conflict);
                foreach (var dependency in m.dependencies)
                {
                    if (!byId.TryGetValue(dependency.id, out var p) || p.meta.version != dependency.version) throw new InvalidDataException(m.id + " needs " + dependency.id + " version " + dependency.version);
                    visit(p);
                }
                visiting.Remove(m.id); done.Add(m.id); result.Add(pack);
            };
            foreach (var pack in byId.Values.OrderBy(p => p.meta.id, StringComparer.Ordinal)) visit(pack);
            return result;
        }

        public static void Prepare(Dictionary<string, byte[]> originals)
        {
            selected.Clear(); modules.Clear();
            var directories = new List<string>();
            foreach (var root in new[] { GlobalDirectory, UnidroidPatches.Dir })
                if (root != null && Directory.Exists(root)) directories.AddRange(Directory.GetDirectories(root));
            selected.AddRange(Resolve(directories, Application.unityVersion, HashFile(Path.Combine(UnidroidEnv.M.gameData, "globalgamemanagers"))));
            Fingerprint = Hash(Encoding.UTF8.GetBytes(string.Join(";", selected.Select(p => p.meta.id + ":" + p.digest))));
            UnidroidAssemblyRules.Validate(selected, originals);
            var known = new HashSet<string>(AppDomain.CurrentDomain.GetAssemblies().Select(a => a.GetName().Name), StringComparer.OrdinalIgnoreCase);
            // Validate every module before executing any module initializer.
            var pending = new List<(Module declaration, byte[] bytes)>();
            foreach (var pack in selected)
            foreach (var declaration in pack.meta.modules)
            {
                var bytes = ReadPayload(pack, declaration.file);
                using (var m = Mono.Cecil.ModuleDefinition.ReadModule(new MemoryStream(bytes)))
                {
                    if (m.Assembly.Name.Name != declaration.assembly || !known.Add(declaration.assembly)) throw new InvalidDataException("Compatibility module assembly identity conflict: " + declaration.assembly);
                    foreach (var reference in m.AssemblyReferences)
                        if (!known.Contains(reference.Name)) throw new NotSupportedException("Compatibility module requires unavailable assembly: " + reference.Name);
                }
                pending.Add((declaration, bytes));
            }
            foreach (var item in pending)
            {
                var assembly = Assembly.Load(item.bytes); var type = assembly.GetType(item.declaration.type, true);
                var module = Activator.CreateInstance(type) as ICompatibilityModule;
                if (module == null) throw new InvalidDataException("Compatibility module must implement ICompatibilityModule API 1");
                modules.Add(module);
            }
            foreach (var module in modules) module.Initialize();
            foreach (var pack in selected) Debug.Log("[Unidroid] compatibility pack " + pack.meta.id + " " + pack.meta.version + " " + pack.digest);
        }

        public static byte[] Rewrite(string assemblyName, byte[] bytes)
        {
            var result = UnidroidAssemblyRules.Apply(selected, assemblyName, bytes);
            foreach (var module in modules)
            {
                result = module.RewriteAssembly(assemblyName, result) ?? throw new InvalidDataException("Compatibility module returned no assembly");
                if (result.Length > 256 * 1024 * 1024) throw new InvalidDataException("Compatibility module output is too large");
                using (var m = Mono.Cecil.ModuleDefinition.ReadModule(new MemoryStream(result)))
                    if (m.Assembly.Name.Name != assemblyName) throw new InvalidDataException("Compatibility module changed game assembly identity");
            }
            return result;
        }
    }
}
#endif
