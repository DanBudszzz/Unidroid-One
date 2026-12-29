// Cecil is in the player only for version runners (they patch the game's DLLs on the phone);
// a per-game runner patches them in the editor.
#if UNITY_EDITOR || UNIDROID_HYBRIDCLR
using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using Mono.Cecil;
using Mono.Cecil.Cil;

namespace Unidroid
{
    /// <summary>
    /// Rewrites a PC game assembly so its code works on Android (at runner build time for a per-game runner,
    /// on the phone at first start for a version runner):
    ///  - calls to path/scene/Resources APIs go to the Unidroid shims (same signatures);
    ///  - [DllImport]s into Windows-only native libraries become stubs returning default values.
    /// IL2CPP has no JIT, so Harmony-style hooks aren't possible; rewriting the IL is.
    /// </summary>
    public static class AssemblyPatcher
    {
        /// <summary>(declaring type, method name) -> shim type. Overload is picked by matching parameters.</summary>
        static readonly Dictionary<(string, string), Type> Redirects = new Dictionary<(string, string), Type>
        {
            { ("System.IO.File", "Exists"), typeof(UnidroidFiles) },
            { ("System.IO.File", "ReadAllBytes"), typeof(UnidroidFiles) },
            { ("System.IO.File", "ReadAllText"), typeof(UnidroidFiles) },
            { ("System.IO.File", "ReadAllLines"), typeof(UnidroidFiles) },
            { ("System.IO.File", "OpenRead"), typeof(UnidroidFiles) },
            { ("System.IO.File", "Open"), typeof(UnidroidFiles) },
            { ("System.IO.FileStream", ".ctor"), typeof(UnidroidFiles) },
            { ("System.IO.Directory", "Exists"), typeof(UnidroidDirectories) },
            { ("System.IO.Directory", "GetFiles"), typeof(UnidroidDirectories) },
            { ("System.IO.Directory", "GetDirectories"), typeof(UnidroidDirectories) },
            { ("System.IO.Directory", "GetFileSystemEntries"), typeof(UnidroidDirectories) },
            { ("System.IO.Directory", "EnumerateFiles"), typeof(UnidroidDirectories) },
            { ("System.IO.Directory", "EnumerateDirectories"), typeof(UnidroidDirectories) },
            { ("System.IO.Directory", "EnumerateFileSystemEntries"), typeof(UnidroidDirectories) },
            { ("UnityEngine.Networking.UnityWebRequest", "Get"), typeof(UnidroidWebRequests) },
            { ("UnityEngine.AssetBundle", "LoadFromFileAsync"), typeof(UnidroidBundles) },
            { ("UnityEngine.Application", "get_streamingAssetsPath"), typeof(UnidroidPaths) },
            { ("UnityEngine.Application", "get_dataPath"), typeof(UnidroidPaths) },
            { ("UnityEngine.SceneManagement.SceneManager", "LoadScene"), typeof(UnidroidScenes) },
            { ("UnityEngine.SceneManagement.SceneManager", "LoadSceneAsync"), typeof(UnidroidScenes) },
            { ("UnityEngine.Resources", "Load"), typeof(UnidroidResources) },
            { ("UnityEngine.Resources", "LoadAll"), typeof(UnidroidResources) },
            { ("UnityEngine.Resources", "LoadAsync"), typeof(UnidroidResources) },
            // game scenes live in the runner's host scene: answer name/index questions with the game's own
            // a bundle that's already open is handed back instead of failing ("another AssetBundle with the same files")
            { ("UnityEngine.AssetBundle", "LoadFromStream"), typeof(UnidroidBundles) },
            { ("UnityEngine.AssetBundle", "LoadFromFile"), typeof(UnidroidBundles) },
            { ("UnityEngine.SceneManagement.SceneManager", "GetSceneByName"), typeof(UnidroidScenes) },
            { ("UnityEngine.SceneManagement.SceneManager", "GetSceneByPath"), typeof(UnidroidScenes) },
            { ("UnityEngine.SceneManagement.SceneManager", "GetSceneByBuildIndex"), typeof(UnidroidScenes) },
            { ("UnityEngine.SceneManagement.SceneManager", "SetActiveScene"), typeof(UnidroidScenes) },
            { ("UnityEngine.SceneManagement.SceneManager", "UnloadSceneAsync"), typeof(UnidroidScenes) },
            { ("UnityEngine.SceneManagement.Scene", "get_name"), typeof(UnidroidScenes) },
            { ("UnityEngine.SceneManagement.Scene", "get_path"), typeof(UnidroidScenes) },
            { ("UnityEngine.SceneManagement.Scene", "get_buildIndex"), typeof(UnidroidScenes) },
            // IL2CPP can't hand instance-method delegates to native code (Steamworks.NET's callbacks do that);
            // the natives are stubbed anyway, so nothing ever calls these pointers
            { ("System.Runtime.InteropServices.Marshal", "GetFunctionPointerForDelegate"), typeof(UnidroidInterop) },
            // PC settings code: the phone reports no PC-sized resolutions (empty selector -> IndexOutOfRange),
            // and a saved PC window size must not shrink the phone's screen
            { ("UnityEngine.Screen", "get_resolutions"), typeof(UnidroidScreen) },
            { ("UnityEngine.Screen", "SetResolution"), typeof(UnidroidScreen) },
            // phones report pseudo "joysticks" (e.g. "Virtual"); the game then switches to gamepad mode and ignores taps
            { ("UnityEngine.Input", "GetJoystickNames"), typeof(UnidroidInput) },
            // shaders by name and material properties go through the runner, so patches can map a game's PC-only
            // shader onto a runner shader (and its property names) the moment the game uses it
            { ("UnityEngine.Shader", "Find"), typeof(UnidroidMaterials) },
            { ("UnityEngine.Material", "SetFloat"), typeof(UnidroidMaterials) },
            { ("UnityEngine.Material", "SetInt"), typeof(UnidroidMaterials) },
            { ("UnityEngine.Material", "SetColor"), typeof(UnidroidMaterials) },
            { ("UnityEngine.Material", "SetVector"), typeof(UnidroidMaterials) },
            { ("UnityEngine.Material", "SetTexture"), typeof(UnidroidMaterials) },
            { ("UnityEngine.Material", "EnableKeyword"), typeof(UnidroidMaterials) },
            { ("UnityEngine.Material", "DisableKeyword"), typeof(UnidroidMaterials) },
        };

