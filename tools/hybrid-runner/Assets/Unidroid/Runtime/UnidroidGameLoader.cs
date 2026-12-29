#if UNIDROID_HYBRIDCLR
using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Reflection;
using System.Security.Cryptography;
using HybridCLR;
using UnityEngine;

namespace Unidroid
{
    /// <summary>
    /// Version runner (one per Unity version, HybridCLR): the game's code isn't in the APK, so it is loaded
    /// here from the game's own Managed folder before anything of the game runs.
    ///  1. AOT metadata (HybridCLR "supplementary metadata": generics over engine/BCL types in game code)
    ///  2. the game's DLLs, patched like a per-game runner's (shims, Steam stubs, patch hooks) and renamed
    ///     where runner.json says so (the runner binds scripts only for assembly names it was built with);
    ///     patched copies are cached next to runner.json
    ///  3. Assembly.Load in dependency order
    ///  4. their [RuntimeInitializeOnLoadMethod]s (Unity runs those only for assemblies built into the player)
    /// </summary>
    public static class UnidroidGameLoader
    {
        public static bool Loaded { get; private set; }
        static readonly List<Assembly> game = new List<Assembly>();

        /// <summary>Bumped when the patcher changes, so old cached DLLs aren't used.</summary>
        const int PatchVersion = 7;

        public static bool Load()
        {
            if (Loaded) return true;
            var m = UnidroidEnv.M;
            var managed = Path.Combine(m.gameData, "Managed");
            if (!Directory.Exists(managed)) { Debug.LogError("[Unidroid] game code not found: " + managed); return false; }
            var clock = System.Diagnostics.Stopwatch.StartNew();
            UnidroidEncoding.Initialize();
            Debug.Log("[Unidroid] CP932 ready (runner AOT I18N.CJK)");
            LoadAotMetadata();

            var renames = new Dictionary<string, string>();
            foreach (var r in m.assemblyRenames ?? new List<string>())
            {
                var p = r.Split('=');
                if (p.Length == 2) renames[p[0]] = p[1];
            }
            // the runner's own (AOT) assemblies: the game's copies of these are skipped (same Unity version,
            // same code), and HybridCLR can't load a second assembly of the same name anyway
            var have = new HashSet<string>(AppDomain.CurrentDomain.GetAssemblies().Select(a => a.GetName().Name));
            var files = Directory.GetFiles(managed, "*.dll")
                .Where(f => !UnidroidGameLoaderNames.IsEngineOrBcl(Path.GetFileNameWithoutExtension(f)) && !have.Contains(Path.GetFileNameWithoutExtension(f)))
                .OrderBy(f => f, StringComparer.Ordinal).ToList();
            Debug.Log($"[Unidroid] game assemblies ({files.Count}): {string.Join(", ", files.Select(Path.GetFileNameWithoutExtension))}" +
                      (renames.Count > 0 ? "; renamed: " + string.Join(", ", renames.Select(kv => kv.Key + "->" + kv.Value)) : ""));

            var cacheRoot = Path.Combine(Path.GetDirectoryName(UnidroidEnv.FilePath), "patched");
            Directory.CreateDirectory(cacheRoot);
            var raw = files.ToDictionary(f => f, File.ReadAllBytes);
            UnidroidDiagnostics.Phase("compatibility_validation");
            UnidroidCompatibility.Prepare(raw);
            UnidroidDiagnostics.Phase("assembly_preparation", UnidroidCompatibility.Fingerprint);
            var key = Key(raw, renames);
            var cache = Path.Combine(cacheRoot, key);
            var hooksFile = Path.Combine(cache, $"hooks-{key}.txt");
            var patched = new Dictionary<string, byte[]>();
            if (File.Exists(hooksFile) && files.All(f => File.Exists(Cached(cache, f, key))))
            {
                foreach (var f in files) patched[f] = File.ReadAllBytes(Cached(cache, f, key));
                UnidroidHooks.ExternalMap = File.ReadAllText(hooksFile);
                Debug.Log($"[Unidroid] patched game code from the cache ({key})");
            }
            else
            {
                var staging = Path.Combine(cacheRoot, ".staging-" + Guid.NewGuid().ToString("N"));
                Directory.CreateDirectory(staging);
                AssemblyPatcher.NextHookId = 0;
                AssemblyPatcher.HookMap.Clear();
                AssemblyPatcher.Trace = m2 => Debug.Log("[Unidroid] " + m2);
                var engine = EngineIndex();
                AssemblyPatcher.EngineTypeHome = k => engine.TryGetValue(k, out var home) ? home : null;
                // Cecil recurses deeply on big assemblies (TextMeshPro); IL2CPP's main thread stack is small,
                // and an overflow kills the process without a C# exception. Patch on a thread with a big stack.
                Exception failed = null;
                var worker = new System.Threading.Thread(() => { try { PatchAll(files, raw, patched, managed, renames, staging, key); } catch (Exception e) { failed = e; } }, 64 * 1024 * 1024);
                worker.Start(); worker.Join();
                if (failed != null) { Directory.Delete(staging, true); throw failed; }
                UnidroidHooks.ExternalMap = string.Join("\n", AssemblyPatcher.HookMap);
                File.WriteAllText(Path.Combine(staging, Path.GetFileName(hooksFile)), UnidroidHooks.ExternalMap);
                // Old working keys remain available if a pack is rolled back.
                if (Directory.Exists(cache)) Directory.Delete(cache, true); // incomplete entry only
                Directory.Move(staging, cache);
            }
            LoadPatched(files, raw, patched, renames, clock);
            return true;
        }

