using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Reflection;
using System.Text;
using System.Text.RegularExpressions;
using System.Threading;
using Mono.Cecil;
using Mono.Cecil.Cil;
using UnityEngine;

namespace Unidroid.Compat.EngineBridge
{
    /// <summary>Loaded by the engine before the game's code: makes a game of another Unity version fit this engine.</summary>
    public sealed class EngineBridgeModule : ICompatibilityModule
    {
        Session session;

        public void Initialize()
        {
            var folder = Path.GetDirectoryName(UnidroidEnv.FilePath);
            PcWatch.Start(folder);
            var data = UnidroidEnv.M.gameData;
            var source = Session.VersionOf(Path.Combine(data, "globalgamemanagers"));
            Debug.Log("[Unidroid] engine bridge: game made with Unity " + (source ?? "?") + ", engine is " + Application.unityVersion);
            if (source != Application.unityVersion)
            {
                session = new Session(Path.Combine(data, "Managed"), Path.Combine(folder, "bridge"), Application.unityVersion + " " + Application.buildGUID + " " + UnidroidCompatibility.Fingerprint,   // the last one stands for the bridge itself, byte for byte
                    EngineNames(), Engine, m => Debug.Log("[Unidroid] engine bridge: " + m), Self(), Menus());
                session.Prepare();
                var generated = session.Generated;
                if (generated != null) { var made = Assembly.Load(generated); Hook(made); GameStart.Generated = made; }
                foreach (var extra in session.Extras) { Assembly.Load(Settings.Named(File.ReadAllBytes(extra))); Debug.Log("[Unidroid] engine bridge: loaded the game's own " + Path.GetFileNameWithoutExtension(extra)); }
            }
            PcLoop.Start(LoopsFolder); PcFiles.Start(); PcEncodings.Register();
            GameStart.Register();
        }

        static Dictionary<string, string> Renames() => (UnidroidEnv.M.assemblyRenames ?? new List<string>()).Select(r => r.Split('=')).Where(r => r.Length == 2).ToDictionary(r => r[0], r => r[1]);
        static string LoopsFolder => Path.Combine(Path.GetDirectoryName(UnidroidEnv.FilePath), "bridge", "loops");
        Defaults defaults;
        Defaults Settings => defaults ?? (defaults = new Defaults(Path.Combine(UnidroidEnv.M.gameData, "Managed"),
            Renames(), m => Debug.Log("[Unidroid] engine bridge: " + m)) { Machine = PcWays.Off("loops") ? null : LoopsFolder });
        public byte[] RewriteAssembly(string assemblyName, byte[] original)
        {
            return Settings.Settle(assemblyName, session == null ? original : session.Rewritten(assemblyName, original));
        }

        /// <summary>This DLL, to read which functions it brings for newer games.</summary>
        static byte[] Self()
        {
            foreach (var p in UnidroidCompatibility.Packs)
            {
                var f = Path.Combine(p.dir, typeof(Bridge).Assembly.GetName().Name + ".dll");
                if (File.Exists(f)) return File.ReadAllBytes(f);
            }
            throw new InvalidOperationException("The engine bridge can't find its own file");
        }

        /// <summary>The kinds of element the game's menus are made of, listed when the game was prepared.</summary>
        static string[] Menus() { var f = Path.Combine(UnidroidEnv.M.bundles, "elements.txt"); return File.Exists(f) ? File.ReadAllLines(f) : new string[0]; }

        static List<string> EngineNames()
        {
            var list = Resources.Load<TextAsset>("unidroid-aot/list");
            if (list == null) throw new InvalidOperationException("This engine doesn't carry its own class lists");
            return list.text.Split(new[] { '\n', '\r' }, StringSplitOptions.RemoveEmptyEntries).ToList();
        }
        static byte[] Engine(string name)
        {
            var t = Resources.Load<TextAsset>("unidroid-aot/" + name);
            if (t == null) return null;
            var b = t.bytes; Resources.UnloadAsset(t);
            return b;
        }

