using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Linq;
using System.Reflection;
using Mono.Cecil;
using Mono.Cecil.Cil;

namespace Unidroid.Compat.EngineBridge
{
    /// <summary>What games ask Windows itself for and any system can answer. Same names, same parameters.</summary>
    public static class PcNative
    {
        public static bool QueryPerformanceCounter(out long count) { count = Stopwatch.GetTimestamp(); return true; }
        public static bool QueryPerformanceFrequency(out long frequency) { frequency = Stopwatch.Frequency; return true; }
        public static uint GetTickCount() => (uint)Environment.TickCount;
        public static ulong GetTickCount64() => (ulong)(Stopwatch.GetTimestamp() / (Stopwatch.Frequency / 1000));
        public static uint timeGetTime() => (uint)Environment.TickCount;
        public static uint GetCurrentThreadId() => (uint)System.Threading.Thread.CurrentThread.ManagedThreadId;
        public static void Sleep(uint milliseconds) => System.Threading.Thread.Sleep((int)milliseconds);
        public static void Sleep(int milliseconds) => System.Threading.Thread.Sleep(milliseconds);
        /// <summary>"The specified procedure could not be found", as a program without its DLLs gets it.</summary>
        public static uint GetLastError() => 127;

        static readonly Dictionary<string, object> functions = new Dictionary<string, object>();
        /// <summary>
        /// A function of a library the app has its own version of (GameLibraries in the app), as something the game's code can call;
        /// null without it. The interpreter can't call machine code by itself. The engine can, through kinds of functions it was
        /// built with, and one of those takes four numbers or addresses and returns one.
        /// </summary>
        public static object Function(string library, string name)
        {
            if (functions.TryGetValue(name, out var known)) return known;
            long at = Find(library, name); object f = null;
            if (at != 0) f = System.Runtime.InteropServices.Marshal.GetDelegateForFunctionPointer((IntPtr)at, Type.GetType("Mono.Unity.UnityTls+unitytls_interface_struct+unitytls_tlsctx_read_t, System", true));
            return functions[name] = f;
        }
        /// <summary>Where such a function is; -1 if it isn't there, so that it is looked for only once.</summary>
        public static long Address(string library, string name) { var at = Find(library, name); return at == 0 ? -1 : at; }

        static readonly Dictionary<string, IntPtr> wide = new Dictionary<string, IntPtr>(), narrow = new Dictionary<string, IntPtr>();
        static readonly IntPtr[] passing = new IntPtr[64]; static int passed;
        /// <summary>A text as such a function reads it: characters of two bytes or UTF-8, with a zero at the end. Names come again and again and are kept; the rest lives for the next 64 calls.</summary>
        public static IntPtr Text(string s, bool two)
        {
            if (s == null) return IntPtr.Zero;
            lock (passing)
            {
                var kept = two ? wide : narrow; if (kept.TryGetValue(s, out var at)) return at;
                var bytes = (two ? System.Text.Encoding.Unicode : System.Text.Encoding.UTF8).GetBytes(s + "\0");
                at = System.Runtime.InteropServices.Marshal.AllocHGlobal(bytes.Length); System.Runtime.InteropServices.Marshal.Copy(bytes, 0, at, bytes.Length);
                if (s.Length <= 100 && kept.Count < 4000) kept[s] = at;
                else { int i = passed++ & 63; if (passing[i] != IntPtr.Zero) System.Runtime.InteropServices.Marshal.FreeHGlobal(passing[i]); passing[i] = at; }
                return at;
            }
        }

        static readonly HashSet<string> told = new HashSet<string>();
        static long Find(string library, string name)
        {
            long at = 0;
            try { using (var app = new UnityEngine.AndroidJavaClass("dev.unidroid.runtime.GameLibraries")) at = app.CallStatic<long>("address", library, name); }
            catch (Exception e) { if (told.Add(library)) UnityEngine.Debug.LogWarning("[Unidroid] engine bridge: no " + library + " in this app: " + e.Message); }
            if (at != 0 && told.Add(library)) UnityEngine.Debug.Log("[Unidroid] engine bridge: a library of the game is replaced by " + library);
            return at;
        }
    }