        static void PatchAll(List<string> files, Dictionary<string, byte[]> raw, Dictionary<string, byte[]> patched, string managed,
                             Dictionary<string, string> renames, string cache, string key)
        {
                foreach (var f in files)
                {
                    var name = Path.GetFileNameWithoutExtension(f);
                    Debug.Log($"[Unidroid] patching {name} ({raw[f].Length / 1024} KB)...");
                    var rep = new AssemblyPatcher.Report();
                    // patch hooks in the game's own code; Unity's packages (TMP, Timeline, ...) stay as they are
                    bool hooks = !name.StartsWith("Unity.") && !name.StartsWith("UnityEngine") && !name.StartsWith("Mono.") && !name.StartsWith("System");
                    try
                    {
                        patched[f] = AssemblyPatcher.Patch(UnidroidCompatibility.Rewrite(name, raw[f]), new string[0], rep, managed, hooks, renames);
                        File.WriteAllBytes(Cached(cache, f, key), patched[f]);
                    }
                    catch (Exception e) { throw new InvalidOperationException("Patching " + name + " failed; the original assembly will not be loaded", e); }
                    Debug.Log($"[Unidroid] patched {name}: {rep.Redirected} calls redirected, {rep.Stubbed} native calls stubbed, {rep.Hooked} patch hooks {string.Join("; ", rep.Notes.Take(10))}");
                }
        }

        static void LoadPatched(List<string> files, Dictionary<string, byte[]> raw, Dictionary<string, byte[]> patched,
                                Dictionary<string, string> renames, System.Diagnostics.Stopwatch clock)
        {
            UnidroidDiagnostics.Phase("assembly_loading");
            foreach (var f in LoadOrder(files, raw, renames))
            {
                try
                {
                    Debug.Log("[Unidroid] loading " + Path.GetFileName(f));
                    var a = Assembly.Load(patched[f]);
                    game.Add(a);
                    Debug.Log("[Unidroid] loaded " + a.GetName().Name);
                }
                catch (Exception e) { throw new InvalidOperationException("Cannot load " + Path.GetFileName(f) + "; stopped before loading dependent assemblies", e); }
            }
            Debug.Log($"[Unidroid] game code loaded: {string.Join(", ", game.Select(a => a.GetName().Name))} ({clock.ElapsedMilliseconds} ms)");
            UnidroidPatches.LoadAll();   // hooks exist now
            UnidroidDiagnostics.Phase("patches_ready");
            Loaded = true;
        }