        public class Report { public int Redirected; public int Stubbed; public int Hooked; public List<string> Notes = new List<string>(); }

        /// <summary>
        /// Resolves references only from the game's Managed folder. Cecil's default resolver probes the
        /// Mono GAC, which doesn't exist under IL2CPP and throws "Path is empty".
        /// </summary>
        public class FolderResolver : IAssemblyResolver
        {
            readonly string dir;
            readonly Dictionary<string, AssemblyDefinition> cache = new Dictionary<string, AssemblyDefinition>();
            public FolderResolver(string dir) { this.dir = dir; }
            public AssemblyDefinition Resolve(AssemblyNameReference name) => Resolve(name, new ReaderParameters { AssemblyResolver = this });
            public AssemblyDefinition Resolve(AssemblyNameReference name, ReaderParameters parameters)
            {
                if (cache.TryGetValue(name.Name, out var a)) return a;
                var f = Path.Combine(dir ?? "", name.Name + ".dll");
                if (!File.Exists(f)) throw new AssemblyResolutionException(name);
                a = AssemblyDefinition.ReadAssembly(new MemoryStream(File.ReadAllBytes(f)), new ReaderParameters { AssemblyResolver = this, ReadingMode = ReadingMode.Deferred });
                cache[name.Name] = a;
                return a;
            }
            public void Dispose() { foreach (var a in cache.Values) a.Dispose(); cache.Clear(); }
        }

        /// <summary>
        /// Patch hooks: every hookable game method starts with
        ///   if (UnidroidHooks.Active[id] && UnidroidHooks.Run(id, this, args, out r)) return r;
        /// Active[] is all false unless a patch (patch.lua, loaded at run time) targets that method, so
        /// unpatched code pays one array read. Ids are global across assemblies; HookMap lists them
        /// (written to Resources/unidroid-hooks.txt so the runner can find methods by name).
        /// </summary>
        /// <summary>Progress lines (the version runner logs them: a crash on the phone then shows the step).</summary>
        public static Action<string> Trace;

        public static int NextHookId;
        public static readonly List<string> HookMap = new List<string>();