        static readonly HashSet<string> reported = new HashSet<string>();
        static void Hook(Assembly generated)
        {
            var t = generated.GetType("Unidroid.Bridged.Missing");
            if (t == null) return;
            Action<string> report = what => { lock (reported) if (reported.Count < 200 && reported.Add(what)) Debug.LogWarning("[Unidroid] not in this engine, skipped: " + what); };
            t.GetField("Handler").SetValue(null, report);
        }
    }

    /// <summary>
    /// The engine's patcher writes each DLL with Mono.Cecil, which looks up the enum behind every default value
    /// (void F(Mode m = Mode.Fast)) in the game's folder. It isn't found there once its DLL has been renamed or the
    /// bridge supplies it, and the whole game would stop, so those values are written in a form that needs no lookup.
    /// The patcher also doesn't rename what attributes say, so that is done here.
    /// </summary>
    public sealed class Defaults
    {
        readonly Folder folder; readonly Dictionary<string, string> renamed; readonly Action<string> log;
        public Defaults(string managed, Dictionary<string, string> renamed, Action<string> log) { folder = new Folder(managed, renamed); this.renamed = renamed; this.log = log; }

        public sealed class Folder : IAssemblyResolver
        {
            readonly string dir; readonly Dictionary<string, AssemblyDefinition> seen = new Dictionary<string, AssemblyDefinition>();
            readonly Dictionary<string, string> old = new Dictionary<string, string>();
            public Folder(string dir, Dictionary<string, string> renamed = null) { this.dir = dir; if (renamed != null) foreach (var r in renamed) old[r.Value] = r.Key; }
            public AssemblyDefinition Resolve(AssemblyNameReference name) => Resolve(name, null);
            public AssemblyDefinition Resolve(AssemblyNameReference name, ReaderParameters parameters)
            {
                if (seen.TryGetValue(name.Name, out var a)) return a;
                var f = Path.Combine(dir, (old.TryGetValue(name.Name, out var was) ? was : name.Name) + ".dll");
                if (File.Exists(f)) a = AssemblyDefinition.ReadAssembly(new MemoryStream(File.ReadAllBytes(f)), new ReaderParameters { AssemblyResolver = this });
                return seen[name.Name] = a;
            }
            public void Dispose() { }
        }

        /// <summary>The type Cecil would look up for a default value of type t, if it wouldn't find it.</summary>
        bool Lost(TypeReference t)
        {
            while (t is TypeSpecification s)
                t = s is GenericInstanceType g && g.ElementType.FullName == "System.Nullable`1" ? g.GenericArguments[0] : s.ElementType;
            if (t is TypeDefinition || t is GenericParameter || t.MetadataType != MetadataType.ValueType && t.MetadataType != MetadataType.Class) return false;
            var o = t; while (o.DeclaringType != null) o = o.DeclaringType;
            if (o.Scope is AssemblyNameReference a && renamed.ContainsKey(a.Name)) return true;
            try { return t.Resolve() == null; } catch (AssemblyResolutionException) { return true; }
        }
        /// <summary>A class named in an attribute, where the patcher puts it; null to leave it.</summary>
        TypeReference Moved(TypeReference t)
        {
            var o = t; while (o.DeclaringType != null) o = o.DeclaringType;
            if (t is TypeDefinition || !(o.Scope is AssemblyNameReference a)) return null;
            if (renamed.TryGetValue(a.Name, out var to)) return AttributeNames.At(t, new AssemblyNameReference(to, a.Version));
            if (a.Name != "netstandard") return null;   // the phone's is empty
            try { var home = o.Resolve()?.Module.Assembly.Name; return home == null || home.Name == a.Name ? null : AttributeNames.At(t, new AssemblyNameReference(home.Name, home.Version)); }
            catch (AssemblyResolutionException) { return null; }
        }
        /// <summary>A default value whose enum can't be found: Cecil refuses to write the DLL and the engine to load it.</summary>
        internal static int Constants(ModuleDefinition m, Func<TypeReference, bool> Lost, List<string> dropped)
        {
            int kept = 0;
            foreach (var t in m.GetTypes())
            {
                // a constant field: compilers copy its value, nothing ever reads the field, so a plain number will do
                foreach (var f in t.Fields)
                    if (f.HasConstant && f.Constant != null && Lost(f.FieldType)) { f.FieldType = Number(m, f.Constant) ?? f.FieldType; kept++; }
                foreach (var p in t.Properties) if (p.HasConstant && p.Constant != null && Lost(p.PropertyType)) { p.HasConstant = false; p.HasDefault = false; }
                foreach (var f in t.Methods)
                    foreach (var p in f.Parameters)
                    {
                        if (!p.HasConstant || p.Constant == null || !Lost(p.ParameterType)) continue;
                        if (Zero(p.Constant)) { p.Constant = null; kept++; }   // how C# itself writes "= default"
                        else { p.HasConstant = false; p.HasDefault = false; dropped.Add(t.FullName + "." + f.Name + "(" + p.Name + ")"); }
                    }
            }
            return kept;
        }