    /// <summary>The machine code made of a game's loops (PcLoops), as the game's own code reaches it.</summary>
    public static class PcLoop
    {
        static string folder; static object run, make, open; static readonly HashSet<string> missing = new HashSet<string>();
        /// <summary>To be called on the engine's own thread, before the game's code runs: a loop may first be needed on another one.</summary>
        public static void Start(string where)
        {
            folder = where; const string library = "unidroidshader";
            open = PcNative.Function(library, "unidroid_loops_open"); make = PcNative.Function(library, "unidroid_loops_ready"); run = PcNative.Function(library, "unidroid_loops_run");
        }
        public static object Open(string file, int which) => which == 0 ? run : which == 1 ? make : open;
        /// <summary>Where the functions of a DLL are written down, as text for machine code; 0 if there is nothing to be had.</summary>
        public static IntPtr Path(string file)
        {
            lock (missing)
            {
                if (missing.Contains(file)) return IntPtr.Zero;
                var f = System.IO.Path.Combine(folder ?? "", file); if (run == null || make == null || open == null || !System.IO.File.Exists(f)) { missing.Add(file); return IntPtr.Zero; }
                var text = System.Text.Encoding.UTF8.GetBytes(f + "\0"); var at = System.Runtime.InteropServices.Marshal.AllocHGlobal(text.Length); System.Runtime.InteropServices.Marshal.Copy(text, 0, at, text.Length); return at;
            }
        }
        public static void Told(string file, long unit)
        {
            if (unit < 0) lock (missing) missing.Add(file);
            UnityEngine.Debug.Log("[Unidroid] engine bridge: loops of " + file + (unit < 0 ? " stay as they are (" + unit + ")" : " run as machine code"));
        }
    }

    /// <summary>
    /// Functions a game calls in libraries only a PC has: Windows itself, Steam, FMOD, Wwise and other add-ons made of
    /// machine code. Each call would end in a DllNotFoundException, and with it whatever the game was doing at that
    /// moment. Where the app has a twin of the library the call goes there; the others do nothing and return nothing: no achievements, but the game goes on.
    /// </summary>
    static class PcLibraries
    {
        static readonly HashSet<string> here = new HashSet<string>(StringComparer.OrdinalIgnoreCase) { "__Internal", "c", "libc", "m", "libm", "dl", "libdl", "log", "liblog", "android", "libandroid", "EGL", "libEGL", "GLESv2", "libGLESv2", "GLESv3", "libGLESv3" };
        /// <summary>Functions that start a service and say 0 for "it runs": there the honest answer is no, which every game is ready for (not everyone has Discord open).</summary>
        static readonly Dictionary<string, int> refusals = new Dictionary<string, int> { ["DiscordCreate"] = 27, ["SteamAPI_InitFlat"] = 1, ["SteamInternal_SteamAPI_Init"] = 1, ["EOS_Initialize"] = 1 };
        static readonly Dictionary<string, MethodInfo> answers = typeof(PcNative).GetMethods(BindingFlags.Public | BindingFlags.Static | BindingFlags.DeclaredOnly)
            .ToDictionary(f => Key(f.Name, f.GetParameters().Select(p => p.ParameterType.FullName), f.ReturnType.FullName));
        /// <summary>Libraries with a free twin inside the app (GameLibraries.kt), by the names games know them by.</summary>
        static readonly Dictionary<string, string> twins = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase)
        { ["libwebp"] = "unidroidwebp", ["webp"] = "unidroidwebp", ["libwebpdecoder"] = "unidroidwebp", ["webpdecoder"] = "unidroidwebp", ["libwebpdemux"] = "unidroidwebp", ["webpdemux"] = "unidroidwebp",
          ["EmotePlayerPlain"] = "unidroidshader", ["EmotePlayer"] = "unidroidshader", ["libEmotePlayerPlain"] = "unidroidshader", ["libEmotePlayer"] = "unidroidshader",
          ["fmodstudio"] = "unidroidsound", ["fmodstudioL"] = "unidroidsound", ["fmodstudio64"] = "unidroidsound", ["fmod"] = "unidroidsound", ["fmodL"] = "unidroidsound", ["fmod64"] = "unidroidsound", ["cri_ware_unity"] = "unidroidsound", ["AkSoundEngine"] = "unidroidsound", ["AkUnitySoundEngine"] = "unidroidsound" };
        /// <summary>Wwise numbers its functions anew in each version and passes positions as structures: its calls go through one function of the app's, told apart by name and by what they take.</summary>
        static bool Listed(string library) => library.StartsWith("Ak", StringComparison.OrdinalIgnoreCase) && library.EndsWith("SoundEngine", StringComparison.OrdinalIgnoreCase);
        static string Key(string name, IEnumerable<string> takes, string gives) => name + "(" + string.Join(",", takes) + ")" + gives;