        static bool Hookable(TypeDefinition t, MethodDefinition m)
        {
            if (!m.HasBody || m.Body.Instructions.Count == 0 || m.IsConstructor || m.HasGenericParameters) return false;
            if (m.CallingConvention == MethodCallingConvention.VarArg) return false;
            for (var c = t; c != null; c = c.DeclaringType) if (c.HasGenericParameters) return false;
            if (t.IsValueType && !m.IsStatic) return false;   // "this" is a reference to the struct
            bool Bad(TypeReference r) => r.IsByReference || r.IsPointer || r.IsFunctionPointer || r.ContainsGenericParameter
                || r.IsRequiredModifier || r.FullName == "System.TypedReference" || r.FullName == "System.ArgIterator" || r.FullName == "System.RuntimeArgumentHandle";
            if (Bad(m.ReturnType)) return false;
            foreach (var p in m.Parameters) if (Bad(p.ParameterType)) return false;
            return true;
        }

        static void InjectHook(ModuleDefinition module, MethodDefinition m, int id, FieldReference active, MethodReference run)
        {
            var body = m.Body;
            var il = body.GetILProcessor();
            var first = body.Instructions[0];
            var obj = module.TypeSystem.Object;
            var res = new VariableDefinition(obj);
            body.Variables.Add(res);
            body.InitLocals = true;
            var seq = new List<Instruction>
            {
                il.Create(OpCodes.Ldsfld, active), il.Create(OpCodes.Ldc_I4, id), il.Create(OpCodes.Ldelem_U1), il.Create(OpCodes.Brfalse, first),
                il.Create(OpCodes.Ldc_I4, id), m.IsStatic ? il.Create(OpCodes.Ldnull) : il.Create(OpCodes.Ldarg_0),
                il.Create(OpCodes.Ldc_I4, m.Parameters.Count), il.Create(OpCodes.Newarr, obj),
            };
            for (int i = 0; i < m.Parameters.Count; i++)
            {
                var p = m.Parameters[i];
                seq.Add(il.Create(OpCodes.Dup));
                seq.Add(il.Create(OpCodes.Ldc_I4, i));
                seq.Add(il.Create(OpCodes.Ldarg, p));
                if (p.ParameterType.IsValueType) seq.Add(il.Create(OpCodes.Box, p.ParameterType));
                seq.Add(il.Create(OpCodes.Stelem_Ref));
            }
            seq.Add(il.Create(OpCodes.Ldloca, res));
            seq.Add(il.Create(OpCodes.Call, run));
            seq.Add(il.Create(OpCodes.Brfalse, first));
            if (m.ReturnType.MetadataType != MetadataType.Void)
            {
                seq.Add(il.Create(OpCodes.Ldloc, res));
                seq.Add(il.Create(OpCodes.Unbox_Any, m.ReturnType));
            }
            seq.Add(il.Create(OpCodes.Ret));
            foreach (var ins in seq) il.InsertBefore(first, ins);
        }

        static string ReflectionName(TypeReference t) => t.FullName.Replace('/', '+');