        /// <summary>
        /// Scripts in a DLL the engine doesn't know go by a spare name, which the engine's loader gives to the game's own DLLs. It
        /// skips those with a .NET name (Microsoft.Maps.Unity), so they get theirs here: everything that uses them asks for that one.
        /// </summary>
        public byte[] Named(byte[] dll)
        {
            string own = "?";
            try
            {
                using (var m = ModuleDefinition.ReadModule(new MemoryStream(dll), new ReaderParameters { AssemblyResolver = folder }))
                {
                    own = m.Assembly.Name.Name; string to; var used = m.AssemblyReferences.Where(r => renamed.ContainsKey(r.Name)).ToList();
                    if (used.Count == 0 && !renamed.ContainsKey(own)) return dll;
                    Constants(m, Lost, new List<string>()); AttributeNames.Fix(m, Bridge.Attributed(m, m.GetTypes().ToList()).ToList(), Moved);
                    foreach (var r in used) r.Name = renamed[r.Name];
                    if (renamed.TryGetValue(own, out to)) m.Assembly.Name.Name = to;
                    using (var o = new MemoryStream()) { Bridge.Save(m, o); return o.ToArray(); }
                }
            }
            catch (Exception e) { log(own + " keeps its own name, " + e.GetType().Name + ": " + e.Message); return dll; }   // only what uses it is missing then, not the whole game
        }

        static bool Zero(object v) => v is IConvertible && !(v is string) && Convert.ToDecimal(v is char c ? (int)c : v) == 0;