        /// <summary>Changes them in one DLL; returns the libraries they were in.</summary>
        public static int Apply(ModuleDefinition m, Func<string, TypeReference> own, out List<string> libraries)
        {
            int n = 0; var gone = new HashSet<string>(StringComparer.OrdinalIgnoreCase); Machine machine = null;
            var all = m.GetTypes().SelectMany(t => t.Methods).Where(f => f.IsPInvokeImpl && f.PInvokeInfo != null && !here.Contains(Plain(f.PInvokeInfo.Module.Name))).ToList();
            string live2d = all.Any(f => Entry(f) == "csmGetRenderOrders") ? "purismcore6" : "purismcore5";   // new in version 6
                foreach (var f in all)
                {
                    var name = Entry(f);
                    var known = answers.ContainsKey(Key(name, f.Parameters.Select(p => p.ParameterType.FullName), f.ReturnType.FullName));
                    var twin = PcWays.Off("twins") ? null : Plain(f.PInvokeInfo.Module.Name) == "Live2DCubismCore" ? live2d : twins.TryGetValue(Plain(f.PInvokeInfo.Module.Name), out var t) ? t : null;
                    bool listed = twin == "unidroidsound" && Listed(Plain(f.PInvokeInfo.Module.Name)), ours = twin != null && name != "csmSetLogFunction" && (listed ? Machine.Answers(f) : Machine.Fits(f));
                    if (!known && !ours && twin != "unidroidsound" && name != "csmSetLogFunction") gone.Add(f.PInvokeInfo.Module.Name);
                    var two = f.Parameters.Select(p => p.HasMarshalInfo && p.MarshalInfo.NativeType != NativeType.None ? p.MarshalInfo.NativeType == NativeType.LPWStr || p.MarshalInfo.NativeType == NativeType.LPTStr : f.PInvokeInfo.IsCharSetUnicode || f.PInvokeInfo.IsCharSetAuto).Select(x => x && twin != "unidroidshader").ToArray();   // the app's own take UTF-8 only
                    // in this order: setting PInvokeInfo switches IsPInvokeImpl on again
                    f.PInvokeInfo = null; f.IsPInvokeImpl = false; f.IsPreserveSig = false;
                    if (f.MethodReturnType.HasMarshalInfo) f.MethodReturnType.MarshalInfo = null;
                    foreach (var p in f.Parameters) if (p.HasMarshalInfo) p.MarshalInfo = null;
                    f.ImplAttributes = Mono.Cecil.MethodImplAttributes.IL | Mono.Cecil.MethodImplAttributes.Managed;
                    f.Body = new Mono.Cecil.Cil.MethodBody(f) { InitLocals = true };
                    var il = f.Body.GetILProcessor();
                    if (known)
                    {
                        var to = new MethodReference(name, f.ReturnType, own("PcNative"));
                        foreach (var p in f.Parameters) { to.Parameters.Add(new ParameterDefinition(p.ParameterType)); il.Emit(OpCodes.Ldarg, p); }
                        il.Emit(OpCodes.Call, to);
                    }
                    // CRIWARE compares its library's version with the one it was made for: the one played here is always the right one
                    else if (twin == "unidroidsound" && name == "criWareUnity_GetVersionNumber" && f.DeclaringType.Methods.FirstOrDefault(x => x.Name == "GetRequiredBinaryVersionNumber" && x.IsStatic && !x.HasParameters && x.HasBody && x.ReturnType.FullName == f.ReturnType.FullName) is MethodDefinition wanted) il.Emit(OpCodes.Call, wanted);
                    else if (ours) { if (machine == null) machine = new Machine(m, own); if (listed) machine.Row(f, twin, name); else machine.Call(f, twin, name, two); }
                    else
                    {
                        foreach (var p in f.Parameters) if (p.IsOut && p.ParameterType is ByReferenceType r) { il.Emit(OpCodes.Ldarg, p); il.Emit(OpCodes.Initobj, r.ElementType); }
                        if (refusals.TryGetValue(name, out var no) && f.ReturnType.IsValueType) il.Emit(OpCodes.Ldc_I4, no);
                        else if (f.ReturnType.MetadataType != MetadataType.Void) { var v = new VariableDefinition(f.ReturnType); f.Body.Variables.Add(v); il.Emit(OpCodes.Ldloc, v); }
                    }
                    il.Emit(OpCodes.Ret); n++;
                }
            machine?.Done();
            libraries = gone.ToList();
            return n;
        }
        /// <summary>The one kind of function the engine can call as machine code (PcNative.Function).</summary>
        internal static TypeReference Kind(ModuleDefinition m, out MethodReference call)
        {
            var system = m.AssemblyReferences.FirstOrDefault(a => a.Name == "System");
            if (system == null) m.AssemblyReferences.Add(system = new AssemblyNameReference("System", new Version(4, 0, 0, 0)));
            TypeReference In(TypeReference outer, string name, bool value) => new TypeReference("", name, m, system, value) { DeclaringType = outer };
            var tls = new TypeReference("Mono.Unity", "UnityTls", m, system);
            var kind = In(In(tls, "unitytls_interface_struct", true), "unitytls_tlsctx_read_t", false);
            call = new MethodReference("Invoke", m.TypeSystem.IntPtr, kind) { HasThis = true };
            foreach (var p in new[] { new PointerType(In(tls, "unitytls_tlsctx", true)), new PointerType(m.TypeSystem.Byte), m.TypeSystem.IntPtr, new PointerType(In(tls, "unitytls_errorstate", true)) }) call.Parameters.Add(new ParameterDefinition(p));
            return kind;
        }
        static string Entry(MethodDefinition f) => string.IsNullOrEmpty(f.PInvokeInfo.EntryPoint) ? f.Name : f.PInvokeInfo.EntryPoint;