        /// <param name="renames">assembly name -> new name, applied to this assembly and to its references
        /// (a version runner can only bind scripts of assembly names it was built with)</param>
        public static byte[] Patch(byte[] dll, ICollection<string> nativeLibsToStub, Report report, string managedDir = null, bool hooks = false,
                                   IDictionary<string, string> renames = null)
        {
            // Deferred: custom attributes are copied as raw blobs on write, never decoded (decoding needs resolution).
            var resolver = new FolderResolver(managedDir);
            var asm = AssemblyDefinition.ReadAssembly(new MemoryStream(dll), new ReaderParameters { ReadingMode = ReadingMode.Deferred, AssemblyResolver = resolver });
            var module = asm.MainModule;
            if (CatSystemCompatibility.RepairMultiValue(module)) report.Notes.Add("CatSystem MultiValue reference union aligned and separated for ARM64");
            Trace?.Invoke($"  read {asm.Name.Name}: {module.Types.Count} types");
            int moved = RetargetEngineTypes(module);
            if (moved > 0) { report.Notes.Add($"{moved} engine types re-pointed"); Trace?.Invoke($"  {moved} engine types re-pointed to where this Unity version has them"); }
            // the rename itself happens last: references must still resolve by their old names while patching
            string finalName = asm.Name.Name;
            if (renames != null && renames.TryGetValue(finalName, out var renamed)) finalName = renamed;
            var imported = new Dictionary<string, MethodReference>();

            foreach (var type in module.GetTypes())
            foreach (var method in type.Methods)
            {
                if (method.IsPInvokeImpl && method.PInvokeInfo != null && ShouldStub(method.PInvokeInfo.Module.Name, nativeLibsToStub))
                {
                    StubBody(method);
                    report.Stubbed++;
                    continue;
                }
                if (method.HasBody && IsDeadNativeGlue(type, method))
                {
                    StubBody(method);
                    report.Stubbed++;
                    continue;
                }
                if (!method.HasBody) continue;
                foreach (var ins in method.Body.Instructions)
                {
                    if (ins.OpCode != OpCodes.Call && ins.OpCode != OpCodes.Callvirt && ins.OpCode != OpCodes.Newobj) continue;
                    var target = ins.Operand as MethodReference;
                    if (target == null) continue;
                    var generic = target as GenericInstanceMethod;
                    var element = generic != null ? generic.ElementMethod : target;
                    // A base constructor call consumes an existing this reference;
                    // only newobj has the stack contract of a static factory.
                    if (element.Name == ".ctor" && ins.OpCode != OpCodes.Newobj) continue;
                    if (!Redirects.TryGetValue((element.DeclaringType.FullName, element.Name), out var shimType)) continue;
                    Trace?.Invoke($"  redirect {element.DeclaringType.Name}.{element.Name} in {type.Name}.{method.Name}");
                    MethodReference shimRef;
                    if (element.HasGenericParameters)
                    {
                        // Generic shims mirror the engine method's signature exactly; build the reference from the
                        // call's own signature. Reflecting over a generic method definition (what Cecil's
                        // reflection importer does) crashes under IL2CPP on the phone.
                        var key = "generic " + shimType.FullName + "::" + element.FullName;
                        if (!imported.TryGetValue(key, out shimRef)) imported[key] = shimRef = CloneAsShim(module, element, shimType);
                    }
                    else
                    {
                        var shim = FindShim(shimType, element);
                        if (shim == null) { report.Notes.Add($"no shim for {element.FullName}"); continue; }
                        var key = shimType.FullName + " " + shim;   // File.Exists and Directory.Exists look the same otherwise
                        if (!imported.TryGetValue(key, out shimRef)) imported[key] = shimRef = module.ImportReference(shim);
                    }
                    if (generic != null)
                    {
                        var gi = new GenericInstanceMethod(shimRef);
                        foreach (var a in generic.GenericArguments) gi.GenericArguments.Add(a);
                        ins.Operand = gi;
                    }
                    else ins.Operand = shimRef;
                    ins.OpCode = OpCodes.Call;
                    report.Redirected++;
                }
            }
            Trace?.Invoke($"  redirects done ({report.Redirected}), stubs {report.Stubbed}");
            if (hooks)
            {
                var active = module.ImportReference(typeof(UnidroidHooks).GetField(nameof(UnidroidHooks.Active)));
                var run = module.ImportReference(typeof(UnidroidHooks).GetMethod(nameof(UnidroidHooks.Run)));
                foreach (var type in module.GetTypes())
                foreach (var method in type.Methods)
                {
                    if (!Hookable(type, method)) continue;
                    if (NextHookId >= UnidroidHooks.Capacity) { report.Notes.Add("hook capacity reached"); break; }
                    int id = NextHookId++;
                    try { InjectHook(module, method, id, active, run); }
                    catch (Exception e) { report.Notes.Add($"hook {method.FullName}: {e.Message}"); continue; }
                    HookMap.Add(string.Join("\t", id.ToString(), finalName, ReflectionName(type), method.Name,
                        method.IsStatic ? "1" : "0", string.Join(",", method.Parameters.Select(p => p.ParameterType.Name))));
                    report.Hooked++;
                }
            }
            // GetTypeReferences enumerates input metadata, not references added
            // by hook injection. Removing netstandard before injection leaves a
            // detached TypeSystem scope whose old token can name a Unity module.
            // Materialize injected references before the final facade pass.
            using (var staged = new MemoryStream())
            {
                asm.Write(staged);
                staged.Position = 0;
                using (var finished = AssemblyDefinition.ReadAssembly(staged,
                    new ReaderParameters { ReadingMode = ReadingMode.Deferred, AssemblyResolver = resolver }))
                {
                    module = finished.MainModule;
                    int retargeted = RetargetNetstandard(module, managedDir);
                    if (retargeted > 0) report.Notes.Add($"{retargeted} framework facade types re-pointed after injection");
                    foreach (var tr in module.GetTypeReferences())
                        if (tr.Namespace == "System" && tr.Scope is AssemblyNameReference scope && scope.Name.StartsWith("UnityEngine"))
                            throw new InvalidOperationException($"Invalid framework type scope: {tr.FullName} -> {scope.Name}");
                    if (renames != null && renames.Count > 0)
                    {
                        if (finalName != finished.Name.Name) { report.Notes.Add($"renamed {finished.Name.Name} -> {finalName}"); finished.Name.Name = finalName; }
                        foreach (var r in module.AssemblyReferences)
                            if (renames.TryGetValue(r.Name, out var to)) r.Name = to;
                    }
                    using (var output = new MemoryStream())
                    {
                        finished.Write(output);
                        Trace?.Invoke($"  written ({output.Length / 1024} KB), framework scopes validated");
                        asm.Dispose();
                        resolver.Dispose();
                        return output.ToArray();
                    }
                }
            }
        }