        public byte[] Settle(string name, byte[] dll)
        {
            try { return Settled(name, dll); }
            catch (Exception e) when (Machine != null)   // the loops only make a game faster: without them it still runs
            {
                log(name + ": loops stay as they are, " + e.GetType().Name + ": " + e.Message);
                var had = Machine; Machine = null; try { return Settled(name, dll); } finally { Machine = had; }
            }
        }
        byte[] Settled(string name, byte[] dll)
        {
            using (var m = ModuleDefinition.ReadModule(new MemoryStream(dll), new ReaderParameters { AssemblyResolver = folder }))
            {
                var dropped = new List<string>(); int kept = Constants(m, Lost, dropped);
                int asked = 0;
                foreach (var r in m.GetMemberReferences())
                    if (r is MethodReference f && f.Name == "Find" && f.DeclaringType.FullName == "UnityEngine.Shader") { f.DeclaringType = Own(m, "GameShaders"); asked++; }
                asked += PcWays.Apply(m, name, renamed.TryGetValue(name, out var now) ? now : name, log);
                asked += PcInherited.Apply(m) + PcStructs.Apply(m) + PcCalls.Apply(m, n => Own(m, n)) + Shielded(m) + Drawn(m) + Letters(m) + Fitted(m) + PcLibraries.Apply(m, n => Own(m, n), out var gone);
                asked += Loops(m, name);
                if (gone.Count > 0) log(name + ": calls into libraries only a PC has do nothing here: " + string.Join(", ", gone));
                var described = Bridge.Attributed(m, m.GetTypes().ToList()).ToList();
                int named = AttributeNames.Fix(m, described, Moved), inherited = AttributeNames.Inherited(described);
                if (inherited > 0) log(name + ": " + inherited + " attributes lose a setting the interpreter can't find (it belongs to their base class)");
                if (kept + dropped.Count + named + asked + inherited == 0) return dll;
                using (var o = new MemoryStream())
                {
                    Bridge.Save(m, o);
                    log(name + ": " + named + " class names in attributes renamed, " + kept + " default values written without their enum, " + asked + " calls fitted to the phone" + (dropped.Count == 0 ? "" : ", " + dropped.Count + " left out: " + string.Join(", ", dropped.Take(6))));
                    return o.ToArray();
                }
            }
        }
        /// <summary>
        /// An error in one of the game's start-up functions ([RuntimeInitializeOnLoadMethod]) is written to the log by
        /// Unity and the game goes on; the engine here would stop. So each is called through one that catches it.
        /// </summary>
        static int Shielded(ModuleDefinition m)
        {
            int n = 0;
            foreach (var t in m.GetTypes())
            {
                if (t.HasGenericParameters) continue;
                foreach (var f in t.Methods.ToList())
                {
                    var mark = f.HasCustomAttributes && f.IsStatic && f.HasBody && !f.HasParameters && !f.HasGenericParameters
                        ? f.CustomAttributes.FirstOrDefault(a => a.AttributeType.FullName == "UnityEngine.RuntimeInitializeOnLoadMethodAttribute") : null;
                    if (mark == null) continue;
                    var w = new MethodDefinition(f.Name + "$start", Mono.Cecil.MethodAttributes.Private | Mono.Cecil.MethodAttributes.Static | Mono.Cecil.MethodAttributes.HideBySig, m.TypeSystem.Void);
                    f.CustomAttributes.Remove(mark); w.CustomAttributes.Add(mark);
                    var error = new TypeReference("System", "Exception", m, m.TypeSystem.CoreLibrary);
                    var report = new MethodReference("Failed", m.TypeSystem.Void, Own(m, "GameErrors")); report.Parameters.Add(new ParameterDefinition(error));
                    var il = w.Body.GetILProcessor(); var end = il.Create(OpCodes.Ret); var caught = il.Create(OpCodes.Call, report);
                    il.Emit(OpCodes.Call, f);
                    if (f.ReturnType.MetadataType != MetadataType.Void) il.Emit(OpCodes.Pop);
                    il.Emit(OpCodes.Leave, end); il.Append(caught); il.Emit(OpCodes.Leave, end); il.Append(end);
                    w.Body.ExceptionHandlers.Add(new ExceptionHandler(ExceptionHandlerType.Catch) { TryStart = w.Body.Instructions[0], TryEnd = caught, HandlerStart = caught, HandlerEnd = end, CatchType = error });
                    t.Methods.Add(w); n++;
                }
            }
            return n;
        }
        /// <summary>
        /// Up to Unity 2019 everything drawn in a menu came with a CanvasRenderer, by a mark on the class Graphic. Since then
        /// Unity's own graphics carry the mark one by one and the rest get theirs when first drawn, which is too late for code
        /// that takes it for granted: the text cursor of TextMeshPro, and with it every field to type a name into.
        /// </summary>
        static int Drawn(ModuleDefinition m)
        {
            int n = 0; MethodReference mark = null; TypeReference renderer = null, type = null;
            foreach (var t in m.GetTypes())
            {
                if (t.BaseType == null || t.BaseType.FullName != "UnityEngine.UI.Graphic" && t.BaseType.FullName != "UnityEngine.UI.MaskableGraphic") continue;
                if (mark == null)
                {
                    type = new TypeReference("System", "Type", m, m.TypeSystem.CoreLibrary); renderer = new TypeReference("UnityEngine", "CanvasRenderer", m, Engine(m, "UnityEngine.UIModule"));
                    mark = new MethodReference(".ctor", m.TypeSystem.Void, new TypeReference("UnityEngine", "RequireComponent", m, Engine(m, "UnityEngine.CoreModule"))) { HasThis = true };
                    mark.Parameters.Add(new ParameterDefinition(type));
                }
                var a = new CustomAttribute(mark); a.ConstructorArguments.Add(new CustomAttributeArgument(type, renderer)); t.CustomAttributes.Add(a); n++;
            }
            return n;
        }
        /// <summary>
        /// TextMeshPro has the engine draw the letters it lacks and gets them as a list. In Unity 2018 that was exactly as long as
        /// there were letters; the engine's is longer, with nothing in the rest, and an older TextMeshPro stops there with an error.
        /// </summary>
        static int Letters(ModuleDefinition m)
        {
            int n = 0;
            foreach (var t in m.GetTypes()) foreach (var f in t.Methods)
            {
                if (!f.HasBody) continue;
                foreach (var i in f.Body.Instructions.ToList())
                    if (i.OpCode.Code == Code.Call && i.Operand is MethodReference c && c.Name == "TryAddGlyphsToTexture" && c.Parameters.Count > 0 && c.Parameters[c.Parameters.Count - 1].ParameterType is ByReferenceType list
                        && list.ElementType is ArrayType && i.Previous?.OpCode.OperandType is OperandType.ShortInlineVar or OperandType.InlineVar)
                    {
                        var real = new MethodReference("Drawn", m.TypeSystem.Void, Own(m, "PcFonts")); real.Parameters.Add(new ParameterDefinition(list));
                        var il = f.Body.GetILProcessor(); var again = il.Create(OpCodes.Nop); again.OpCode = i.Previous.OpCode; again.Operand = i.Previous.Operand;
                        il.InsertAfter(i, again); il.InsertAfter(again, il.Create(OpCodes.Call, real)); n++;
                    }
            }
            return n;
        }
        /// <summary>A function of the game that reads the screen's size and sets the size of letters or menus by it says so when it runs: see PcMonitor.</summary>
        static int Fitted(ModuleDefinition m)
        {
            if (m.Assembly.Name.Name.StartsWith("Unity", StringComparison.Ordinal)) return 0; int n = 0;
            foreach (var t in m.GetTypes()) foreach (var f in t.Methods)
            {
                if (!f.HasBody) continue; bool screen = false, sizes = false;
                foreach (var i in f.Body.Instructions) if (i.Operand is MethodReference c)
                {
                    if (c.DeclaringType.FullName == "UnityEngine.Screen") screen |= c.Name == "get_height" || c.Name == "get_width";
                    else sizes |= c.Name == "set_fontSize" || c.Name == "set_scaleFactor" || c.Name == "set_referenceResolution";
                }
                if (!screen || !sizes) continue;
                f.Body.GetILProcessor().InsertBefore(f.Body.Instructions[0], Instruction.Create(OpCodes.Call, new MethodReference("Itself", m.TypeSystem.Void, Own(m, "PcFits")))); n++;
            }
            return n;
        }
        /// <summary>Loops that only calculate become machine code; what loops.cpp needs for that is put into the folder [Machine].</summary>
        public string Machine;
        int Loops(ModuleDefinition m, string name)
        {
            if (Machine == null) return 0;
            var l = new PcLoops(new[] { m }); l.Plan(); if (l.Taken == 0) return 0;
            var file = name + "-" + m.Mvid.ToString("N").Substring(0, 8) + "-" + Bridge.Version + ".loops"; var written = l.Apply(m, PcLibraries.Kind(m, out var invoke), invoke, Own(m, "PcLoop"), file); if (written == null) return 0;
            Directory.CreateDirectory(Machine); File.WriteAllBytes(Path.Combine(Machine, file), written); log(name + ": " + l.Taken + " of " + l.Loops + " loops can be machine code"); return l.Taken;
        }
        static AssemblyNameReference Engine(ModuleDefinition m, string name)
        {
            var home = m.AssemblyReferences.FirstOrDefault(a => a.Name == name);
            if (home == null) m.AssemblyReferences.Add(home = new AssemblyNameReference(name, new Version(0, 0, 0, 0)));
            return home;
        }
        static TypeReference Own(ModuleDefinition m, string name)
        {
            var home = m.AssemblyReferences.FirstOrDefault(a => a.Name == "Unidroid.Compat.EngineBridge");
            if (home == null) m.AssemblyReferences.Add(home = new AssemblyNameReference("Unidroid.Compat.EngineBridge", new Version(1, 0, 0, 0)));
            return new TypeReference("Unidroid.Compat.EngineBridge", name, m, home);
        }
        static TypeReference Number(ModuleDefinition m, object v)
        {
            switch (v)
            {
                case int _: return m.TypeSystem.Int32; case uint _: return m.TypeSystem.UInt32; case byte _: return m.TypeSystem.Byte; case sbyte _: return m.TypeSystem.SByte;
                case short _: return m.TypeSystem.Int16; case ushort _: return m.TypeSystem.UInt16; case long _: return m.TypeSystem.Int64; case ulong _: return m.TypeSystem.UInt64;
                default: return null;
            }
        }
    }