        /// <summary>Calls into the app's own libraries: each function is looked up once (PcNative.Function) and kept in a field; without it the answer is 0.</summary>
        sealed class Machine
        {
            readonly ModuleDefinition m; readonly Func<string, TypeReference> own; readonly TypeReference kind; readonly MethodReference call; readonly TypeDefinition holder;
            /// <summary>What is passed as one whole number (an address, a choice from a list, yes or no), and what as a fraction.</summary>
            static MetadataType Plainly(TypeReference t)
            {
                if (t is ByReferenceType || t is PointerType) return MetadataType.Pointer;
                if (t.MetadataType == MetadataType.ValueType) { TypeDefinition d = null; try { d = t.Resolve(); } catch (AssemblyResolutionException) { } if (d == null || !d.IsEnum) return MetadataType.ValueType; return d.Fields.First(x => !x.IsStatic).FieldType.MetadataType; }
                return t.MetadataType;
            }
            static bool Number(TypeReference t)
            {
                switch (Plainly(t))
                {
                    case MetadataType.IntPtr: case MetadataType.UIntPtr: case MetadataType.Pointer: case MetadataType.Int32: case MetadataType.UInt32: case MetadataType.Int64: case MetadataType.UInt64:
                    case MetadataType.Boolean: case MetadataType.Byte: case MetadataType.SByte: case MetadataType.Int16: case MetadataType.UInt16: return true;
                    default: return false;
                }
            }
            static bool Fraction(TypeReference t) => t.MetadataType == MetadataType.Single || t.MetadataType == MetadataType.Double;
            static bool Text(TypeReference t) => t.MetadataType == MetadataType.String;
            /// <summary>A list whose parts lie in memory as machine code expects them: it gets the address of the first.</summary>
            static bool Row(TypeReference t) => t is ArrayType a && a.IsVector && Flat(a.ElementType, 0);
            static bool Flat(TypeReference t, int depth)
            {
                if (t.MetadataType == MetadataType.Boolean || depth > 4) return false;
                if (Number(t) || Fraction(t) || t.MetadataType == MetadataType.Char) return true;
                if (t.MetadataType != MetadataType.ValueType) return false;
                TypeDefinition d = null; try { d = t.Resolve(); } catch (AssemblyResolutionException) { }
                return d != null && !d.IsAutoLayout && d.Fields.All(f => f.IsStatic || !f.HasMarshalInfo && Flat(f.FieldType, depth + 1));
            }
            /// <summary>A structure of two small whole numbers (an FMOD parameter's name is one): it travels as one register, read from where it lies.</summary>
            static bool Pair(TypeReference t)
            {
                if (t.MetadataType != MetadataType.ValueType || Number(t)) return false; TypeDefinition d = null; try { d = t.Resolve(); } catch (AssemblyResolutionException) { }
                var parts = d == null ? null : d.Fields.Where(f => !f.IsStatic).ToList(); return parts != null && !d.IsAutoLayout && !d.IsExplicitLayout && parts.Count == 2 && parts.All(f => f.FieldType.MetadataType == MetadataType.Int32 || f.FieldType.MetadataType == MetadataType.UInt32);
            }
            /// <summary>Passed in a register for whole numbers.</summary>
            static bool Whole(TypeReference t) => Number(t) || Text(t) || Row(t) || Pair(t);
            public static bool Fits(MethodDefinition f) => f.Parameters.All(p => Whole(p.ParameterType) || Fraction(p.ParameterType)) && f.Parameters.Count(p => Whole(p.ParameterType)) <= 16 && f.Parameters.Count(p => Fraction(p.ParameterType)) <= 8
                && (Number(f.ReturnType) || Fraction(f.ReturnType) || f.ReturnType.MetadataType == MetadataType.Void);
            /// <summary>Four whole numbers and a whole answer: that the engine can hand over itself.</summary>
            static bool Short(MethodDefinition f) => f.Parameters.Count <= 4 && f.Parameters.All(p => Whole(p.ParameterType)) && !Fraction(f.ReturnType);
            /// <summary>Puts one of them on the stack; texts and lists as an address.</summary>
            void Load(ILProcessor il, ParameterDefinition p, bool two)
            {
                var t = p.ParameterType; if (Pair(t)) { il.Emit(OpCodes.Ldarga, p); il.Emit(OpCodes.Ldind_I8); return; }
                il.Emit(OpCodes.Ldarg, p);
                if (Text(t))
                {
                    var text = new MethodReference("Text", m.TypeSystem.IntPtr, own("PcNative")); text.Parameters.Add(new ParameterDefinition(m.TypeSystem.String)); text.Parameters.Add(new ParameterDefinition(m.TypeSystem.Boolean));
                    il.Emit(two ? OpCodes.Ldc_I4_1 : OpCodes.Ldc_I4_0); il.Emit(OpCodes.Call, text);
                }
                else if (Row(t))
                {
                    // held in a local of its own while it is used, so that it stays alive; the engine's memory never moves
                    var none = il.Create(OpCodes.Ldc_I4_0); var end = il.Create(OpCodes.Nop); var kept = new VariableDefinition(t); il.Body.Variables.Add(kept);
                    il.Emit(OpCodes.Stloc, kept); il.Emit(OpCodes.Ldloc, kept); il.Emit(OpCodes.Brfalse, none); il.Emit(OpCodes.Ldloc, kept); il.Emit(OpCodes.Ldlen); il.Emit(OpCodes.Conv_I4); il.Emit(OpCodes.Brfalse, none);
                    il.Emit(OpCodes.Ldloc, kept); il.Emit(OpCodes.Ldc_I4_0); il.Emit(OpCodes.Ldelema, ((ArrayType)t).ElementType); il.Emit(OpCodes.Conv_I); il.Emit(OpCodes.Br, end);
                    il.Append(none); il.Emit(OpCodes.Conv_I); il.Append(end);
                }
            }
            FieldDefinition helper;