        /// <summary>
        /// Managed glue for PC-only natives that can't run under IL2CPP. Steamworks.NET's callback objects copy a
        /// table of instance-method delegates into native memory ("IL2CPP does not support marshaling delegates
        /// that point to instance methods"), then register, dispatch and free them, each step assuming the one
        /// before worked; the game sets them up in its start code even when Steam isn't running. The natives
        /// are stubbed, so the callbacks could never fire: everything but construction becomes a no-op, and
        /// the game gets callback objects that simply never call back.
        /// </summary>
        static bool IsDeadNativeGlue(TypeDefinition type, MethodDefinition method)
        {
            var t = type;
            while (t.DeclaringType != null) t = t.DeclaringType;   // nested helpers too
            if (t.Namespace != "Steamworks" || (t.Name != "Callback`1" && t.Name != "CallResult`1")) return false;
            return !method.IsConstructor && method.Name != "Create" && !method.IsAbstract;
        }

        static bool ShouldStub(string lib, ICollection<string> list)
        {
            var l = lib.ToLowerInvariant();
            if (list.Any(x => string.Equals(x, lib, StringComparison.OrdinalIgnoreCase))) return true;
            // Windows/Steam/console libraries never exist on Android.
            return l.EndsWith(".dll") || l.Contains("steam") || l.Contains("appticket") || l.Contains("kernel32") || l.Contains("user32") || l.Contains("galaxy") || l.Contains("discord");
        }

        /// <summary>
        /// Version runner: the runner's own engine, full type name -> assembly ("UnityEngine.Input" ->
        /// "UnityEngine.InputLegacyModule"). Null in the editor (a per-game runner has the game's own version).
        /// </summary>
        public static Func<string, string> EngineTypeHome;

        /// <summary>
        /// A game made with an older Unity names the engine module a class lived in back then; newer versions
        /// moved some (Input and Touch went from CoreModule to InputLegacyModule in 2019) or renamed them
        /// (UnityEngine.Experimental.Rendering.X became UnityEngine.Rendering.X). Point each reference at where
        /// the runner's engine has the class.
        /// </summary>
        public static int RetargetEngineTypes(ModuleDefinition module)
        {
            if (EngineTypeHome == null) return 0;
            int n = 0;
            foreach (var tr in module.GetTypeReferences().ToList())
            {
                if (tr.DeclaringType != null || !(tr.Scope is AssemblyNameReference a) || !a.Name.StartsWith("UnityEngine")) continue;
                var home = EngineTypeHome(tr.FullName);
                if (home == null && tr.Namespace.StartsWith("UnityEngine.Experimental.Rendering"))
                {
                    var ns = "UnityEngine.Rendering" + tr.Namespace.Substring("UnityEngine.Experimental.Rendering".Length);
                    home = EngineTypeHome(ns + "." + tr.Name);
                    if (home != null) tr.Namespace = ns;
                }
                if (home == null || home == a.Name) continue;
                var r = module.AssemblyReferences.FirstOrDefault(x => x.Name == home);
                if (r == null) { r = new AssemblyNameReference(home, new Version(0, 0, 0, 0)); module.AssemblyReferences.Add(r); }
                tr.Scope = r;
                n++;
            }
            return n;
        }

        static readonly Dictionary<string, Dictionary<string, AssemblyNameReference>> forwardCache = new Dictionary<string, Dictionary<string, AssemblyNameReference>>();