    /// <summary>One game's bridged code: built once, kept beside its prepared files. Knows nothing of the running engine, so it can be tested on a PC.</summary>
    public sealed class Session
    {
        readonly string managed, dir, engineId; readonly List<string> engineNames; readonly Func<string, byte[]> engine; readonly Action<string> log; readonly byte[] answers; readonly string[] menus;
        readonly Dictionary<string, string> originals = new Dictionary<string, string>();   // DLL name -> hash of the file it was made from

        public Session(string managed, string cache, string engineId, IEnumerable<string> engineNames, Func<string, byte[]> engine, Action<string> log, byte[] answers = null, string[] menus = null)
        {
            this.answers = answers; this.menus = menus ?? new string[0];
            this.managed = managed; this.engineId = engineId; this.engineNames = engineNames.ToList(); this.engine = engine; this.log = log;
            var id = new StringBuilder("bridge " + Bridge.Version + "\n" + engineId + "\n");
            foreach (var f in new DirectoryInfo(managed).GetFiles("*.dll").OrderBy(f => f.Name, StringComparer.Ordinal))
                id.Append(f.Name).Append(' ').Append(f.Length).Append(' ').Append(f.LastWriteTimeUtc.Ticks).Append('\n');
            foreach (var m in this.menus) id.Append(m).Append('\n');
            dir = Path.Combine(cache, UnidroidCompatibility.Hash(Encoding.UTF8.GetBytes(id.ToString())).Substring(0, 20));
        }