            public Machine(ModuleDefinition m, Func<string, TypeReference> own)
            {
                this.m = m; this.own = own;
                kind = Kind(m, out call);
                holder = new TypeDefinition("Unidroid.Bridged", "PcLibrary", Mono.Cecil.TypeAttributes.NotPublic | Mono.Cecil.TypeAttributes.Abstract | Mono.Cecil.TypeAttributes.Sealed | Mono.Cecil.TypeAttributes.BeforeFieldInit, m.TypeSystem.Object);
            }
            public void Done() => m.Types.Add(holder);

            public void Call(MethodDefinition f, string library, string name, bool[] two)
            {
                if (!Short(f)) { Long(f, library, name, two); return; }
                var kept = new FieldDefinition(name, Mono.Cecil.FieldAttributes.Assembly | Mono.Cecil.FieldAttributes.Static, kind); holder.Fields.Add(kept);
                var find = new MethodReference("Function", m.TypeSystem.Object, own("PcNative")); find.Parameters.Add(new ParameterDefinition(m.TypeSystem.String)); find.Parameters.Add(new ParameterDefinition(m.TypeSystem.String));
                var il = f.Body.GetILProcessor(); var there = il.Create(OpCodes.Ldsfld, kept); var end = il.Create(OpCodes.Nop);
                bool gives = f.ReturnType.MetadataType != MetadataType.Void; VariableDefinition answer = null; if (gives) f.Body.Variables.Add(answer = new VariableDefinition(f.ReturnType));
                il.Emit(OpCodes.Ldsfld, kept); il.Emit(OpCodes.Brtrue, there);
                il.Emit(OpCodes.Ldstr, library); il.Emit(OpCodes.Ldstr, name); il.Emit(OpCodes.Call, find); il.Emit(OpCodes.Castclass, kind); il.Emit(OpCodes.Stsfld, kept);
                il.Emit(OpCodes.Ldsfld, kept); il.Emit(OpCodes.Brfalse, end);
                il.Append(there);
                for (int i = 0; i < 4; i++) { if (i < f.Parameters.Count) Load(il, f.Parameters[i], two[i]); else il.Emit(OpCodes.Ldc_I4_0); il.Emit(OpCodes.Conv_I); }
                il.Emit(OpCodes.Callvirt, call);
                if (!gives) il.Emit(OpCodes.Pop);
                else
                {
                    Back(il, f.ReturnType); il.Emit(OpCodes.Stloc, answer);
                }
                il.Append(end); if (gives) il.Emit(OpCodes.Ldloc, answer);
            }
            public static bool Answers(MethodDefinition f) => Number(f.ReturnType) || Fraction(f.ReturnType) || f.ReturnType.MetadataType == MetadataType.Void;
            /// <summary>How many fractions a structure is made of, if of nothing else (a position is three).</summary>
            static int Fractions(TypeReference t)
            {
                if (t.MetadataType != MetadataType.ValueType || Number(t)) return 0; TypeDefinition d = null; try { d = t.Resolve(); } catch (AssemblyResolutionException) { }
                var parts = d?.Fields.Where(x => !x.IsStatic).ToList(); return parts != null && parts.Count > 0 && parts.Count <= 16 && !d.IsAutoLayout && parts.All(x => x.FieldType.MetadataType == MetadataType.Single) ? parts.Count : 0;
            }
            FieldDefinition asks, runs;
            /// <summary>
            /// Everything a call takes, in a row of 8 bytes each, for unidroid_wwise (native/src/sound/wwise.cpp). Which function it is gets asked for once,
            /// by its name and one letter for each value, first for what it gives (v nothing): i a whole number, f a fraction, s a text, p an address, r one to write to, a a list, x what can't be passed.
            /// </summary>
            public void Row(MethodDefinition f, string library, string name)
            {
                var ts = m.TypeSystem; const Mono.Cecil.FieldAttributes hidden = Mono.Cecil.FieldAttributes.Assembly | Mono.Cecil.FieldAttributes.Static;
                if (asks == null) { holder.Fields.Add(asks = new FieldDefinition("find$", hidden, kind)); holder.Fields.Add(runs = new FieldDefinition("run$", hidden, kind)); }
                var at = new FieldDefinition(name + "$", hidden, ts.Int64); holder.Fields.Add(at); var il = f.Body.GetILProcessor(); bool gives = f.ReturnType.MetadataType != MetadataType.Void;
                var find = new MethodReference("Function", ts.Object, own("PcNative")); find.Parameters.Add(new ParameterDefinition(ts.String)); find.Parameters.Add(new ParameterDefinition(ts.String));
                var text = new MethodReference("Text", ts.IntPtr, own("PcNative")); text.Parameters.Add(new ParameterDefinition(ts.String)); text.Parameters.Add(new ParameterDefinition(ts.Boolean));
                VariableDefinition answer = null; if (gives) f.Body.Variables.Add(answer = new VariableDefinition(f.ReturnType)); var row = new VariableDefinition(new PointerType(ts.Int64)); f.Body.Variables.Add(row);
                var sig = new System.Text.StringBuilder(); sig.Append(!gives ? 'v' : Fraction(f.ReturnType) ? 'f' : Plainly(f.ReturnType) == MetadataType.IntPtr ? 'p' : 'i'); foreach (var p in f.Parameters) { var t = p.ParameterType; int k = Fractions(t); if (k > 0) sig.Append('f', k); else sig.Append(Fraction(t) ? 'f' : Text(t) ? 's' : t is ByReferenceType ? 'r' : Row(t) ? 'a' : t.FullName == "System.Runtime.InteropServices.HandleRef" || Plainly(t) == MetadataType.IntPtr || t is PointerType ? 'p' : Number(t) ? 'i' : 'x'); }
                var known = il.Create(OpCodes.Ldsfld, at); var end = il.Create(OpCodes.Nop); var ask = il.Create(OpCodes.Ldsfld, asks);
                il.Emit(OpCodes.Ldsfld, at); il.Emit(OpCodes.Brtrue, known); il.Emit(OpCodes.Ldsfld, asks); il.Emit(OpCodes.Brtrue, ask);
                foreach (var (field, function) in new[] { (runs, "unidroid_wwise"), (asks, "unidroid_wwise_find") }) { il.Emit(OpCodes.Ldstr, library); il.Emit(OpCodes.Ldstr, function); il.Emit(OpCodes.Call, find); il.Emit(OpCodes.Castclass, kind); il.Emit(OpCodes.Stsfld, field); }
                il.Append(ask); il.Emit(OpCodes.Brfalse, end); il.Emit(OpCodes.Ldsfld, asks); il.Emit(OpCodes.Ldstr, name); il.Emit(OpCodes.Ldc_I4_0); il.Emit(OpCodes.Call, text); il.Emit(OpCodes.Ldstr, sig.ToString()); il.Emit(OpCodes.Ldc_I4_0); il.Emit(OpCodes.Call, text);
                il.Emit(OpCodes.Ldc_I4_0); il.Emit(OpCodes.Conv_I); il.Emit(OpCodes.Ldc_I4_0); il.Emit(OpCodes.Conv_I); il.Emit(OpCodes.Callvirt, call); il.Emit(OpCodes.Conv_I8); il.Emit(OpCodes.Stsfld, at);
                il.Append(known); il.Emit(OpCodes.Ldc_I4_0); il.Emit(OpCodes.Conv_I8); il.Emit(OpCodes.Ble, end);
                il.Emit(OpCodes.Ldc_I4, 8 * sig.Length); il.Emit(OpCodes.Conv_U); il.Emit(OpCodes.Localloc); il.Emit(OpCodes.Stloc, row); int place = 0;
                void Next() { il.Emit(OpCodes.Ldloc, row); if (place > 0) { il.Emit(OpCodes.Ldc_I4, place); il.Emit(OpCodes.Add); } place += 8; }
                foreach (var p in f.Parameters)
                {
                    var t = p.ParameterType; int k = Fractions(t);
                    if (k > 0) { for (int i = 0; i < k; i++) { Next(); il.Emit(OpCodes.Ldarga, p); il.Emit(OpCodes.Ldc_I4, 4 * i); il.Emit(OpCodes.Add); il.Emit(OpCodes.Ldind_R4); il.Emit(OpCodes.Stind_R4); } continue; }
                    Next(); if (Fraction(t)) { il.Emit(OpCodes.Ldarg, p); il.Emit(OpCodes.Conv_R4); il.Emit(OpCodes.Stind_R4); continue; }
                    if (t.FullName == "System.Runtime.InteropServices.HandleRef") { il.Emit(OpCodes.Ldarga, p); il.Emit(OpCodes.Call, new MethodReference("get_Handle", ts.IntPtr, t) { HasThis = true }); il.Emit(OpCodes.Conv_I8); }
                    else if (Number(t) || Text(t) || Row(t)) { Load(il, p, false); il.Emit(Plainly(t) == MetadataType.UInt32 ? OpCodes.Conv_U8 : OpCodes.Conv_I8); }
                    else { il.Emit(OpCodes.Ldc_I4_0); il.Emit(OpCodes.Conv_I8); }
                    il.Emit(OpCodes.Stind_I8);
                }
                il.Emit(OpCodes.Ldsfld, runs); il.Emit(OpCodes.Ldsfld, at); il.Emit(OpCodes.Conv_I); il.Emit(OpCodes.Ldloc, row); il.Emit(OpCodes.Ldc_I4_0); il.Emit(OpCodes.Conv_I); il.Emit(OpCodes.Ldc_I4_0); il.Emit(OpCodes.Conv_I); il.Emit(OpCodes.Callvirt, call);
                if (!gives) il.Emit(OpCodes.Pop);
                else if (Fraction(f.ReturnType))
                {
                    var bits = new VariableDefinition(ts.Int64); f.Body.Variables.Add(bits); il.Emit(OpCodes.Conv_I8); il.Emit(OpCodes.Stloc, bits); il.Emit(OpCodes.Ldloca, bits); il.Emit(OpCodes.Ldind_R4); if (f.ReturnType.MetadataType == MetadataType.Double) il.Emit(OpCodes.Conv_R8); il.Emit(OpCodes.Stloc, answer);
                }
                else { Back(il, f.ReturnType); il.Emit(OpCodes.Stloc, answer); }
                il.Append(end); if (gives) il.Emit(OpCodes.Ldloc, answer);
            }
            static void Back(ILProcessor il, TypeReference t)
            {
                switch (Plainly(t))
                {
                    case MetadataType.Boolean: il.Emit(OpCodes.Conv_I4); il.Emit(OpCodes.Ldc_I4_0); il.Emit(OpCodes.Cgt_Un); break;
                    case MetadataType.Byte: il.Emit(OpCodes.Conv_U1); break; case MetadataType.SByte: il.Emit(OpCodes.Conv_I1); break;
                    case MetadataType.Int16: il.Emit(OpCodes.Conv_I2); break; case MetadataType.UInt16: il.Emit(OpCodes.Conv_U2); break;
                    case MetadataType.Int32: il.Emit(OpCodes.Conv_I4); break; case MetadataType.UInt32: il.Emit(OpCodes.Conv_U4); break;
                    case MetadataType.Int64: case MetadataType.UInt64: il.Emit(OpCodes.Conv_I8); break;
                    default: il.Emit(OpCodes.Conv_I); break;
                }
            }