        /// <summary>Every engine class of this runner by full name -> its assembly (games from older Unity versions name old homes).</summary>
        static Dictionary<string, string> EngineIndex()
        {
            var index = new Dictionary<string, string>();
            foreach (var a in AppDomain.CurrentDomain.GetAssemblies())
            {
                var n = a.GetName().Name;
                if (!n.StartsWith("UnityEngine")) continue;
                Type[] types;
                try { types = a.GetTypes(); } catch (ReflectionTypeLoadException e) { types = e.Types.Where(t => t != null).ToArray(); }
                foreach (var t in types) if (!t.IsNested && t.FullName != null && !index.ContainsKey(t.FullName)) index[t.FullName] = n;
            }
            Debug.Log($"[Unidroid] engine classes indexed: {index.Count}");
            return index;
        }

        static string Cached(string dir, string file, string key) => Path.Combine(dir, $"{Path.GetFileNameWithoutExtension(file)}-{key}.dll");

        static string Key(Dictionary<string, byte[]> raw, Dictionary<string, string> renames)
        {
            using (var sha = SHA1.Create())
            {
                foreach (var kv in raw.OrderBy(k => k.Key, StringComparer.Ordinal))
                {
                    var n = System.Text.Encoding.UTF8.GetBytes(Path.GetFileName(kv.Key));
                    sha.TransformBlock(n, 0, n.Length, null, 0);
                    sha.TransformBlock(kv.Value, 0, kv.Value.Length, null, 0);
                }
                var tail = System.Text.Encoding.UTF8.GetBytes(string.Join(";", renames.OrderBy(k => k.Key).Select(k => k.Key + "=" + k.Value))
                                                              + "|" + PatchVersion + "|" + Application.version + "|" + Application.buildGUID + "|" + UnidroidCompatibility.Fingerprint);
                sha.TransformFinalBlock(tail, 0, tail.Length);
                return BitConverter.ToString(sha.Hash).Replace("-", "").Substring(0, 16).ToLowerInvariant();
            }
        }

        /// <summary>Dependencies first (references read straight from the DLLs), by name otherwise.</summary>
        static List<string> LoadOrder(List<string> files, Dictionary<string, byte[]> raw, Dictionary<string, string> renames)
        {
            var byName = files.ToDictionary(Path.GetFileNameWithoutExtension, f => f);
            var deps = new Dictionary<string, List<string>>();
            foreach (var f in files)
            {
                var refs = new List<string>();
                try
                {
                    using (var a = Mono.Cecil.AssemblyDefinition.ReadAssembly(new MemoryStream(raw[f])))
                        refs.AddRange(a.MainModule.AssemblyReferences.Select(r => r.Name).Where(byName.ContainsKey));
                }
                catch (Exception e) { Debug.LogWarning($"[Unidroid] references of {Path.GetFileName(f)}: {e.Message}"); }
                deps[f] = refs.Select(r => byName[r]).ToList();
            }
            var order = new List<string>(); var state = new Dictionary<string, int>();
            void Visit(string f)
            {
                state.TryGetValue(f, out var s);
                if (s == 2) return;
                if (s == 1) return;   // cycle: load in name order
                state[f] = 1;
                foreach (var d in deps[f]) Visit(d);
                state[f] = 2; order.Add(f);
            }
            foreach (var f in files) Visit(f);
            return order;
        }

        static void LoadAotMetadata()
        {
            var list = Resources.Load<TextAsset>("unidroid-aot/list");
            if (list == null || string.IsNullOrWhiteSpace(list.text)) throw new InvalidOperationException("Runner AOT metadata list is missing; install a corrected runner");
            int ok = 0; var bad = new List<string>();
            foreach (var n in list.text.Split(new[] { '\n', '\r' }, StringSplitOptions.RemoveEmptyEntries))
            {
                var ta = Resources.Load<TextAsset>("unidroid-aot/" + n);
                if (ta == null) { bad.Add(n + " (missing)"); continue; }
                var err = RuntimeApi.LoadMetadataForAOTAssembly(ta.bytes, HomologousImageMode.SuperSet);
                if (err == LoadImageErrorCode.OK) ok++; else bad.Add($"{n} ({err})");
                Resources.UnloadAsset(ta);
            }
            Debug.Log($"[Unidroid] AOT metadata: {ok} assemblies" + (bad.Count > 0 ? "; failed: " + string.Join(", ", bad) : ""));
        }