        string Index => Path.Combine(dir, "index.txt");
        string GeneratedFile => Path.Combine(dir, Bridge.GeneratedName + ".dll");
        public byte[] Generated => File.Exists(GeneratedFile) ? File.ReadAllBytes(GeneratedFile) : null;

        /// <summary>
        /// .NET add-on libraries the game brings along (System.Memory, Microsoft.*, ...). The engine takes everything
        /// with such a name for its own and skips it, so the bridge loads the ones the engine lacks, in this order.
        /// </summary>
        public IEnumerable<string> Extras => File.Exists(ExtrasFile) ? File.ReadAllLines(ExtrasFile).Where(l => l.Length > 0).Select(n => Path.Combine(dir, "extra", n + ".dll")) : new string[0];
        string ExtrasFile => Path.Combine(dir, "extra.txt");

        /// <summary>"2019.4.20f1" from the head of a serialized file.</summary>
        public static string VersionOf(string file)
        {
            using (var s = File.OpenRead(file))
            {
                var b = new byte[256]; int n = s.Read(b, 0, b.Length);
                var m = Regex.Match(Encoding.ASCII.GetString(b, 0, n), @"\d+\.\d+\.\d+[abfp]\d+");
                return m.Success ? m.Value : null;
            }
        }

        public void Prepare()
        {
            if (!File.Exists(Index))
            {
                log("fitting the game's code to this engine (first start only)");
                // Cecil recurses deeply and the engine's main thread has a small stack
                Exception failed = null;
                var worker = new Thread(() => { try { Build(); } catch (Exception e) { failed = e; } }, 64 * 1024 * 1024);
                worker.Start(); worker.Join();
                if (failed != null) throw new InvalidOperationException("The game's code could not be fitted to this engine", failed);
            }
            foreach (var line in File.ReadAllLines(Index)) { var p = line.Split('|'); if (p.Length == 2) originals[p[0]] = p[1]; }
        }