        // Lazy signature decoding may use TypeSystem's own primitive references,
        // which are separate from entries enumerated by GetTypeReferences().
        static IEnumerable<TypeReference> CoreTypes(ModuleDefinition m) => new[]
        {
            m.TypeSystem.Object, m.TypeSystem.Void, m.TypeSystem.Boolean, m.TypeSystem.Char,
            m.TypeSystem.SByte, m.TypeSystem.Byte, m.TypeSystem.Int16, m.TypeSystem.UInt16,
            m.TypeSystem.Int32, m.TypeSystem.UInt32, m.TypeSystem.Int64, m.TypeSystem.UInt64,
            m.TypeSystem.Single, m.TypeSystem.Double, m.TypeSystem.String,
            m.TypeSystem.IntPtr, m.TypeSystem.UIntPtr, m.TypeSystem.TypedReference,
        };

        /// <summary>
        /// IL2CPP removes facade DLLs such as netstandard and System.Runtime after resolving their
        /// type forwarders. Interpreted DLLs must reference the real BCL assemblies instead.
        /// Only assemblies containing forwarders and no implemented types qualify as facades.
        /// </summary>
        public static int RetargetNetstandard(ModuleDefinition module, string managedDir)
        {
            if (managedDir == null) return 0;
            var facades = new Dictionary<string, Dictionary<string, AssemblyNameReference>>();
            var pending = new Queue<string>(module.AssemblyReferences.Select(r => r.Name));
            var visited = new HashSet<string>();
            while (pending.Count > 0)
            {
                var name = pending.Dequeue();
                if (!visited.Add(name) || (name != "netstandard" && !name.StartsWith("System."))) continue;
                var file = Path.Combine(managedDir, name + ".dll");
                if (!forwardCache.TryGetValue(file, out var map))
                {
                    map = new Dictionary<string, AssemblyNameReference>();
                    if (File.Exists(file))
                        using (var facade = ModuleDefinition.ReadModule(new MemoryStream(File.ReadAllBytes(file))))
                            if (facade.Types.All(t => t.Name == "<Module>"))
                                foreach (var et in facade.ExportedTypes)
                                    if (et.IsForwarder && et.Scope is AssemblyNameReference target && et.DeclaringType == null)
                                        map[et.FullName] = target;
                    forwardCache[file] = map;
                }
                if (map.Count == 0) continue;
                facades[name] = map;
                foreach (var target in map.Values) pending.Enqueue(target.Name);
            }
            int n = 0;
            foreach (var tr in module.GetTypeReferences().Concat(CoreTypes(module)).Distinct().ToList())
            {
                if (tr.DeclaringType != null || !(tr.Scope is AssemblyNameReference scope)) continue;
                var seen = new HashSet<string>();
                while (seen.Add(scope.Name) && facades.TryGetValue(scope.Name, out var map)
                    && map.TryGetValue(tr.FullName, out var target))
                {
                    var reference = module.AssemblyReferences.FirstOrDefault(r => r.Name == target.Name);
                    if (reference == null)
                    {
                        reference = new AssemblyNameReference(target.Name, target.Version)
                            { PublicKeyToken = target.PublicKeyToken, Culture = target.Culture };
                        module.AssemblyReferences.Add(reference);
                    }
                    tr.Scope = scope = reference;
                    n++;
                }
            }
            // HybridCLR recursively loads every AssemblyRef, including unused ones. Remove a facade
            // reference only once neither a type reference nor an exported type still names it.
            // Cached TypeSystem entries that were never emitted (e.g. TypedReference
            // in protobuf-net) are not dependencies. Counting them keeps an unused
            // System.Runtime facade which HybridCLR then cannot resolve after stripping.
            var used = new HashSet<string>(module.GetTypeReferences().Select(t => t.Scope)
                .Concat(module.ExportedTypes.Select(t => t.Scope)).OfType<AssemblyNameReference>().Select(r => r.Name));
            foreach (var reference in module.AssemblyReferences.ToList())
                if (facades.ContainsKey(reference.Name) && !used.Contains(reference.Name)) module.AssemblyReferences.Remove(reference);
            return n;
        }