        /// <summary>The game's [RuntimeInitializeOnLoadMethod]s, in Unity's phase order. Early = everything before the first scene.</summary>
        public static bool RunInitMethods(bool early)
        {
            var calls = new List<(int phase, MethodInfo m)>();
            foreach (var a in game)
            {
                Type[] types;
                try { types = a.GetTypes(); } catch (ReflectionTypeLoadException e) { types = e.Types.Where(t => t != null).ToArray(); }
                foreach (var t in types)
                foreach (var mi in t.GetMethods(BindingFlags.Static | BindingFlags.Public | BindingFlags.NonPublic | BindingFlags.DeclaredOnly))
                {
                    RuntimeInitializeOnLoadMethodAttribute at;
                    try { at = mi.GetCustomAttribute<RuntimeInitializeOnLoadMethodAttribute>(); } catch { continue; }
                    if (at == null) continue;
                    bool isEarly = at.loadType != RuntimeInitializeLoadType.AfterSceneLoad;
                    if (isEarly != early) continue;
                    calls.Add((Phase(at.loadType), mi));
                }
            }
            foreach (var (_, mi) in calls.OrderBy(c => c.phase))
            {
                try { mi.Invoke(null, null); Debug.Log($"[Unidroid] init {mi.DeclaringType.FullName}.{mi.Name}"); }
                catch (Exception e)
                {
                    Debug.LogError($"[Unidroid] init {mi.DeclaringType.FullName}.{mi.Name} failed: {e.InnerException ?? e}");
                    return false;
                }
            }
            return true;
        }

        static int Phase(RuntimeInitializeLoadType t)
        {
            switch (t.ToString())   // by name: older/newer Unity versions have different members
            {
                case "SubsystemRegistration": return 0;
                case "AfterAssembliesLoaded": return 1;
                case "BeforeSplashScreen": return 2;
                case "BeforeSceneLoad": return 3;
                default: return 4;
            }
        }
    }
}
#endif

namespace Unidroid
{
    /// <summary>Which DLLs of a game's Managed folder are engine/BCL (the runner has its own) rather than the game's code.</summary>
    public static class UnidroidGameLoaderNames
    {
        // IronPython's DLR dependencies are game-supplied libraries, not Unity's BCL.
        static bool IsDynamicLanguageRuntime(string n) =>
            n == "Microsoft.Dynamic" || n == "Microsoft.Scripting" || n == "Microsoft.Scripting.Metadata";

        // These game dependencies are absent from Unity's Android AOT profile.
        static bool IsGameFrameworkLibrary(string n) =>
            n == "Mono.Posix" || n == "System.Runtime.CompilerServices.Unsafe";

        public static bool IsEngineOrBcl(string n) => !IsGameFrameworkLibrary(n) && (
            n == "mscorlib" || n == "netstandard" || n == "System" || n.StartsWith("System.") || n.StartsWith("Mono.")
            || string.Equals(n, "I18N", System.StringComparison.OrdinalIgnoreCase)
            || string.Equals(n, "I18N.CJK", System.StringComparison.OrdinalIgnoreCase)
            || (n.StartsWith("Microsoft.") && !IsDynamicLanguageRuntime(n))
            || n == "UnityEngine" || (n.StartsWith("UnityEngine.") && n.EndsWith("Module")) || n == "UnityEngine.UI"
            || n.StartsWith("nunit") || n == "UnityEngine.TestRunner" || n == "Unity.MemoryProfiler"
            || n == "UnityEngine.SpatialTracking" || n.StartsWith("UnityEngine.XR") || n == "UnityEngine.Advertisements"
            || n == "UnityEngine.Purchasing" || n == "Unity.Analytics.DataPrivacy");
    }
}