        /// <summary>The engine's own libraries, the game's copies of engine code, the game's code, and framework DLLs that only forward names.</summary>
        void Build()
        {
            var clock = System.Diagnostics.Stopwatch.StartNew();
            var library = new Bridge.Library();
            var read = new ReaderParameters { AssemblyResolver = library };
            ModuleDefinition Read(byte[] b)
            {
                try { return b == null ? null : ModuleDefinition.ReadModule(new MemoryStream(b), read); }
                catch (BadImageFormatException) { return null; }   // a native DLL
            }
            var host = new List<ModuleDefinition>(); var framework = new List<ModuleDefinition>();
            foreach (var n in engineNames) { var m = Read(engine(n)); if (m != null) (n.StartsWith("Unity") ? host : framework).Add(m); }
            var have = new HashSet<string>(engineNames);
            var old = new List<ModuleDefinition>(); var facades = new List<ModuleDefinition>();
            var game = new List<ModuleDefinition>(); var hashes = new Dictionary<ModuleDefinition, string>();
            var files = Directory.GetFiles(managed, "*.dll").OrderBy(f => f, StringComparer.Ordinal)
                .Select(f => { var bytes = File.ReadAllBytes(f); return (name: Path.GetFileNameWithoutExtension(f), bytes, m: Read(bytes)); }).Where(f => f.m != null).ToList();
            var parts = Parts();
            foreach (var (name, bytes, m) in files)
            {
                bool mine = !UnidroidGameLoaderNames.IsEngineOrBcl(name) && !have.Contains(name) && !parts.Contains(name);
                if (mine) { game.Add(m); hashes[m] = UnidroidCompatibility.Hash(bytes); }
                else if (name.StartsWith("Unity")) old.Add(m);
                else facades.Add(m);
            }
            var extras = Needed(game, facades, framework, have);
            foreach (var m in extras) facades.Remove(m);
            game.InsertRange(0, extras);
            var bridge = new Bridge(host, old, game, facades, framework, library);
            if (answers != null) bridge.Answers = ModuleDefinition.ReadModule(new MemoryStream(answers), new ReaderParameters { AssemblyResolver = library });
            var staging = dir + ".part"; if (Directory.Exists(staging)) Directory.Delete(staging, true);
            Directory.CreateDirectory(staging);
            var index = new StringBuilder(); int changed = 0;
            foreach (var m in game)
            {
                var name = m.Assembly.Name.Name;
                bool different = bridge.Rewrite(m);
                if (different) Defaults.Constants(m, t => { if (t.IsPrimitive || t.MetadataType == MetadataType.String) return false; try { return t.Resolve() == null; } catch (AssemblyResolutionException) { return true; } }, new List<string>());
                if (extras.Contains(m))
                {
                    Directory.CreateDirectory(Path.Combine(staging, "extra"));
                    using (var o = File.Create(Path.Combine(staging, "extra", name + ".dll"))) bridge.Finish(m, o);
                    continue;
                }
                if (!different) continue;
                using (var o = File.Create(Path.Combine(staging, name + ".dll"))) bridge.Finish(m, o);
                index.Append(name).Append('|').Append(hashes[m]).Append('\n'); changed++;
            }
            bridge.Menus(menus);
            var generated = bridge.Generated();
            if (generated != null) File.WriteAllBytes(Path.Combine(staging, Bridge.GeneratedName + ".dll"), generated);
            File.WriteAllText(Path.Combine(staging, "extra.txt"), string.Join("\n", extras.Select(m => m.Assembly.Name.Name)));
            File.WriteAllText(Path.Combine(staging, "report.txt"), bridge.Result + "\n" + string.Join("\n", bridge.Result.Stubs) + "\n");
            File.WriteAllText(Path.Combine(staging, "index.txt"), index.ToString());
            if (Directory.Exists(dir)) Directory.Delete(dir, true);   // an unfinished one: it has no index
            Directory.Move(staging, dir);
            log(changed + " of " + (game.Count - extras.Count) + " game DLLs changed, " + extras.Count + " .NET add-ons loaded in " + clock.ElapsedMilliseconds + " ms; " + bridge.Result);
        }