        /// <summary>
        /// A reference to shimType's static method with the original's name, generic parameters and signature
        /// (an instance method's "this" becomes the first parameter).
        /// </summary>
        static MethodReference CloneAsShim(ModuleDefinition module, MethodReference original, Type shimType)
        {
            var mr = new MethodReference(original.Name, module.TypeSystem.Void, module.ImportReference(shimType)) { HasThis = false };
            foreach (var gp in original.GenericParameters) mr.GenericParameters.Add(new GenericParameter(gp.Name, mr));
            mr.ReturnType = MapGeneric(original.ReturnType, mr);
            if (original.HasThis) mr.Parameters.Add(new ParameterDefinition(original.DeclaringType));
            foreach (var p in original.Parameters) mr.Parameters.Add(new ParameterDefinition(MapGeneric(p.ParameterType, mr)));
            return mr;
        }

        /// <summary>The original's method generic parameters (T, T[], List&lt;T&gt;...) re-pointed at the clone's.</summary>
        static TypeReference MapGeneric(TypeReference t, MethodReference owner)
        {
            if (t is GenericParameter g && g.Type == GenericParameterType.Method) return owner.GenericParameters[g.Position];
            if (t is ArrayType at) return new ArrayType(MapGeneric(at.ElementType, owner), at.Rank);
            if (t is ByReferenceType br) return new ByReferenceType(MapGeneric(br.ElementType, owner));
            if (t is GenericInstanceType gi)
            {
                var n = new GenericInstanceType(gi.ElementType);
                foreach (var a in gi.GenericArguments) n.GenericArguments.Add(MapGeneric(a, owner));
                return n;
            }
            return t;
        }

        /// <summary>Same name, same parameter types (by full name), same generic arity, static.</summary>
        static System.Reflection.MethodInfo FindShim(Type shimType, MethodReference original)
        {
            foreach (var m in shimType.GetMethods(System.Reflection.BindingFlags.Public | System.Reflection.BindingFlags.Static))
            {
                if (m.Name != (original.Name == ".ctor" && original.DeclaringType.FullName == "System.IO.FileStream" ? "Create" : original.Name)) continue;
                if (m.IsGenericMethodDefinition != original.HasGenericParameters) continue;
                if (m.IsGenericMethodDefinition && m.GetGenericArguments().Length != original.GenericParameters.Count) continue;
                var ps = m.GetParameters();
                // an instance method becomes a static one taking "this" first (by ref for structs)
                int self = original.HasThis && original.Name != ".ctor" ? 1 : 0;   // a constructor is called without one
                if (ps.Length != original.Parameters.Count + self) continue;
                bool ok = true;
                if (self == 1)
                {
                    var t = ps[0].ParameterType;
                    var decl = original.DeclaringType.FullName;
                    ok = t.IsByRef ? t.GetElementType().FullName == decl : t.FullName == decl;
                }
                for (int i = 0; i < original.Parameters.Count && ok; i++)
                {
                    var want = original.Parameters[i].ParameterType;
                    var have = ps[i + self].ParameterType;
                    ok = want.IsGenericParameter ? have.IsGenericParameter : (have.FullName ?? have.Name) == want.FullName;
                }
                if (ok) return m;
            }
            return null;
        }

        /// <summary>Turns a P/Invoke into a managed method that returns the default value.</summary>
        public static void StubBody(MethodDefinition m)
        {
            // order matters: Cecil's PInvokeInfo setter turns IsPInvokeImpl back on
            m.PInvokeInfo = null;
            m.IsPInvokeImpl = false;
            m.IsPreserveSig = false;
            if (m.MethodReturnType.HasMarshalInfo) m.MethodReturnType.MarshalInfo = null;
            foreach (var p in m.Parameters) if (p.HasMarshalInfo) p.MarshalInfo = null;
            m.ImplAttributes = MethodImplAttributes.IL | MethodImplAttributes.Managed;
            m.Body = new MethodBody(m);
            var il = m.Body.GetILProcessor();
            // out/ref parameters: leave them as they are (callers get zeroed locals)
            var rt = m.ReturnType;
            if (rt.MetadataType == MetadataType.Void) { il.Emit(OpCodes.Ret); return; }
            if (rt.IsValueType || rt.IsGenericParameter)
            {
                var v = new VariableDefinition(rt);
                m.Body.Variables.Add(v);
                m.Body.InitLocals = true;
                il.Emit(OpCodes.Ldloca, v);
                il.Emit(OpCodes.Initobj, rt);
                il.Emit(OpCodes.Ldloc, v);
            }
            else il.Emit(OpCodes.Ldnull);
            il.Emit(OpCodes.Ret);
        }
    }
}
#endif