            /// <summary>
            /// More than four numbers, or fractions among them: they are laid out in a row (16 places for whole numbers, then 8 for
            /// fractions) and unidroid_call (native/src/libraries.cpp) puts each where the function expects it.
            /// </summary>
            void Long(MethodDefinition f, string library, string name, bool[] two)
            {
                var ts = m.TypeSystem; const Mono.Cecil.FieldAttributes hidden = Mono.Cecil.FieldAttributes.Assembly | Mono.Cecil.FieldAttributes.Static;
                if (helper == null) holder.Fields.Add(helper = new FieldDefinition("call$", hidden, kind));
                var at = new FieldDefinition(name + "$", hidden, ts.Int64); holder.Fields.Add(at);
                var find = new MethodReference("Function", ts.Object, own("PcNative")); find.Parameters.Add(new ParameterDefinition(ts.String)); find.Parameters.Add(new ParameterDefinition(ts.String));
                var address = new MethodReference("Address", ts.Int64, own("PcNative")); address.Parameters.Add(new ParameterDefinition(ts.String)); address.Parameters.Add(new ParameterDefinition(ts.String));
                var il = f.Body.GetILProcessor(); bool gives = f.ReturnType.MetadataType != MetadataType.Void, fraction = Fraction(f.ReturnType);
                VariableDefinition answer = null; if (gives) f.Body.Variables.Add(answer = new VariableDefinition(f.ReturnType));
                var row = new VariableDefinition(new PointerType(ts.Int64)); f.Body.Variables.Add(row);
                var known = il.Create(OpCodes.Ldsfld, at); var ready = il.Create(OpCodes.Ldc_I4, 192); var end = il.Create(OpCodes.Nop);
                il.Emit(OpCodes.Ldsfld, at); il.Emit(OpCodes.Brtrue, known);
                il.Emit(OpCodes.Ldstr, library); il.Emit(OpCodes.Ldstr, name); il.Emit(OpCodes.Call, address); il.Emit(OpCodes.Stsfld, at);
                il.Append(known); il.Emit(OpCodes.Ldc_I4_M1); il.Emit(OpCodes.Conv_I8); il.Emit(OpCodes.Beq, end);
                il.Emit(OpCodes.Ldsfld, helper); il.Emit(OpCodes.Brtrue, ready);
                il.Emit(OpCodes.Ldstr, "unidroidshader"); il.Emit(OpCodes.Ldstr, "unidroid_call"); il.Emit(OpCodes.Call, find); il.Emit(OpCodes.Castclass, kind); il.Emit(OpCodes.Stsfld, helper);
                il.Emit(OpCodes.Ldsfld, helper); il.Emit(OpCodes.Brfalse, end);
                il.Append(ready); il.Emit(OpCodes.Conv_U); il.Emit(OpCodes.Localloc); il.Emit(OpCodes.Stloc, row);
                int whole = 0, parts = 0;
                foreach (var p in f.Parameters)
                {
                    bool part = Fraction(p.ParameterType); int place = part ? 128 + 8 * parts++ : 8 * whole++;
                    il.Emit(OpCodes.Ldloc, row); if (place > 0) { il.Emit(OpCodes.Ldc_I4, place); il.Emit(OpCodes.Add); }
                    Load(il, p, two[p.Index]);
                    if (part) il.Emit(p.ParameterType.MetadataType == MetadataType.Single ? OpCodes.Stind_R4 : OpCodes.Stind_R8);
                    else { il.Emit(Plainly(p.ParameterType) == MetadataType.UInt32 ? OpCodes.Conv_U8 : OpCodes.Conv_I8); il.Emit(OpCodes.Stind_I8); }
                }
                il.Emit(OpCodes.Ldsfld, helper); il.Emit(OpCodes.Ldsfld, at); il.Emit(OpCodes.Conv_I); il.Emit(OpCodes.Ldloc, row); il.Emit(fraction ? OpCodes.Ldc_I4_1 : OpCodes.Ldc_I4_0); il.Emit(OpCodes.Conv_I); il.Emit(OpCodes.Ldc_I4_0); il.Emit(OpCodes.Conv_I);
                il.Emit(OpCodes.Callvirt, call);
                if (!gives) il.Emit(OpCodes.Pop);
                else if (fraction)
                {
                    var bits = new VariableDefinition(ts.Int64); f.Body.Variables.Add(bits); il.Emit(OpCodes.Conv_I8); il.Emit(OpCodes.Stloc, bits);
                    il.Emit(OpCodes.Ldloca, bits); il.Emit(f.ReturnType.MetadataType == MetadataType.Single ? OpCodes.Ldind_R4 : OpCodes.Ldind_R8); il.Emit(OpCodes.Stloc, answer);
                }
                else { Back(il, f.ReturnType); il.Emit(OpCodes.Stloc, answer); }
                il.Append(end); if (gives) il.Emit(OpCodes.Ldloc, answer);
            }
        }

        static string Plain(string library) { foreach (var end in new[] { ".so", ".dll" }) if (library.EndsWith(end, StringComparison.OrdinalIgnoreCase)) return library.Substring(0, library.Length - end.Length); return library; }
    }
}