        /// <summary>
        /// Since 6000.4 a part of the engine itself has a name like a package's (Unity.Scripting). The game's own list of
        /// DLLs says which are the engine's (2) and which came with the game (16).
        /// </summary>
        HashSet<string> Parts()
        {
            var parts = new HashSet<string>(); var list = Path.Combine(Path.GetDirectoryName(managed.TrimEnd('/')), "ScriptingAssemblies.json");
            if (!File.Exists(list)) return parts;
            var text = File.ReadAllText(list);
            string[] Items(string key) { var m = Regex.Match(text, "\"" + key + "\"\\s*:\\s*\\[([^\\]]*)\\]"); return m.Success ? m.Groups[1].Value.Split(',') : new string[0]; }
            var names = Items("names"); var kinds = Items("types");
            for (int k = 0; k < names.Length && k < kinds.Length; k++) if (kinds[k].Trim() == "2") parts.Add(Path.GetFileNameWithoutExtension(names[k].Trim().Trim('"')));
            return parts;
        }

        /// <summary>
        /// Part of desktop .NET itself (Windows.Forms, Web, ServiceModel...), not an add-on: Android has nothing under
        /// those, and one of them drags in all the others. They carry the framework's own version number.
        /// </summary>
        static bool Desktop(AssemblyNameDefinition n) =>
            (n.Version == new Version(4, 0, 0, 0) || n.Version == new Version(2, 0, 0, 0)) && (n.Name.StartsWith("System") || n.Name.StartsWith("Microsoft.")) && n.Name != "System.Data.DataSetExtensions" || n.Name == "Mono.WebBrowser";

        /// <summary>Of the DLLs with .NET names: those the game's code uses for classes the engine doesn't have, dependencies first.</summary>
        static List<ModuleDefinition> Needed(List<ModuleDefinition> game, List<ModuleDefinition> candidates, List<ModuleDefinition> framework, HashSet<string> have)
        {
            var known = new HashSet<string>(framework.SelectMany(m => m.Types).Where(t => t.IsPublic).Select(t => t.FullName));
            var real = candidates.Where(m => !have.Contains(m.Assembly.Name.Name) && !Desktop(m.Assembly.Name)).GroupBy(m => m.Assembly.Name.Name).ToDictionary(g => g.Key, g => g.First());
            var order = new List<ModuleDefinition>(); var seen = new HashSet<string>();
            void Visit(ModuleDefinition user)
            {
                foreach (var use in user.GetTypeReferences().Where(t => t.DeclaringType == null && t.Scope is AssemblyNameReference && !known.Contains(t.FullName)))
                {
                    // follow forwarders to the DLL that really has the class
                    var home = use.Scope.Name;
                    for (int i = 0; i < 6 && real.TryGetValue(home, out var f) && f.GetType(use.FullName) == null; i++)
                    {
                        var next = f.ExportedTypes.FirstOrDefault(e => e.FullName == use.FullName)?.Scope?.Name;
                        if (next == null || next == home) break;
                        home = next;
                    }
                    if (!real.TryGetValue(home, out var m) || m.GetType(use.FullName) == null || !seen.Add(home)) continue;
                    Visit(m); order.Add(m);
                }
            }
            foreach (var g in game) Visit(g);
            return order;
        }

        public byte[] Rewritten(string name, byte[] original)
        {
            if (!originals.TryGetValue(name, out var hash)) return original;
            if (UnidroidCompatibility.Hash(original) != hash)
                throw new InvalidOperationException("Another compatibility pack changes " + name + " too. Switch that pack off for this game: it was made for the game's own engine version");
            return File.ReadAllBytes(Path.Combine(dir, name + ".dll"));
        }
    }
}
