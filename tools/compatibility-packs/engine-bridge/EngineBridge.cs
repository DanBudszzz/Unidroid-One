using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Text.RegularExpressions;
using System.Text;
using Mono.Cecil;
using Mono.Cecil.Cil;

namespace Unidroid.Compat.EngineBridge
{
    /// <summary>
    /// Lets one engine run games made with other Unity versions.
    ///
    /// A game's code names engine classes and functions of the Unity version it was made with. Where the
    /// running engine has no such class or function, the bridge supplies it: every PC game ships its own copy
    /// of Unity's managed code (Managed/UnityEngine*.dll), so the missing piece is copied from there, with
    /// everything it needs that the engine also lacks. What can't be copied (engine internals written in
    /// native code) becomes a function that logs once and returns a default value.
    ///
    /// Nothing is specific to a game or to a Unity version. The pieces go into one generated assembly shared
    /// by all of the game's DLLs, so a bridged class is the same class everywhere.
    /// </summary>
    public sealed class Bridge
    {
        /// <summary>
        /// Finds assemblies among the modules at hand. Pass it when reading every module: writing one needs to
        /// look up enums and constants that live in others.
        /// </summary>
        public sealed class Library : IAssemblyResolver
        {
            readonly Dictionary<string, AssemblyDefinition> all = new Dictionary<string, AssemblyDefinition>();
            /// <summary>The first assembly added under a name wins: add the running engine before the game's copy of it.</summary>
            public void Add(ModuleDefinition m) { if (m.Assembly != null && !all.ContainsKey(m.Assembly.Name.Name)) all[m.Assembly.Name.Name] = m.Assembly; }
            public AssemblyDefinition Resolve(AssemblyNameReference name) => all.TryGetValue(name.Name, out var a) ? a : null;
            public AssemblyDefinition Resolve(AssemblyNameReference name, ReaderParameters parameters) => Resolve(name);
            public void Dispose() { }
        }

        /// <summary>One of the DLL names the engine was built with (HybridPrep keeps it free): it fills a game's data only into classes of those.</summary>
        public const string GeneratedName = "U1__";
        public const int Version = 31;   // part of the cache key: raise it whenever the output changes

        public sealed class Report
        {
            public int Types, Copied, Stubbed, Converted, Answered, Fields, Calls, Implemented, Attributes, References, Forwarded, Hollow, Named, Sizes;
            public readonly List<string> Stubs = new List<string>();
            public override string ToString() =>
                $"{Types} classes and {Copied} functions taken from the game, {Fields} fields kept aside, {Stubbed} functions without an equivalent, {Converted} with other types, {Answered} done another way; " +
                $"{Calls} uses re-pointed, {Implemented} members added, {Attributes} attributes and {References} references dropped, {Forwarded} .NET names pointed at the engine's libraries, {Sizes} structures given their real size, {Hollow} classes only a PC has replaced by empty ones, {Named} class names in attributes corrected";
        }

        public readonly Report Result = new Report();

        readonly Dictionary<string, TypeDefinition> host = new Dictionary<string, TypeDefinition>();
        readonly Dictionary<TypeDefinition, HashSet<string>> members = new Dictionary<TypeDefinition, HashSet<string>>();
        readonly HashSet<string> hostAssemblies = new HashSet<string>();
        readonly Dictionary<string, TypeDefinition> original = new Dictionary<string, TypeDefinition>();
        readonly HashSet<string> originalAssemblies = new HashSet<string>();
        readonly Dictionary<string, Dictionary<string, AssemblyNameReference>> facades = new Dictionary<string, Dictionary<string, AssemblyNameReference>>();
        readonly HashSet<string> gameAssemblies = new HashSet<string>();
        readonly Dictionary<string, string> framework = new Dictionary<string, string>();   // .NET class -> the engine's library that has it
        readonly HashSet<string> frameworkAssemblies = new HashSet<string>();
        readonly Dictionary<string, TypeDefinition> runtime = new Dictionary<string, TypeDefinition>();   // the engine's .NET classes
        readonly Dictionary<string, TypeDefinition> gameTypes = new Dictionary<string, TypeDefinition>();
        readonly Dictionary<string, TypeDefinition> desktop = new Dictionary<string, TypeDefinition>();   // .NET classes only the game's PC libraries define
        readonly HashSet<string> interfaces = new HashSet<string>();   // names the game's classes implement
        readonly HashSet<TypeDefinition> hollow = new HashSet<TypeDefinition>();

        readonly AssemblyDefinition generated;
        readonly ModuleDefinition G;
        readonly Dictionary<string, TypeDefinition> ghosts = new Dictionary<string, TypeDefinition>();
        readonly Dictionary<string, MethodDefinition> bridged = new Dictionary<string, MethodDefinition>();
        readonly Dictionary<string, FieldDefinition> aside = new Dictionary<string, FieldDefinition>();
        readonly Dictionary<string, TypeDefinition> holders = new Dictionary<string, TypeDefinition>();
        readonly Queue<Action> pending = new Queue<Action>();
        MethodDefinition missing;

        /// <summary>
        /// Settings for a new module. Mono.Cecil's own constructor asks the running .NET for its version, which Unity's
        /// phone runtime (IL2CPP) answers with an exception, so the object is made without running it.
        /// </summary>
        static ModuleParameters NewModule(IAssemblyResolver resolver)
        {
            var p = (ModuleParameters)System.Runtime.Serialization.FormatterServices.GetUninitializedObject(typeof(ModuleParameters));
            p.Kind = ModuleKind.Dll; p.Architecture = TargetArchitecture.I386; p.Runtime = TargetRuntime.Net_4_0; p.AssemblyResolver = resolver;
            return p;
        }

        /// <param name="engine">the running engine's assemblies</param>
        /// <param name="gameEngine">the engine assemblies the game shipped with</param>
        /// <param name="game">the game's own assemblies</param>
        /// <param name="frameworkFacades">the game's netstandard/System.* DLLs that only forward types</param>
        /// <param name="framework">the running engine's own .NET libraries (mscorlib, System, ...)</param>
        /// <param name="library">the resolver the modules were read with; filled here</param>
        public Bridge(IEnumerable<ModuleDefinition> engine, IEnumerable<ModuleDefinition> gameEngine,
                      IEnumerable<ModuleDefinition> game, IEnumerable<ModuleDefinition> frameworkFacades, IEnumerable<ModuleDefinition> framework, Library library)
        {
            engine = engine.ToList(); gameEngine = gameEngine.ToList(); game = game.ToList(); frameworkFacades = frameworkFacades.ToList(); framework = framework.ToList();
            foreach (var m in engine.Concat(framework).Concat(game).Concat(gameEngine).Concat(frameworkFacades)) library.Add(m);
            foreach (var m in engine)
            {
                hostAssemblies.Add(m.Assembly.Name.Name);
                foreach (var t in m.GetTypes()) if (t.Name != "<Module>" && !host.ContainsKey(t.FullName)) host[t.FullName] = t;
            }
            foreach (var m in gameEngine)
            {
                originalAssemblies.Add(m.Assembly.Name.Name);
                // every assembly has its own one of these, all with the same name
                foreach (var t in m.Types) if (t.Name == "<PrivateImplementationDetails>") t.Name = "Data_" + Safe(m.Assembly.Name.Name);
                foreach (var t in m.GetTypes()) if (t.Name != "<Module>" && !original.ContainsKey(t.FullName)) original[t.FullName] = t;
            }
            foreach (var m in game)
            {
                gameAssemblies.Add(m.Assembly.Name.Name);
                foreach (var t in m.GetTypes())
                {
                    if (!gameTypes.ContainsKey(t.FullName)) gameTypes[t.FullName] = t;
                    foreach (var i in t.Interfaces) interfaces.Add(Element(i.InterfaceType).FullName);
                }
            }
            foreach (var m in frameworkFacades)
            {
                var map = new Dictionary<string, AssemblyNameReference>();
                foreach (var e in m.ExportedTypes)
                    if (e.IsForwarder && e.DeclaringType == null && e.Scope is AssemblyNameReference to) map[e.FullName] = to;
                if (map.Count > 0) facades[m.Assembly.Name.Name] = map;
                foreach (var t in m.GetTypes()) if (t.Name != "<Module>" && !desktop.ContainsKey(t.FullName)) desktop[t.FullName] = t;
            }
            foreach (var m in framework)
            {
                frameworkAssemblies.Add(m.Assembly.Name.Name);
                foreach (var t in m.Types) if (t.IsPublic && !this.framework.ContainsKey(t.FullName)) this.framework[t.FullName] = m.Assembly.Name.Name;
                foreach (var t in m.GetTypes()) if ((t.IsPublic || t.IsNestedPublic) && !runtime.ContainsKey(t.FullName)) runtime[t.FullName] = t;
            }
            generated = AssemblyDefinition.CreateAssembly(new AssemblyNameDefinition(GeneratedName, new Version(1, 0, 0, 0)), GeneratedName,
                NewModule(library));
            G = generated.MainModule;
        }

        // ---- names -------------------------------------------------------------------------------------

        /// <summary>Text form of a type that is the same whichever module it was read from.</summary>
        public static string N(TypeReference t)
        {
            switch (t)
            {
                case GenericParameter g: return (g.Type == GenericParameterType.Method ? "!!" : "!") + g.Position;
                case GenericInstanceType i: return N(i.ElementType) + "<" + string.Join(",", i.GenericArguments.Select(N)) + ">";
                case ArrayType a: return N(a.ElementType) + "[" + a.Rank + "]";
                case ByReferenceType b: return N(b.ElementType) + "&";
                case PointerType p: return N(p.ElementType) + "*";
                case IModifierType m: return N(m.ElementType);
                case PinnedType p: return N(p.ElementType);
                case SentinelType s: return N(s.ElementType);
                case FunctionPointerType f: return "fn(" + string.Join(",", f.Parameters.Select(x => N(x.ParameterType))) + ")" + N(f.ReturnType);
                default: return t.FullName;
            }
        }
        public static string S(MethodReference m) =>
            m.Name + "`" + m.GenericParameters.Count + "(" + string.Join(",", m.Parameters.Select(p => N(p.ParameterType))) + ")" + N(m.ReturnType);
        public static string S(FieldReference f) => f.Name + ":" + N(f.FieldType);

        static TypeReference Element(TypeReference t) => t is GenericInstanceType g ? g.ElementType : t;
        static TypeReference Outer(TypeReference t) { while (t.DeclaringType != null) t = t.DeclaringType; return t; }

        /// <summary>An engine class the way a game (or its copy of the engine) names it.</summary>
        bool IsEngineName(TypeReference t)
        {
            var full = t.FullName;
            if (gameTypes.ContainsKey(Outer(t).FullName)) return false;
            if (host.ContainsKey(full) || original.ContainsKey(full)) return true;
            var scope = (Outer(t).Scope as AssemblyNameReference)?.Name ?? (Outer(t).Scope as ModuleDefinition)?.Assembly?.Name.Name;
            return scope != null && !gameAssemblies.Contains(scope) && (scope.StartsWith("UnityEngine") || originalAssemblies.Contains(scope));
        }

        bool HostHasType(TypeReference t) => host.ContainsKey(Moved(t.FullName));

        /// <summary>Classes Unity moved to another namespace without changing them.</summary>
        string Moved(string full)
        {
            const string old = "UnityEngine.Experimental.";
            if (host.ContainsKey(full)) return full;
            if (renamed.TryGetValue(full, out var before)) return host.ContainsKey(before) ? before : full;
            if (!full.StartsWith(old, StringComparison.Ordinal)) return full;
            var to = "UnityEngine." + full.Substring(old.Length);
            return host.ContainsKey(to) ? to : full;
        }

        /// <summary>Classes that got another name after this engine's time.</summary>
        static readonly Dictionary<string, string> renamed = new Dictionary<string, string>
        {
            ["UnityEngine.PhysicsMaterial"] = "UnityEngine.PhysicMaterial", ["UnityEngine.PhysicsMaterialCombine"] = "UnityEngine.PhysicMaterialCombine",
            ["UnityEngine.AssetBundleUnloadOperation"] = "UnityEngine.AsyncOperation",
        };

        static readonly HashSet<string> ObjectMembers = new HashSet<string>
            { "Equals", "GetHashCode", "ToString", "GetType", "Finalize", "MemberwiseClone", "ReferenceEquals", ".ctor" };

        /// <summary>What really comes from Object: newer engines have others of the same name, Color32.Equals(in Color32) or ToString(format).</summary>
        static readonly Regex OfObject = new Regex(@"^((GetHashCode|ToString|GetType|Finalize|MemberwiseClone)\b[^(]*\(\)|(Equals|ReferenceEquals)\b[^(]*\(System\.Object(,\s*System\.Object)?\))");
        HashSet<string> MembersOf(TypeDefinition t)
        {
            if (!members.TryGetValue(t, out var set))
            {
                set = new HashSet<string>(t.Methods.Select(S));
                foreach (var f in t.Fields) set.Add(S(f));
                members[t] = set;
            }
            return set;
        }

        /// <summary>Whether the running engine has a member, on the class itself or on what it derives from.</summary>
        bool HostHas(string type, string signature)
        {
            if (signature.StartsWith(".", StringComparison.Ordinal))   // constructors aren't inherited
                return !host.TryGetValue(Moved(type), out var only) || MembersOf(only).Contains(signature);
            for (int depth = 0; type != null && depth < 40; depth++)
            {
                if (!host.TryGetValue(Moved(type), out var t))
                {
                    if (type == "System.Object" || type == "System.ValueType") return OfObject.IsMatch(signature);
                    return type.StartsWith("System.", StringComparison.Ordinal);
                }
                if (MembersOf(t).Contains(signature)) return true;
                foreach (var i in t.Interfaces)
                    if (t.IsInterface && HostHas(Element(i.InterfaceType).FullName, signature)) return true;
                type = t.BaseType == null ? null : Element(t.BaseType).FullName;
            }
            return false;
        }

        // ---- references into a module ------------------------------------------------------------------

        /// <summary>Rebuilds references for one target module (the generated assembly or a game DLL).</summary>
        sealed class Into
        {
            readonly Bridge b; public readonly ModuleDefinition M;
            readonly Dictionary<string, TypeReference> cache = new Dictionary<string, TypeReference>();
            public Into(Bridge b, ModuleDefinition m) { this.b = b; M = m; }

            AssemblyNameReference Scope(string name, Version v, byte[] token)
            {
                var r = M.AssemblyReferences.FirstOrDefault(x => x.Name == name);
                if (r == null) { r = new AssemblyNameReference(name, v ?? new Version(0, 0, 0, 0)) { PublicKeyToken = token }; M.AssemblyReferences.Add(r); }
                return r;
            }

            public TypeReference Named(TypeReference t)
            {
                if (t.Module == M && t is TypeDefinition) return t;
                switch (t.FullName)
                {
                    case "System.Object": return M.TypeSystem.Object; case "System.Void": return M.TypeSystem.Void;
                    case "System.Boolean": return M.TypeSystem.Boolean; case "System.Char": return M.TypeSystem.Char;
                    case "System.SByte": return M.TypeSystem.SByte; case "System.Byte": return M.TypeSystem.Byte;
                    case "System.Int16": return M.TypeSystem.Int16; case "System.UInt16": return M.TypeSystem.UInt16;
                    case "System.Int32": return M.TypeSystem.Int32; case "System.UInt32": return M.TypeSystem.UInt32;
                    case "System.Int64": return M.TypeSystem.Int64; case "System.UInt64": return M.TypeSystem.UInt64;
                    case "System.Single": return M.TypeSystem.Single; case "System.Double": return M.TypeSystem.Double;
                    case "System.String": return M.TypeSystem.String; case "System.IntPtr": return M.TypeSystem.IntPtr;
                    case "System.UIntPtr": return M.TypeSystem.UIntPtr;
                }
                if (cache.TryGetValue(t.FullName, out var done)) return done;
                TypeReference made;
                if (b.IsEngineName(t))
                {
                    var home = b.host.TryGetValue(b.Moved(t.FullName), out var h) ? h : b.Ghost(t);
                    if (home == null) throw new NotSupportedException("no definition of " + t.FullName);
                    if (home.Module == M) return cache[t.FullName] = home;
                    made = Reference(home, home.DeclaringType == null ? Scope(home.Module.Assembly.Name.Name, home.Module.Assembly.Name.Version, null) : null);
                }
                else if (b.Nowhere(t))
                {
                    var empty = b.Hollow(t);
                    if (M == empty.Module) return cache[t.FullName] = empty;
                    made = Reference(empty, empty.DeclaringType == null ? Scope(GeneratedName, new Version(1, 0, 0, 0), null) : null);
                }
                else if (b.gameTypes.TryGetValue(t.FullName, out var own) && own.Module.Assembly.Name.Name == M.Assembly.Name.Name)
                    return cache[t.FullName] = M.GetType(own.FullName) ?? (TypeReference)own;
                else
                {
                    var from = Outer(t).Scope as AssemblyNameReference ?? (Outer(t).Scope as ModuleDefinition)?.Assembly?.Name;
                    // facades (netstandard, ...) don't exist on the phone: name the assembly that really has the class
                    for (int i = 0; i < 6 && from != null && b.facades.TryGetValue(from.Name, out var map) && map.TryGetValue(Outer(t).FullName, out var to) && to.Name != from.Name; i++) from = to;
                    if (from == null) throw new NotSupportedException("no home for " + t.FullName);
                    if (b.Homeless(from.Name) && b.framework.TryGetValue(Outer(t).FullName, out var home) && t.DeclaringType == null)
                        return cache[t.FullName] = Reference(t, Scope(home, new Version(4, 0, 0, 0), null));
                    made = Reference(t, t.DeclaringType == null ? Scope(from.Name, from.Version, from.PublicKeyToken) : null);
                }
                return cache[t.FullName] = made;
            }

            TypeReference Reference(TypeReference t, IMetadataScope scope)
            {
                var r = new TypeReference(t.DeclaringType == null ? t.Namespace : "", t.Name, M, scope, t.IsValueType);
                if (t.DeclaringType != null) r.DeclaringType = Named(t.DeclaringType);
                foreach (var _ in t.GenericParameters) r.GenericParameters.Add(new GenericParameter(r));
                return r;
            }

            public TypeReference Type(TypeReference t, IGenericParameterProvider method, IGenericParameterProvider type)
            {
                switch (t)
                {
                    case GenericParameter g:
                        var owner = g.Type == GenericParameterType.Method ? method : type;
                        if (owner == null) throw new NotSupportedException("generic parameter without an owner: " + g.FullName);
                        while (owner.GenericParameters.Count <= g.Position) owner.GenericParameters.Add(new GenericParameter(owner));
                        return owner.GenericParameters[g.Position];
                    case GenericInstanceType i:
                        var gi = new GenericInstanceType(Named(i.ElementType));
                        foreach (var a in i.GenericArguments) gi.GenericArguments.Add(Type(a, method, type));
                        return gi;
                    case ArrayType a:
                        var at = new ArrayType(Type(a.ElementType, method, type), a.Rank);
                        if (!a.IsVector) for (int d = 0; d < a.Rank; d++) at.Dimensions[d] = a.Dimensions[d];
                        return at;
                    case ByReferenceType r: return new ByReferenceType(Type(r.ElementType, method, type));
                    case PointerType p: return new PointerType(Type(p.ElementType, method, type));
                    case PinnedType p: return new PinnedType(Type(p.ElementType, method, type));
                    case SentinelType s: return new SentinelType(Type(s.ElementType, method, type));
                    case RequiredModifierType q: return new RequiredModifierType(Named(q.ModifierType), Type(q.ElementType, method, type));
                    case OptionalModifierType o: return new OptionalModifierType(Named(o.ModifierType), Type(o.ElementType, method, type));
                    case FunctionPointerType f:
                        var fp = new FunctionPointerType { HasThis = f.HasThis, ExplicitThis = f.ExplicitThis, CallingConvention = f.CallingConvention, ReturnType = Type(f.ReturnType, method, type) };
                        foreach (var x in f.Parameters) fp.Parameters.Add(new ParameterDefinition(Type(x.ParameterType, method, type)));
                        return fp;
                    default: return Named(t);
                }
            }

            public MethodReference Method(MethodReference m, IGenericParameterProvider method, IGenericParameterProvider type)
            {
                if (m is GenericInstanceMethod gm)
                {
                    var made = new GenericInstanceMethod(Method(gm.ElementMethod, method, type));
                    foreach (var a in gm.GenericArguments) made.GenericArguments.Add(Type(a, method, type));
                    return made;
                }
                var decl = Type(m.DeclaringType, method, type);
                if (decl is TypeDefinition own && own.Module == M)
                {
                    var same = own.Methods.FirstOrDefault(x => x.Name == m.Name && S(x) == S(m));
                    if (same != null) return same;
                }
                var r = new MethodReference(m.Name, M.TypeSystem.Void, decl) { HasThis = m.HasThis, ExplicitThis = m.ExplicitThis, CallingConvention = m.CallingConvention };
                foreach (var _ in m.GenericParameters) r.GenericParameters.Add(new GenericParameter(r));
                var e = Element(decl);
                r.ReturnType = Type(m.ReturnType, r, e);
                foreach (var p in m.Parameters) r.Parameters.Add(new ParameterDefinition(Type(p.ParameterType, r, e)));
                return r;
            }

            public FieldReference Field(FieldReference f, IGenericParameterProvider method, IGenericParameterProvider type)
            {
                var decl = Type(f.DeclaringType, method, type);
                return new FieldReference(f.Name, Type(f.FieldType, null, Element(decl)), decl);
            }
        }

        Into generatedInto;
        Into GI => generatedInto ?? (generatedInto = new Into(this, G));

        // ---- classes the engine lacks ------------------------------------------------------------------

        /// <summary>The bridge's copy of a class the engine lacks, taken from the game's own engine DLLs.</summary>
        TypeDefinition Ghost(TypeReference t)
        {
            var full = t.FullName;
            if (ghosts.TryGetValue(full, out var g)) return g;
            if (!original.TryGetValue(full, out var o)) return Empty(t);
            TypeDefinition parent = null;
            if (o.DeclaringType != null)
            {
                // nested in a class the engine does have: the copy lives in a holder of its own
                parent = HostHasType(o.DeclaringType) ? null : Ghost(o.DeclaringType);
                if (ghosts.TryGetValue(full, out g)) return g;
            }
            var access = parent == null ? TypeAttributes.Public : TypeAttributes.NestedPublic;
            var name = o.DeclaringType != null && parent == null ? Safe(full) : o.Name;
            g = new TypeDefinition(parent == null ? (o.DeclaringType == null ? o.Namespace : "Unidroid.Bridged") : "", name,
                (o.Attributes & ~TypeAttributes.VisibilityMask & ~TypeAttributes.HasSecurity) | access);
            ghosts[full] = g;
            foreach (var p in o.GenericParameters) g.GenericParameters.Add(new GenericParameter(p.Name, g) { Attributes = p.Attributes });
            if (parent == null) G.Types.Add(g); else parent.NestedTypes.Add(g);
            if (o.HasLayoutInfo) { g.ClassSize = o.ClassSize; g.PackingSize = o.PackingSize; }
            // value types and enums must be recognisable at once; the rest waits, as classes refer to each other
            if (o.BaseType != null) g.BaseType = GI.Type(o.BaseType, null, g);
            Result.Types++;
            pending.Enqueue(() => Fill(o, g));
            return g;
        }

        /// <summary>Classes of newer engines that only the game's menus name (UI Toolkit makes elements by name), with what describes them there.</summary>
        public void Menus(IEnumerable<string> elements)
        {
            foreach (var n in elements)
            {
                if (host.ContainsKey(n) || gameTypes.ContainsKey(n) || !original.TryGetValue(n, out var o) || o.IsAbstract || o.HasGenericParameters) continue;
                Ghost(o); foreach (var d in o.NestedTypes) if (d.Name == "UxmlSerializedData" || d.Name == "UxmlFactory" || d.Name == "UxmlTraits") Ghost(d);
            }
            Drain();
        }

        /// <summary>A class not even the game's engine DLLs define (stripped by Unity): only its name is needed.</summary>
        TypeDefinition Empty(TypeReference t)
        {
            var name = t.DeclaringType == null ? t.Name : Safe(t.FullName);
            var g = new TypeDefinition(t.DeclaringType == null ? t.Namespace : "Unidroid.Bridged", name, TypeAttributes.Public | TypeAttributes.Class | (t.IsValueType ? TypeAttributes.Sealed | TypeAttributes.SequentialLayout : 0))
            { BaseType = t.IsValueType ? Core("ValueType") : G.TypeSystem.Object };
            foreach (var _ in t.GenericParameters) g.GenericParameters.Add(new GenericParameter(g));
            if (t.IsValueType) { g.ClassSize = 1; g.PackingSize = 0; }
            ghosts[t.FullName] = g; G.Types.Add(g); hollow.Add(g); Result.Types++;
            return g;
        }

        // ---- classes nothing on the phone has ----------------------------------------------------------

        /// <summary>
        /// A class that is in none of the libraries the phone loads: Windows.Forms and other parts of desktop .NET, or a
        /// DLL the game doesn't ship. A PC notices only when such code runs; the engine refuses the whole DLL.
        /// </summary>
        bool Nowhere(TypeReference t)
        {
            var o = Outer(t);
            var scope = (o.Scope as AssemblyNameReference)?.Name ?? (o.Scope as ModuleDefinition)?.Assembly?.Name.Name;
            if (frameworkAssemblies.Count == 0 || scope == null || scope == GeneratedName || o is GenericParameter) return false;
            return !framework.ContainsKey(o.FullName) && !gameTypes.ContainsKey(o.FullName) && !IsEngineName(t) && !hostAssemblies.Contains(scope)
                && (Homeless(scope) || gameAssemblies.Contains(scope));
        }

        /// <summary>An empty class of that name and kind, so that everything around it loads. It gets the members the game names.</summary>
        TypeDefinition Hollow(TypeReference t)
        {
            var full = t.FullName;
            if (ghosts.TryGetValue(full, out var g)) return g;
            var parent = t.DeclaringType == null ? null : Hollow(t.DeclaringType);
            desktop.TryGetValue(full, out var o);
            bool value = o != null ? o.IsValueType : t.IsValueType, face = o != null ? o.IsInterface : interfaces.Contains(full);
            var kind = face ? TypeAttributes.Interface | TypeAttributes.Abstract : value ? TypeAttributes.Sealed | TypeAttributes.SequentialLayout : TypeAttributes.Class;
            g = new TypeDefinition(parent == null ? t.Namespace : "", t.Name, kind | (parent == null ? TypeAttributes.Public : TypeAttributes.NestedPublic));
            ghosts[full] = g; hollow.Add(g); Result.Hollow++;
            if (parent == null) G.Types.Add(g); else parent.NestedTypes.Add(g);
            int tick = t.Name.LastIndexOf('`');
            if (tick > 0 && int.TryParse(t.Name.Substring(tick + 1), out var arity)) for (int i = 0; i < arity; i++) g.GenericParameters.Add(new GenericParameter("T" + i, g));
            if (face) return g;
            if (o != null && o.IsEnum)
            {
                g.BaseType = Core("Enum"); g.IsAutoLayout = true;
                foreach (var f in o.Fields)
                {
                    var c = new FieldDefinition(f.Name, f.Attributes, f.Name == "value__" ? GI.Type(f.FieldType, null, g) : g);
                    if (f.HasConstant) c.Constant = f.Constant;
                    g.Fields.Add(c);
                }
                return g;
            }
            if (value) { g.BaseType = Core("ValueType"); g.ClassSize = 1; g.PackingSize = 0; return g; }
            g.BaseType = o?.BaseType == null ? G.TypeSystem.Object : GI.Type(o.BaseType, null, g);
            if (Element(g.BaseType).FullName == "System.MulticastDelegate")
            {
                g.IsSealed = true;
                foreach (var m in o.Methods)
                {
                    var c = new MethodDefinition(m.Name, (m.Attributes & ~MethodAttributes.MemberAccessMask) | MethodAttributes.Public, G.TypeSystem.Void) { ImplAttributes = m.ImplAttributes, HasThis = m.HasThis };
                    c.ReturnType = GI.Type(m.ReturnType, c, g);
                    foreach (var p in m.Parameters) c.Parameters.Add(new ParameterDefinition(p.Name, p.Attributes & ~ParameterAttributes.HasFieldMarshal & ~ParameterAttributes.HasDefault, GI.Type(p.ParameterType, c, g)));
                    g.Methods.Add(c);
                }
            }
            return g;
        }

        /// <summary>Gives an empty class a function the game calls or overrides on it; it does nothing but report.</summary>
        void Member(TypeDefinition g, MethodReference m)
        {
            if (g.BaseType != null && Element(g.BaseType).FullName == "System.MulticastDelegate") return;
            var c = new MethodDefinition(m.Name, MethodAttributes.Public | MethodAttributes.HideBySig | (m.HasThis ? 0 : MethodAttributes.Static), G.TypeSystem.Void) { HasThis = m.HasThis, CallingConvention = m.CallingConvention };
            foreach (var _ in m.GenericParameters) c.GenericParameters.Add(new GenericParameter(c));
            c.ReturnType = GI.Type(m.ReturnType, c, g);
            foreach (var p in m.Parameters) c.Parameters.Add(new ParameterDefinition(GI.Type(p.ParameterType, c, g)));
            var sig = S(c);
            if (g.Methods.Any(x => S(x) == sig)) return;
            if (m.Name == ".ctor" || m.Name == ".cctor") c.Attributes |= MethodAttributes.SpecialName | MethodAttributes.RTSpecialName;
            else if (g.IsInterface) c.Attributes |= MethodAttributes.Abstract | MethodAttributes.Virtual | MethodAttributes.NewSlot;
            else if (m.HasThis && desktop.TryGetValue(Element(m.DeclaringType).FullName, out var o) && o.Methods.FirstOrDefault(x => x.IsVirtual && !x.IsFinal && S(x) == sig) is MethodDefinition was)
            {
                c.Attributes |= MethodAttributes.Virtual | (was.IsNewSlot ? MethodAttributes.NewSlot : 0);
                if (was.IsFamily || was.IsFamilyOrAssembly) c.IsFamily = true;   // an override may not be less visible than this
            }
            g.Methods.Add(c);
            if (c.IsStatic && Element(m.DeclaringType).FullName == "System.Security.Cryptography.ProtectedData" && c.Parameters.Count > 0 && c.ReturnType.FullName == c.Parameters[0].ParameterType.FullName)
            {   // Windows keeps such data to one user; here every app's files are its own already
                var il = c.Body.GetILProcessor(); il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Ret); return;
            }
            if (!c.IsAbstract) Stub(c, Element(m.DeclaringType).FullName + "::" + sig);
        }

        void Member(TypeDefinition g, FieldReference f, bool isStatic)
        {
            if (g.Fields.Any(x => x.Name == f.Name)) return;
            g.Fields.Add(new FieldDefinition(f.Name, FieldAttributes.Public | (isStatic ? FieldAttributes.Static : 0), GI.Type(f.FieldType, null, g)));
            if (!isStatic) { g.ClassSize = -1; g.PackingSize = -1; }
        }

        bool IsHollow(TypeReference t, out TypeDefinition g) => ghosts.TryGetValue(Element(t).FullName, out g) && hollow.Contains(g);

        /// <summary>
        /// What a class overrides must exist below it. An empty base class gets the function it had on the PC; where that
        /// isn't known, the function starts a line of its own.
        /// </summary>
        void Overrides(TypeDefinition t)
        {
            var steps = new List<TypeReference>(); TypeReference b = t.BaseType;
            for (int i = 0; i < 40 && b != null; i++)
            {
                var e = Element(b); steps.Add(e);
                b = gameTypes.TryGetValue(e.FullName, out var own) ? own.BaseType : desktop.TryGetValue(e.FullName, out var o) && ghosts.ContainsKey(e.FullName) ? o.BaseType : null;
            }
            if (!steps.Any(s => IsHollow(s, out _))) return;
            foreach (var m in t.Methods.Where(x => x.IsVirtual && !x.IsNewSlot && !ObjectMembers.Contains(x.Name)))
            {
                var sig = S(m); bool found = false;
                foreach (var s in steps)
                {
                    if (gameTypes.TryGetValue(s.FullName, out var own)) { if (own.Methods.Any(x => x.IsVirtual && x.IsNewSlot && S(x) == sig)) { found = true; break; } continue; }
                    if (!IsHollow(s, out var g)) { found = true; break; }   // a real .NET class
                    if (!desktop.TryGetValue(s.FullName, out var o)) break;
                    var had = o.Methods.FirstOrDefault(x => x.IsVirtual && x.IsNewSlot && S(x) == sig);
                    if (had == null) continue;
                    Member(g, had); found = true; break;
                }
                if (!found) m.IsNewSlot = true;
            }
        }

        TypeReference Core(string name) => new TypeReference("System", name, G, G.TypeSystem.CoreLibrary, false);

        void Fill(TypeDefinition o, TypeDefinition g)
        {
            for (int i = 0; i < o.GenericParameters.Count; i++)
                foreach (var c in o.GenericParameters[i].Constraints)
                    g.GenericParameters[i].Constraints.Add(new GenericParameterConstraint(GI.Type(c.ConstraintType, null, g)));
            foreach (var i in o.Interfaces) g.Interfaces.Add(new InterfaceImplementation(GI.Type(i.InterfaceType, null, g)));
            foreach (var f in o.Fields)
            {
                var c = new FieldDefinition(f.Name, (f.Attributes & ~FieldAttributes.FieldAccessMask & ~FieldAttributes.HasFieldMarshal) | FieldAttributes.Public, GI.Type(f.FieldType, null, g));
                if (f.HasConstant) c.Constant = f.Constant;
                if (f.HasLayoutInfo) c.Offset = f.Offset;
                if (f.InitialValue != null && f.InitialValue.Length > 0) c.InitialValue = f.InitialValue;
                // the engine fills public fields from a game's data, and those with a mark; everything is public here
                bool marked = false;
                foreach (var k in f.CustomAttributes)
                    if (k.AttributeType.Name == "SerializeField" || k.AttributeType.Name == "SerializeReference") { c.CustomAttributes.Add(new CustomAttribute(GI.Method(k.Constructor, null, null))); marked = true; }
                if (!marked && !f.IsPublic && !f.IsStatic && !f.IsLiteral && !o.IsEnum) c.IsNotSerialized = true;
                g.Fields.Add(c);
            }
            // every method exists before any body is copied, so bodies can call each other
            var bodies = new List<(MethodDefinition from, MethodDefinition to)>();
            foreach (var m in o.Methods)
            {
                var c = new MethodDefinition(m.Name, (m.Attributes & ~MethodAttributes.MemberAccessMask & ~MethodAttributes.PInvokeImpl & ~MethodAttributes.HasSecurity & ~MethodAttributes.RequireSecObject) | MethodAttributes.Public, G.TypeSystem.Void)
                { ImplAttributes = m.IsRuntime ? m.ImplAttributes : m.ImplAttributes & ~MethodImplAttributes.InternalCall & ~MethodImplAttributes.CodeTypeMask & ~MethodImplAttributes.Unmanaged, HasThis = m.HasThis, ExplicitThis = m.ExplicitThis, CallingConvention = m.CallingConvention };
                foreach (var p in m.GenericParameters) c.GenericParameters.Add(new GenericParameter(p.Name, c) { Attributes = p.Attributes });
                for (int i = 0; i < m.GenericParameters.Count; i++)
                    foreach (var k in m.GenericParameters[i].Constraints) c.GenericParameters[i].Constraints.Add(new GenericParameterConstraint(GI.Type(k.ConstraintType, c, g)));
                c.ReturnType = GI.Type(m.ReturnType, c, g);
                foreach (var p in m.Parameters) c.Parameters.Add(new ParameterDefinition(p.Name, p.Attributes & ~ParameterAttributes.HasFieldMarshal & ~ParameterAttributes.HasDefault, GI.Type(p.ParameterType, c, g)));
                if (m.IsVirtual && (m.IsFamily || m.IsFamilyOrAssembly)) c.IsFamilyOrAssembly = true;   // an override may not be less visible than this
                if (m.IsVirtual && !m.IsNewSlot && !ObjectMembers.Contains(m.Name) && Root(o.BaseType, S(m)) is MethodDefinition root) { c.IsPublic = true; g.Interfaces.Add(new InterfaceImplementation(Face(root).DeclaringType)); }
                g.Methods.Add(c);
                bodies.Add((m, c));
            }
            foreach (var (m, c) in bodies)
            {
                foreach (var v in m.Overrides)
                    if (Reachable(v)) c.Overrides.Add(GI.Method(v, c, g));
                if (c.IsAbstract || c.IsRuntime) continue;
                Copy(m, c, g);
            }
            Complete(g, GI);
        }

        /// <summary>A method both sides can name: on the engine, or on a class the bridge copies.</summary>
        bool Reachable(MethodReference m)
        {
            var e = Element(m.DeclaringType);
            return !IsEngineName(e) || !HostHasType(e) || HostHas(e.FullName, S(m.GetElementMethod()));
        }

        // ---- the same thing with another type ----------------------------------------------------------

        // Between versions Unity made whole numbers into fractions, numbers into enums and pairs of coordinates into
        // sets of four (a font's size is an int in 2021 and a float since 2023; UIVertex.uv0 a Vector2 until 2020). To
        // .NET that is another function or field; the value is still the one asked for, so it's converted on the way,
        // as the C# compiler would do with the game's source.

        /// <summary>What kind of number a type is: that of its values for an enum, Void for everything else.</summary>
        MetadataType Number(TypeReference t)
        {
            if (t.MetadataType >= MetadataType.SByte && t.MetadataType <= MetadataType.Double) return t.MetadataType;
            return Known(t) is TypeDefinition d && d.IsEnum ? d.Fields.First(f => !f.IsStatic).FieldType.MetadataType : MetadataType.Void;
        }
        TypeDefinition Known(TypeReference t) => t is TypeSpecification ? null : host.TryGetValue(Moved(t.FullName), out var d) || original.TryGetValue(t.FullName, out d) ? d : null;

        /// <summary>How a value of one type becomes one of the other: false if it can't; both results null if nothing is to be done.</summary>
        bool Way(TypeReference from, TypeReference to, out OpCode? number, out MethodDefinition operation)
        {
            number = null; operation = null;
            string x = MovedName(from), y = MovedName(to);
            if (x == y) return true;
            MetadataType a = Number(from), b = Number(to);
            if (a != MetadataType.Void && b != MetadataType.Void) { number = Conversion(a, b); return true; }
            foreach (var home in new[] { Known(from), Known(to) })
                if (home != null && (operation = home.Methods.FirstOrDefault(m => m.Name == "op_Implicit" && m.Parameters.Count == 1 && MovedName(m.Parameters[0].ParameterType) == x && MovedName(m.ReturnType) == y)) != null) return true;
            // two names for one kind of event: the game only uses what they have in common
            return Known(from)?.BaseType is TypeReference p && Known(to)?.BaseType is TypeReference q && p.FullName == q.FullName && p.FullName.StartsWith("UnityEngine.Events.UnityEvent`");
        }
        /// <summary>The instruction that makes one kind of number into another, null where they are kept alike.</summary>
        static OpCode? Conversion(MetadataType a, MetadataType b)
        {
            if (a == b) return null;
            bool plain = a == MetadataType.Byte || a == MetadataType.UInt16 || a == MetadataType.UInt32;
            switch (b)
            {
                case MetadataType.SByte: return OpCodes.Conv_I1; case MetadataType.Byte: return OpCodes.Conv_U1;
                case MetadataType.Int16: return OpCodes.Conv_I2; case MetadataType.UInt16: return OpCodes.Conv_U2;
                case MetadataType.Int32: return OpCodes.Conv_I4; case MetadataType.UInt32: return OpCodes.Conv_U4;
                case MetadataType.Int64: case MetadataType.UInt64: return plain ? OpCodes.Conv_U8 : OpCodes.Conv_I8;
                case MetadataType.Single: return OpCodes.Conv_R4; default: return OpCodes.Conv_R8;
            }
        }
        /// <summary>The engine's function of that name whose types can all be converted, the closest one.</summary>
        MethodDefinition Twin(TypeReference e, MethodReference m)
        {
            MethodDefinition best = null; int fewest = int.MaxValue;
            for (var name = e.FullName; name != null && m.GenericParameters.Count == 0 && host.TryGetValue(Moved(name), out var h) && !h.HasGenericParameters; name = m.Name == ".ctor" || h.BaseType == null ? null : Element(h.BaseType).FullName)
                foreach (var x in h.Methods)
                {
                    if (x.Name != m.Name || x.HasThis != m.HasThis || x.HasGenericParameters || x.Parameters.Count != m.Parameters.Count || x.Name == ".ctor" && !h.IsValueType) continue;
                    if (!Way(x.ReturnType, m.ReturnType, out _, out _)) continue;
                    int changed = x.Parameters.Zip(m.Parameters, (p, q) => MovedName(p.ParameterType) == MovedName(q.ParameterType) ? 0 : Way(q.ParameterType, p.ParameterType, out _, out _) ? 1 : 100).Sum();
                    if (changed < 100 && changed < fewest) { best = x; fewest = changed; }
                }
            return best;
        }
        FieldDefinition Twin(FieldReference f)
        {
            for (var name = Element(f.DeclaringType).FullName; name != null && host.TryGetValue(Moved(name), out var h); name = h.BaseType == null ? null : Element(h.BaseType).FullName)
                foreach (var x in h.Fields)
                    if (x.Name == f.Name && !x.IsLiteral) return !h.HasGenericParameters && Way(x.FieldType, f.FieldType, out _, out _) && Way(f.FieldType, x.FieldType, out _, out _) ? x : null;
            return null;
        }
        /// <summary>The step between the two, if there is one.</summary>
        Instruction Step(ILProcessor il, TypeReference from, TypeReference to, Into into)
        {
            Way(from, to, out var number, out var operation);
            return number is OpCode n ? il.Create(n) : operation != null ? il.Create(OpCodes.Call, into.Method(operation, null, null)) : null;
        }

        // ---- functions written for this (NewerUnity.cs) ------------------------------------------------

        readonly Dictionary<string, List<MethodDefinition>> answers = new Dictionary<string, List<MethodDefinition>>();
        /// <summary>The library with those functions: public static ones in classes marked [StandsIn("engine class")].</summary>
        public ModuleDefinition Answers
        {
            set
            {
                foreach (var t in value.Types)
                    if (t.CustomAttributes.FirstOrDefault(a => a.AttributeType.Name == "StandsInAttribute") is CustomAttribute mark)
                    {
                        var since = mark.ConstructorArguments[1].Value as string;
                        if (since != null && (!Knows(original, since) || Knows(host, since))) continue;
                        foreach (var m in t.Methods.Where(m => m.IsPublic && m.IsStatic))
                        {
                            var key = (string)mark.ConstructorArguments[0].Value + "::" + m.Name;
                            if (since != null) { changed.Add(key); exact.Add(m); }
                            if (!answers.TryGetValue(key, out var all)) answers[key] = all = new List<MethodDefinition>();
                            all.Add(m);
                        }
                    }
            }
        }
        readonly HashSet<string> changed = new HashSet<string>(); readonly HashSet<MethodDefinition> exact = new HashSet<MethodDefinition>();
        /// <summary>Whether a value can go into one of our functions; those for changed functions take the very same types only.</summary>
        bool Takes(MethodDefinition ours, int at, TypeReference theirs) =>
            exact.Contains(ours) ? ours.Parameters[at].ParameterType.FullName == theirs.FullName : Way(theirs, ours.Parameters[at].ParameterType, out _, out _);
        static bool Knows(Dictionary<string, TypeDefinition> library, string function)
        {
            int at = function.IndexOf("::", StringComparison.Ordinal);
            return library.TryGetValue(function.Substring(0, at), out var t) && t.Methods.Any(m => m.Name == function.Substring(at + 2));
        }
        /// <summary>The engine has a function of this name, but did something else then.</summary>
        bool Changed(TypeReference e, MethodReference m) =>
            changed.Contains(e.FullName + "::" + (m.Name == ".ctor" ? "New" : m.Name)) && (m.Name == ".ctor" ? Maker(e, m) : Answer(e, m)) != null;
        MethodDefinition Maker(TypeReference e, MethodReference m) =>
            answers.TryGetValue(e.FullName + "::New", out var all) ? all.FirstOrDefault(x => x.Parameters.Count == m.Parameters.Count && m.Parameters.All(p => Takes(x, p.Index, p.ParameterType))) : null;
        /// <summary>A struct of ours laid out like one the engine doesn't have, taken by address.</summary>
        static bool Lookalike(TypeReference ours, TypeReference theirs) => ours is ByReferenceType r && Outer(r.ElementType) is TypeDefinition && Element(theirs is ByReferenceType b ? b.ElementType : theirs).Name == r.ElementType.Name;
        MethodDefinition Answer(TypeReference e, MethodReference m)
        {
            if (m.HasGenericParameters || !answers.TryGetValue(e.FullName + "::" + m.Name, out var all)) return null;
            int self = m.HasThis ? 1 : 0;
            return all.FirstOrDefault(x => x.Parameters.Count == m.Parameters.Count + self && Way(x.ReturnType, m.ReturnType, out _, out _) &&
                (self == 0 || !IsAddress(x.Parameters[0].ParameterType) || AddressOf(e.FullName) != null) &&
                m.Parameters.All(p => Lookalike(x.Parameters[p.Index + self].ParameterType, p.ParameterType) || Takes(x, p.Index + self, p.ParameterType)
                    || x.Parameters[p.Index + self].ParameterType.MetadataType == MetadataType.Object && !p.ParameterType.IsValueType && !(p.ParameterType is ByReferenceType) && !p.ParameterType.ContainsGenericParameter));
        }
        /// <summary>A constructor the engine lacks, called by a class built on that one: "Based" takes the object, then the same as it.</summary>
        MethodDefinition Basis(TypeReference e, MethodReference m) =>
            m.Name == ".ctor" && answers.TryGetValue(e.FullName + "::Based", out var all) ? all.FirstOrDefault(x => x.Parameters.Count == m.Parameters.Count + 1 && m.Parameters.All(p => Takes(x, p.Index + 1, p.ParameterType))) : null;
        static bool IsAddress(TypeReference t) => t.MetadataType == MetadataType.IntPtr;
        /// <summary>Where an engine object keeps the address of its native half.</summary>
        FieldDefinition AddressOf(string engineClass)
        {
            for (var name = engineClass; name != null && host.TryGetValue(name, out var t); name = t.BaseType?.FullName)
                if (t.Fields.FirstOrDefault(f => !f.IsStatic && IsAddress(f.FieldType) && (f.Name == "m_Ptr" || f.Name == "m_CachedPtr")) is FieldDefinition f0) return f0;
            return null;
        }
        MethodReference Ours(MethodDefinition m)
        {
            var name = m.Module.Assembly.Name;
            var home = G.AssemblyReferences.FirstOrDefault(a => a.Name == name.Name);
            if (home == null) G.AssemblyReferences.Add(home = new AssemblyNameReference(name.Name, name.Version));
            TypeReference Of(TypeReference t)
            {
                if (t is ByReferenceType r) return new ByReferenceType(Of(r.ElementType));
                if (!(t is TypeDefinition d) || d.Module != m.Module) return GI.Type(t, null, null);
                return new TypeReference(d.Namespace, d.Name, G, d.DeclaringType == null ? home : null, d.IsValueType) { DeclaringType = d.DeclaringType == null ? null : Of(d.DeclaringType) };
            }
            var f = new MethodReference(m.Name, Of(m.ReturnType), Of(m.DeclaringType));
            foreach (var p in m.Parameters) f.Parameters.Add(new ParameterDefinition(Of(p.ParameterType)));
            return f;
        }
        void Ask(MethodDefinition answer, MethodReference wanted, MethodDefinition s)
        {
            s.Body = new MethodBody(s) { InitLocals = true };
            var il = s.Body.GetILProcessor(); int self = wanted.HasThis ? 1 : 0;
            for (int i = 0; i < answer.Parameters.Count; i++)
            {
                var ours = answer.Parameters[i].ParameterType;
                if (i < self)
                {
                    if (s.HasThis) il.Emit(OpCodes.Ldarg_0); else il.Emit(OpCodes.Ldarg, s.Parameters[0]);     // the first: a copied class' own function
                    // up to 2022 such a function belonged to the object, since then it takes the object's address in the engine
                    if (IsAddress(ours) && AddressOf(wanted.DeclaringType.FullName) is FieldDefinition f) il.Emit(OpCodes.Ldfld, new FieldReference(f.Name, GI.Type(f.FieldType, null, null), GI.Named(f.DeclaringType)));
                    continue;
                }
                bool address = i >= self && Lookalike(ours, wanted.Parameters[i - self].ParameterType) && !(wanted.Parameters[i - self].ParameterType is ByReferenceType);
                il.Emit(address ? OpCodes.Ldarga : OpCodes.Ldarg, s.Parameters[s.HasThis ? i - self : i]);
                if (i >= self && !Lookalike(ours, wanted.Parameters[i - self].ParameterType) && Step(il, wanted.Parameters[i - self].ParameterType, ours, GI) is Instruction step) il.Append(step);
            }
            il.Emit(OpCodes.Call, Ours(answer));
            if (Step(il, answer.ReturnType, wanted.ReturnType, GI) is Instruction back) il.Append(back);
            il.Emit(OpCodes.Ret); Result.Answered++;
        }
        /// <summary>
        /// Font functions of Unity 6.3 and later take the font's handle first. The engine's have the same names without it
        /// and work on the current font: that one is chosen, then the engine's function called.
        /// </summary>
        bool ByHandle(TypeReference e, MethodReference m, MethodDefinition s)
        {
            if (m.HasThis || m.Parameters.Count == 0 || m.Parameters[0].ParameterType.Name != "FontFaceHandle" || !answers.TryGetValue(e.FullName + "::Use", out var use)) return false;
            var plain = new MethodReference(m.Name, m.ReturnType, m.DeclaringType);
            foreach (var p in m.Parameters.Skip(1)) plain.Parameters.Add(new ParameterDefinition(p.ParameterType));
            if (!(Twin(e, plain) is MethodDefinition engine)) return false;
            s.Body = new MethodBody(s) { InitLocals = true };
            var il = s.Body.GetILProcessor();
            il.Emit(OpCodes.Ldarga, s.Parameters[0]); il.Emit(OpCodes.Call, Ours(use[0]));
            Convert(engine, plain, s, 1);
            return true;
        }

        /// <summary>A stand-in that asks the engine's function and converts what goes in and comes out.</summary>
        void Convert(MethodDefinition engine, MethodReference wanted, MethodDefinition s, int skip = 0)
        {
            var f = new MethodReference(engine.Name, GI.Type(engine.ReturnType, null, null), GI.Named(engine.DeclaringType)) { HasThis = engine.HasThis };
            foreach (var p in engine.Parameters) f.Parameters.Add(new ParameterDefinition(GI.Type(p.ParameterType, null, null)));
            if (skip == 0) s.Body = new MethodBody(s) { InitLocals = true };
            var il = s.Body.GetILProcessor(); int first = skip + (engine.HasThis ? 1 : 0);
            void Then(Instruction i) { if (i != null) il.Append(i); }
            if (engine.HasThis) il.Emit(OpCodes.Ldarg_0);
            for (int i = 0; i < engine.Parameters.Count; i++)
            {
                il.Emit(OpCodes.Ldarg, s.Parameters[i + first]);
                Then(Step(il, wanted.Parameters[i].ParameterType, engine.Parameters[i].ParameterType, GI));
            }
            il.Emit(engine.IsVirtual && !engine.DeclaringType.IsValueType ? OpCodes.Callvirt : OpCodes.Call, f);
            Then(Step(il, engine.ReturnType, wanted.ReturnType, GI));
            il.Emit(OpCodes.Ret);
            Result.Converted++;
        }

        /// <summary>The same for a field, where it is used.</summary>
        void Convert(ILProcessor il, Instruction i, FieldReference f, FieldDefinition engine, Into into, IGenericParameterProvider method, IGenericParameterProvider type)
        {
            var there = new FieldReference(engine.Name, into.Type(engine.FieldType, null, null), into.Named(engine.DeclaringType));
            var code = i.OpCode.Code;
            Result.Converted++;
            if (code == Code.Stfld || code == Code.Stsfld)
            {
                // the instruction itself becomes the first step, so a jump to it passes both
                if (!(Step(il, f.FieldType, engine.FieldType, into) is Instruction step)) { i.Operand = there; return; }
                il.InsertAfter(i, il.Create(i.OpCode, there)); i.OpCode = step.OpCode; i.Operand = step.Operand;
                return;
            }
            bool address = code == Code.Ldflda || code == Code.Ldsflda, self = code == Code.Ldfld || code == Code.Ldflda;
            // x and y come first in all of Unity's vectors: the address of a longer one will do, for writing as well
            if (address && MovedName(f.FieldType) == "UnityEngine.Vector2" && MovedName(engine.FieldType).StartsWith("UnityEngine.Vector")) { i.Operand = there; return; }
            i.OpCode = self ? OpCodes.Ldfld : OpCodes.Ldsfld; i.Operand = there;
            var last = i; void Then(Instruction n) { if (n != null) { il.InsertAfter(last, n); last = n; } }
            Then(Step(il, engine.FieldType, f.FieldType, into));
            if (!address) return;
            var v = new VariableDefinition(into.Type(f.FieldType, method, type)); il.Body.Variables.Add(v); il.Body.InitLocals = true;
            Then(il.Create(OpCodes.Stloc, v)); Then(il.Create(OpCodes.Ldloca, v));   // good for reading only, which is what such code does nearly always
        }

        // ---- functions games may override --------------------------------------------------------------

        // Newer engines have more functions that a game's class can bring its own version of (since Unity 6 a renderer
        // hands out its settings that way). The class it derives from doesn't have them here, so whoever calls one would
        // never reach the game's. For each there is an interface with just that function; the classes overriding it get it.

        readonly Dictionary<string, MethodDefinition> faces = new Dictionary<string, MethodDefinition>();

        /// <summary>The overridable function of that kind where the game's engine introduced it; null if it's something else.</summary>
        MethodDefinition Root(TypeReference t, string signature)
        {
            var type = t == null ? null : Element(t).FullName;
            for (int i = 0; i < 40 && type != null && original.TryGetValue(type, out var o); i++)
            {
                var m = o.Methods.FirstOrDefault(x => x.IsVirtual && S(x) == signature);
                if (m != null && m.IsNewSlot) return !m.IsFinal && !m.HasGenericParameters && !o.HasGenericParameters && !o.IsInterface && host.ContainsKey(Moved(o.FullName)) && !HostHas(o.FullName, signature) ? m : null;
                type = o.BaseType == null ? null : Element(o.BaseType).FullName;
            }
            return null;
        }
        /// <summary>The same for one of the game's classes: past the game's own ones below it.</summary>
        MethodDefinition Below(TypeReference t, string signature)
        {
            for (int i = 0; i < 40 && t != null; i++) { if (!gameTypes.TryGetValue(Element(t).FullName, out var own)) return Root(t, signature); t = own.BaseType; }
            return null;
        }
        MethodDefinition Face(MethodDefinition root)
        {
            var key = root.DeclaringType.FullName + "::" + S(root);
            if (faces.TryGetValue(key, out var f)) return f;
            var t = new TypeDefinition("Unidroid.Bridged", Safe(key), TypeAttributes.Public | TypeAttributes.Interface | TypeAttributes.Abstract);
            G.Types.Add(t);
            f = new MethodDefinition(root.Name, MethodAttributes.Public | MethodAttributes.Abstract | MethodAttributes.Virtual | MethodAttributes.NewSlot | MethodAttributes.HideBySig, G.TypeSystem.Void) { HasThis = true };
            f.ReturnType = GI.Type(root.ReturnType, f, t);
            foreach (var p in root.Parameters) f.Parameters.Add(new ParameterDefinition(p.Name, p.Attributes & ~ParameterAttributes.HasFieldMarshal & ~ParameterAttributes.HasDefault, GI.Type(p.ParameterType, f, t)));
            t.Methods.Add(f); faces[key] = f;
            return f;
        }
        /// <summary>Gives one of the game's classes the interfaces for what it overrides.</summary>
        void Faces(TypeDefinition t, Into into)
        {
            if (t.BaseType == null || t.IsInterface || t.IsValueType) return;
            foreach (var m in t.Methods)
            {
                if (!m.IsVirtual || m.IsNewSlot || m.HasGenericParameters || ObjectMembers.Contains(m.Name) || !(Below(t.BaseType, S(m)) is MethodDefinition root)) continue;
                var f = Face(root).DeclaringType;
                m.IsPublic = true; t.Interfaces.Add(new InterfaceImplementation(new TypeReference(f.Namespace, f.Name, into.M, GeneratedScope(into.M), false)));
                Result.Implemented++;
            }
        }
        /// <summary>Calls the game's version where there is one, the engine's otherwise.</summary>
        MethodDefinition Latest(MethodReference m)
        {
            if (!m.HasThis || m.HasGenericParameters || m.Name == ".ctor") return null;
            var e = Element(m.DeclaringType); var sig = S(m);
            if (e.HasGenericParameters || !(Root(e, sig) is MethodDefinition root)) return null;
            var key = "latest " + e.FullName + "::" + sig;
            if (bridged.TryGetValue(key, out var s)) return s;
            var plain = Bridged(m, false); var face = Face(root);
            s = new MethodDefinition(plain.Name + "_latest", plain.Attributes, plain.ReturnType);
            foreach (var p in plain.Parameters) s.Parameters.Add(new ParameterDefinition(p.Name, ParameterAttributes.None, p.ParameterType));
            bridged[key] = s; plain.DeclaringType.Methods.Add(s);
            s.Body = new MethodBody(s) { InitLocals = true };
            var v = new VariableDefinition(face.DeclaringType); s.Body.Variables.Add(v);
            var il = s.Body.GetILProcessor(); var other = il.Create(OpCodes.Ldarg_0);
            il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Isinst, face.DeclaringType); il.Emit(OpCodes.Stloc, v); il.Emit(OpCodes.Ldloc, v); il.Emit(OpCodes.Brfalse, other);
            il.Emit(OpCodes.Ldloc, v); foreach (var p in s.Parameters.Skip(1)) il.Emit(OpCodes.Ldarg, p);
            il.Emit(OpCodes.Callvirt, face); il.Emit(OpCodes.Ret);
            il.Append(other); foreach (var p in s.Parameters.Skip(1)) il.Emit(OpCodes.Ldarg, p);
            il.Emit(OpCodes.Call, plain); il.Emit(OpCodes.Ret);
            return s;
        }

        // ---- functions and fields the engine lacks -----------------------------------------------------

        static string Safe(string name)
        {
            var s = new StringBuilder();
            foreach (var c in name) s.Append(char.IsLetterOrDigit(c) ? c : '_');
            return s.ToString();
        }

        TypeDefinition Holder(string type)
        {
            if (holders.TryGetValue(type, out var h)) return h;
            h = new TypeDefinition("Unidroid.Bridged", Safe(type) + "__", TypeAttributes.Public | TypeAttributes.Class | TypeAttributes.Abstract | TypeAttributes.Sealed | TypeAttributes.BeforeFieldInit, G.TypeSystem.Object);
            G.Types.Add(h); holders[type] = h;
            return h;
        }

        MethodDefinition Find(TypeReference declaring, string signature, out TypeDefinition where)
        {
            var name = declaring.FullName;
            for (int i = 0; i < 40 && name != null && original.TryGetValue(name, out where); i++)
            {
                var m = where.Methods.FirstOrDefault(x => S(x) == signature);
                if (m != null) return m;
                name = where.BaseType == null ? null : Element(where.BaseType).FullName;
            }
            where = null;
            return null;
        }

        /// <summary>
        /// A static function standing in for an engine function that doesn't exist: the object comes first, and a
        /// generic class' parameters come before the function's own.
        /// </summary>
        MethodDefinition Bridged(MethodReference m, bool made)
        {
            var e = Element(m.DeclaringType);
            var sig = S(m);
            var key = e.FullName + "::" + (made ? "new" : "") + sig;
            if (bridged.TryGetValue(key, out var s)) return s;
            var from = Find(e, sig, out var where);
            var holder = Holder(e.FullName);
            s = new MethodDefinition(Safe(m.Name == ".ctor" ? "New" : m.Name) + "_" + holder.Methods.Count, MethodAttributes.Public | MethodAttributes.Static | MethodAttributes.HideBySig, G.TypeSystem.Void);
            bridged[key] = s; holder.Methods.Add(s);
            var self = GI.Named(e);
            int outer = Math.Max(e.GenericParameters.Count, self.GenericParameters.Count);
            for (int i = 0; i < outer + m.GenericParameters.Count; i++) s.GenericParameters.Add(new GenericParameter("T" + i, s));
            var type = new Slice(s, 0); var method = new Slice(s, outer);
            TypeReference own = self;
            if (outer > 0) { var gi = new GenericInstanceType(self); for (int i = 0; i < outer; i++) gi.GenericArguments.Add(s.GenericParameters[i]); own = gi; }
            s.ReturnType = made ? own : GI.Type(m.ReturnType, method, type);
            if (m.HasThis && !made) s.Parameters.Add(new ParameterDefinition("self", ParameterAttributes.None, IsValue(e, self) ? new ByReferenceType(own) : own));
            foreach (var p in m.Parameters) s.Parameters.Add(new ParameterDefinition(GI.Type(p.ParameterType, method, type)));
            if (made) Make(m, s, own, type, method, key);
            else if (outer == 0 && (Answer(e, m) ?? Basis(e, m)) is MethodDefinition answer) Ask(answer, m, s);
            else if (m.Name == ".ctor" && IsValue(e, self) && Maker(e, m) != null)
            {
                s.Body = new MethodBody(s) { InitLocals = true };                             // a struct made in place
                var il = s.Body.GetILProcessor();
                foreach (var p in s.Parameters) il.Emit(OpCodes.Ldarg, p);
                il.Emit(OpCodes.Call, Bridged(m, true)); il.Emit(OpCodes.Stobj, own); il.Emit(OpCodes.Ret);
            }
            else if (outer == 0 && ByHandle(e, m, s)) { }
            else if (outer == 0 && Twin(e, m) is MethodDefinition twin) Convert(twin, m, s);
            else if (from == null || where == null || m.Name == ".ctor" && !IsValue(e, self) || where.FullName != e.FullName && outer > 0) Stub(s, key);
            else pending.Enqueue(() => Copy(from, s, null, type, method));
            return s;
        }

        /// <summary>new X(...) for a constructor the engine lacks: the plain object, filled in where that is possible.</summary>
        void Make(MethodReference m, MethodDefinition s, TypeReference own, IGenericParameterProvider type, IGenericParameterProvider method, string what)
        {
            var e = Element(m.DeclaringType);
            if (IsValue(e, own) && Maker(e, m) == null)
            {
                var fill = Bridged(m, false);
                MethodReference call = fill;
                if (fill.HasGenericParameters) { var g = new GenericInstanceMethod(fill); foreach (var p in s.GenericParameters) g.GenericArguments.Add(p); call = g; }
                s.Body = new MethodBody(s) { InitLocals = true };
                var v = new VariableDefinition(own); s.Body.Variables.Add(v);
                var il = s.Body.GetILProcessor();
                il.Emit(OpCodes.Ldloca, v); foreach (var p in s.Parameters) il.Emit(OpCodes.Ldarg, p);
                il.Emit(OpCodes.Call, call); il.Emit(OpCodes.Ldloc, v); il.Emit(OpCodes.Ret);
                return;
            }
            if (Maker(e, m) is MethodDefinition maker)
            {
                var like = new MethodReference(m.Name, m.DeclaringType, m.DeclaringType); foreach (var p in m.Parameters) like.Parameters.Add(p);
                Ask(maker, like, s); return;
            }
            if (host.TryGetValue(Moved(e.FullName), out var h) && !h.IsAbstract)
            {
                // the closest constructor that still exists: same leading parameters, the rest left at their defaults
                var near = h.Methods.Where(x => x.IsConstructor && !x.IsStatic && x.IsPublic && x.Parameters.Count <= m.Parameters.Count
                        && x.Parameters.Select(p => MovedName(p.ParameterType)).SequenceEqual(m.Parameters.Take(x.Parameters.Count).Select(p => MovedName(p.ParameterType))))
                    .OrderByDescending(x => x.Parameters.Count).FirstOrDefault();
                if (near != null)
                {
                    var ctor = new MethodReference(".ctor", G.TypeSystem.Void, own) { HasThis = true };
                    foreach (var p in near.Parameters) ctor.Parameters.Add(new ParameterDefinition(GI.Type(p.ParameterType, null, Element(own))));
                    s.Body = new MethodBody(s) { InitLocals = true };
                    var il = s.Body.GetILProcessor();
                    il.Emit(OpCodes.Ldstr, what); il.Emit(OpCodes.Call, Missing());
                    foreach (var p in s.Parameters.Take(near.Parameters.Count)) il.Emit(OpCodes.Ldarg, p);
                    il.Emit(OpCodes.Newobj, ctor); il.Emit(OpCodes.Ret);
                    Result.Stubbed++; Result.Stubs.Add(what + " (nearest constructor used)");
                    return;
                }
            }
            Stub(s, what);
        }

        bool IsValue(TypeReference e, TypeReference self) =>
            host.TryGetValue(Moved(e.FullName), out var h) ? h.IsValueType : original.TryGetValue(e.FullName, out var o) ? o.IsValueType : e.IsValueType || self.IsValueType;

        /// <summary>Part of a function's generic parameters seen as a class' or a function's own.</summary>
        sealed class Slice : IGenericParameterProvider
        {
            public Slice(MethodDefinition m, int from)
            {
                MetadataToken = m.MetadataToken; Module = m.Module;
                GenericParameters = new Mono.Collections.Generic.Collection<GenericParameter>(m.GenericParameters.Skip(from).ToList());
            }
            public bool HasGenericParameters => GenericParameters.Count > 0;
            public bool IsDefinition => true;
            public ModuleDefinition Module { get; }
            public Mono.Collections.Generic.Collection<GenericParameter> GenericParameters { get; }
            public GenericParameterType GenericParameterType => GenericParameterType.Method;
            public MetadataToken MetadataToken { get; set; }
        }

        /// <summary>
        /// Storage for a field the engine's class doesn't have: a static one works as it did (one for each variant of a
        /// generic class, with its starting value), an object's field has one value for all objects.
        /// </summary>
        FieldDefinition Aside(FieldReference f)
        {
            var e = Element(f.DeclaringType);
            var key = e.FullName + "::" + S(f);
            if (aside.TryGetValue(key, out var a)) return a;
            var o = original.TryGetValue(e.FullName, out var d) ? d : null;
            var holder = o != null && o.HasGenericParameters ? Variants(o) : Holder(e.FullName);
            a = new FieldDefinition(Safe(f.Name) + "_" + holder.Fields.Count, FieldAttributes.Public | FieldAttributes.Static, GI.Type(f.FieldType, null, holder.HasGenericParameters ? holder : null));
            aside[key] = a; holder.Fields.Add(a); Result.Fields++;
            var was = o?.Fields.FirstOrDefault(x => S(x) == S(f));
            if (was != null && (was.IsStatic || !o.HasGenericParameters)) pending.Enqueue(() => Start(o, was, holder));
            return a;
        }

        readonly Dictionary<string, (MethodDefinition, MethodDefinition)?> beside = new Dictionary<string, (MethodDefinition, MethodDefinition)?>();
        /// <summary>A field of its own for each object of an engine class that doesn't have it: functions that find it and that set it. Null where that isn't possible.</summary>
        (MethodDefinition, MethodDefinition)? Beside(FieldReference f)
        {
            var e = Element(f.DeclaringType); var key = e.FullName + "::" + S(f);
            if (beside.TryGetValue(key, out var known)) return known;
            var was = original.TryGetValue(e.FullName, out var o) && !o.HasGenericParameters && !o.IsValueType && !(f.DeclaringType is GenericInstanceType) ? o.Fields.FirstOrDefault(x => S(x) == S(f)) : null;
            if (was == null || was.IsStatic || !(BridgeType("Side") is TypeReference side)) { beside[key] = null; return null; }
            var holder = Holder(e.FullName); var t = GI.Type(f.FieldType, null, null); string name = Safe(f.Name) + "_" + holder.Methods.Count;
            MethodDefinition New(string n, TypeReference gives, params TypeReference[] takes)
            {
                var m = new MethodDefinition(n, MethodAttributes.Public | MethodAttributes.Static | MethodAttributes.HideBySig, gives);
                foreach (var x in takes) m.Parameters.Add(new ParameterDefinition(x));
                m.Body.InitLocals = true; holder.Methods.Add(m); return m;
            }
            var find = new MethodReference("At", G.TypeSystem.Void, side); find.GenericParameters.Add(new GenericParameter(find)); find.ReturnType = new ByReferenceType(find.GenericParameters[0]);
            find.Parameters.Add(new ParameterDefinition(G.TypeSystem.Object)); find.Parameters.Add(new ParameterDefinition(G.TypeSystem.Int32)); find.Parameters.Add(new ParameterDefinition(new ByReferenceType(G.TypeSystem.Boolean)));
            var call = new GenericInstanceMethod(find); call.GenericArguments.Add(t);
            var at = New("At_" + name, new ByReferenceType(t), GI.Named(e)); at.Body.Variables.Add(new VariableDefinition(G.TypeSystem.Boolean));
            var il = at.Body.GetILProcessor(); var end = il.Create(OpCodes.Ret);
            il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Ldc_I4, beside.Count + 1); il.Emit(OpCodes.Ldloca, at.Body.Variables[0]); il.Emit(OpCodes.Call, call);
            // the value every object of the class starts with
            var code = o.Methods.FirstOrDefault(m => m.Name == ".ctor" && m.HasBody)?.Body.Instructions; var based = code?.FirstOrDefault(i => i.OpCode.Code == Code.Call && ((MethodReference)i.Operand).Name == ".ctor");
            var set = based == null ? null : code.TakeWhile(i => i != based).FirstOrDefault(i => i.OpCode.Code == Code.Stfld && S((FieldReference)i.Operand) == S(f) && i.Previous?.Previous?.OpCode.Code == Code.Ldarg_0);
            if (set != null && (set.Previous.OpCode.Code == Code.Newobj ? ((MethodReference)set.Previous.Operand).Parameters.Count == 0 : set.Previous.OpCode.Code == Code.Ldstr || set.Previous.OpCode.Name.StartsWith("ldc", StringComparison.Ordinal)))
            {
                var part = new MethodDefinition("Start", MethodAttributes.Private | MethodAttributes.Static, was.FieldType) { DeclaringType = o };
                var first = Instruction.Create(OpCodes.Nop); first.OpCode = set.Previous.OpCode; first.Operand = set.Previous.Operand;
                part.Body.Instructions.Add(first); part.Body.Instructions.Add(Instruction.Create(OpCodes.Ret));
                var start = New("Start_" + name, t); pending.Enqueue(() => Copy(part, start, holder));
                il.Emit(OpCodes.Ldloc_0); il.Emit(OpCodes.Brfalse, end); il.Emit(OpCodes.Dup); il.Emit(OpCodes.Call, start); il.Emit(OpCodes.Stobj, t);
            }
            il.Append(end);
            var put = New("Put_" + name, G.TypeSystem.Void, GI.Named(e), t); il = put.Body.GetILProcessor();
            il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Call, at); il.Emit(OpCodes.Ldarg_1); il.Emit(OpCodes.Stobj, t); il.Emit(OpCodes.Ret);
            Result.Fields++; beside[key] = (at, put); return beside[key];
        }
        /// <summary>A class of this bridge, for the generated code to use.</summary>
        TypeReference BridgeType(string name)
        {
            var any = answers.Values.FirstOrDefault()?[0].Module.Assembly.Name; if (any == null) return null;
            var home = G.AssemblyReferences.FirstOrDefault(a => a.Name == any.Name); if (home == null) G.AssemblyReferences.Add(home = new AssemblyNameReference(any.Name, any.Version));
            return new TypeReference("Unidroid.Compat.EngineBridge", name, G, home, false);
        }

        readonly Dictionary<string, TypeDefinition> variants = new Dictionary<string, TypeDefinition>();
        TypeDefinition Variants(TypeDefinition o)
        {
            if (variants.TryGetValue(o.FullName, out var h)) return h;
            h = new TypeDefinition("Unidroid.Bridged", Safe(o.FullName) + "__fields`" + o.GenericParameters.Count, TypeAttributes.Public | TypeAttributes.Class | TypeAttributes.BeforeFieldInit, G.TypeSystem.Object);
            for (int i = 0; i < o.GenericParameters.Count; i++) h.GenericParameters.Add(new GenericParameter("T" + i, h));
            G.Types.Add(h); variants[o.FullName] = h;
            return h;
        }

        static TypeReference Self(TypeDefinition t)
        {
            if (!t.HasGenericParameters) return t;
            var g = new GenericInstanceType(t); foreach (var p in t.GenericParameters) g.GenericArguments.Add(p);
            return g;
        }

        /// <summary>Copies the statement of the class' static constructor that sets a field.</summary>
        void Start(TypeDefinition o, FieldDefinition f, TypeDefinition holder)
        {
            // (an object's field: what every constructor of the class starts with, if it is a new object of some kind)
            var code = o.Methods.FirstOrDefault(m => m.Name == (f.IsStatic ? ".cctor" : ".ctor") && m.HasBody)?.Body.Instructions;
            if (code == null) return;
            if (!f.IsStatic)
            {
                var at = code.FirstOrDefault(i => i.OpCode.Code == Code.Stfld && i.Operand is FieldReference t && S(t) == S(f) && i.Previous?.OpCode.Code == Code.Newobj && ((MethodReference)i.Previous.Operand).Parameters.Count == 0 && i.Previous.Previous?.OpCode.Code == Code.Ldarg_0);
                if (at == null) return;
                code = new Mono.Collections.Generic.Collection<Instruction> { at.Previous, Instruction.Create(OpCodes.Stsfld, (FieldReference)at.Operand) };
            }
            var statement = new List<Instruction>(); bool plain = true; int depth = 0; List<Instruction> found = null;
            foreach (var i in code)
            {
                statement.Add(i); depth += Growth(i);
                if (i.Operand is Instruction || i.Operand is Instruction[] || i.Operand is VariableDefinition || i.OpCode.Code.ToString().StartsWith("Ldloc_") || i.OpCode.Code.ToString().StartsWith("Stloc_")) plain = false;
                if (depth > 0) continue;
                if (i.OpCode.Code == Code.Stsfld && i.Operand is FieldReference t && S(t) == S(f) && Element(t.DeclaringType).FullName == o.FullName) { found = statement; break; }
                statement = new List<Instruction>(); plain = true; depth = 0;
            }
            var what = o.FullName + "::" + f.Name + " (starting value)";
            if (found == null) { if (code.Any(i => i.OpCode.Code == Code.Stsfld && i.Operand is FieldReference t && S(t) == S(f))) Result.Stubs.Add(what); return; }
            if (!plain) { Result.Stubs.Add(what); return; }
            var part = new MethodDefinition(".cctor", MethodAttributes.Private | MethodAttributes.Static, o.Module.TypeSystem.Void) { DeclaringType = o };
            part.Body = new MethodBody(part) { InitLocals = true };
            foreach (var i in found) { var n = Instruction.Create(OpCodes.Nop); n.OpCode = i.OpCode; n.Operand = i.Operand; part.Body.Instructions.Add(n); }
            part.Body.Instructions.Add(Instruction.Create(OpCodes.Ret));
            var to = new MethodDefinition("Start_" + holder.Methods.Count, MethodAttributes.Public | MethodAttributes.Static | MethodAttributes.HideBySig, G.TypeSystem.Void);
            holder.Methods.Add(to);
            Copy(part, to, holder);
            var start = holder.Methods.FirstOrDefault(m => m.Name == ".cctor");
            if (start == null)
            {
                start = new MethodDefinition(".cctor", MethodAttributes.Private | MethodAttributes.Static | MethodAttributes.HideBySig | MethodAttributes.SpecialName | MethodAttributes.RTSpecialName, G.TypeSystem.Void);
                start.Body.GetILProcessor().Emit(OpCodes.Ret); holder.Methods.Add(start);
            }
            start.Body.Instructions.Insert(start.Body.Instructions.Count - 1, Instruction.Create(OpCodes.Call, holder.HasGenericParameters ? new MethodReference(to.Name, G.TypeSystem.Void, Self(holder)) : to));
        }

        /// <summary>How many values an instruction leaves on the stack, less those it takes.</summary>
        static int Growth(Instruction i)
        {
            int n = 0;
            if (i.Operand is MethodReference m && i.OpCode.FlowControl == FlowControl.Call)
            {
                n -= m.Parameters.Count + (m.HasThis && i.OpCode.Code != Code.Newobj ? 1 : 0);
                return n + (i.OpCode.Code == Code.Newobj || m.ReturnType.MetadataType != MetadataType.Void ? 1 : 0);
            }
            switch (i.OpCode.StackBehaviourPop)
            {
                case StackBehaviour.Pop0: case StackBehaviour.Varpop: case StackBehaviour.PopAll: break;
                case StackBehaviour.Pop1: case StackBehaviour.Popi: case StackBehaviour.Popref: n -= 1; break;
                case StackBehaviour.Pop1_pop1: case StackBehaviour.Popi_pop1: case StackBehaviour.Popi_popi: case StackBehaviour.Popi_popi8: case StackBehaviour.Popi_popr4: case StackBehaviour.Popi_popr8: case StackBehaviour.Popref_pop1: case StackBehaviour.Popref_popi: n -= 2; break;
                default: n -= 3; break;
            }
            switch (i.OpCode.StackBehaviourPush)
            {
                case StackBehaviour.Push0: case StackBehaviour.Varpush: break;
                case StackBehaviour.Push1_push1: n += 2; break;
                default: n += 1; break;
            }
            return n;
        }

        void Stub(MethodDefinition m, string what)
        {
            m.Body = new MethodBody(m) { InitLocals = true };
            var il = m.Body.GetILProcessor();
            il.Emit(OpCodes.Ldstr, what);
            il.Emit(OpCodes.Call, Missing());
            for (int i = 0; i < m.Parameters.Count; i++)
                if (m.Parameters[i].IsOut && m.Parameters[i].ParameterType is ByReferenceType r)
                { il.Emit(OpCodes.Ldarg, m.Parameters[i]); il.Emit(OpCodes.Initobj, r.ElementType); }
            if (m.ReturnType is ByReferenceType || m.ReturnType.IsPointer) { il.Emit(OpCodes.Ldc_I4_0); il.Emit(OpCodes.Conv_U); }
            else if (m.ReturnType.MetadataType != MetadataType.Void)
            {
                var v = new VariableDefinition(m.ReturnType); m.Body.Variables.Add(v);
                il.Emit(OpCodes.Ldloc, v);
            }
            il.Emit(OpCodes.Ret);
            Result.Stubbed++; Result.Stubs.Add(what);
        }

        /// <summary>void Unidroid.Bridged.Missing.Report(string): calls the handler the loader sets, if any.</summary>
        MethodDefinition Missing()
        {
            if (missing != null) return missing;
            var t = new TypeDefinition("Unidroid.Bridged", "Missing", TypeAttributes.Public | TypeAttributes.Class | TypeAttributes.Abstract | TypeAttributes.Sealed, G.TypeSystem.Object);
            G.Types.Add(t);
            var core = G.TypeSystem.CoreLibrary;
            var action = new TypeReference("System", "Action`1", G, core, false); action.GenericParameters.Add(new GenericParameter(action));
            var ofString = new GenericInstanceType(action); ofString.GenericArguments.Add(G.TypeSystem.String);
            var handler = new FieldDefinition("Handler", FieldAttributes.Public | FieldAttributes.Static, ofString); t.Fields.Add(handler);
            var invoke = new MethodReference("Invoke", G.TypeSystem.Void, ofString) { HasThis = true };
            invoke.Parameters.Add(new ParameterDefinition(action.GenericParameters[0]));
            missing = new MethodDefinition("Report", MethodAttributes.Public | MethodAttributes.Static, G.TypeSystem.Void);
            missing.Parameters.Add(new ParameterDefinition("what", ParameterAttributes.None, G.TypeSystem.String)); t.Methods.Add(missing);
            var il = missing.Body.GetILProcessor(); var end = il.Create(OpCodes.Ret);
            il.Emit(OpCodes.Ldsfld, handler); il.Emit(OpCodes.Brfalse, end);
            il.Emit(OpCodes.Ldsfld, handler); il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Callvirt, invoke);
            il.Append(end);
            return missing;
        }

        // ---- copying code ------------------------------------------------------------------------------

        /// <summary>
        /// Objects have 64-bit numbers in newer versions; here they still are the 32-bit ones. Unity's own way from one to
        /// the other adds a mark in 6000.4 and only throws in 6000.7, so here it is the plain number: 0 stays "none".
        /// </summary>
        bool Numbered(MethodDefinition from, MethodDefinition to)
        {
            var raw = to.DeclaringType.Fields.FirstOrDefault(f => !f.IsStatic && f.FieldType.MetadataType == MetadataType.UInt64);
            if (raw == null || from.Parameters.Count != 1) return false;
            to.Body = new MethodBody(to) { InitLocals = true }; var il = to.Body.GetILProcessor();
            if (from.Parameters[0].ParameterType.MetadataType == MetadataType.Int32)
            {
                var v = new VariableDefinition(to.ReturnType); to.Body.Variables.Add(v);
                il.Emit(OpCodes.Ldloca, v); il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Conv_U4); il.Emit(OpCodes.Conv_U8); il.Emit(OpCodes.Stfld, raw); il.Emit(OpCodes.Ldloc, v);
            }
            else if (from.ReturnType.MetadataType == MetadataType.Int32) { il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Ldfld, raw); il.Emit(OpCodes.Conv_I4); }
            else return false;
            il.Emit(OpCodes.Ret); Result.Converted++; return true;
        }

        /// <summary>
        /// The function asks the engine where something is and reads it from there. Without an answer the place is zero, and
        /// reading that ends the whole app: such a function gives its plain default instead.
        /// </summary>
        bool Unfilled(MethodDefinition from)
        {
            bool reads = false;
            foreach (var i in from.Body.Instructions)
                switch (i.OpCode.Code)
                {
                    case Code.Ldobj: case Code.Cpobj: case Code.Cpblk: case Code.Ldind_I: case Code.Ldind_I1: case Code.Ldind_I2: case Code.Ldind_I4: case Code.Ldind_I8:
                    case Code.Ldind_U1: case Code.Ldind_U2: case Code.Ldind_U4: case Code.Ldind_R4: case Code.Ldind_R8: case Code.Ldind_Ref: reads = true; break;
                }
            if (!reads) return false;
            foreach (var i in from.Body.Instructions)
            {
                if (!(i.Operand is MethodReference call) || call.DeclaringType is ArrayType) continue;
                var plain = call.GetElementMethod(); var e = Element(call.DeclaringType);
                if (!IsEngineName(e) || !plain.Parameters.Any(p => p.ParameterType is ByReferenceType r && (r.ElementType.IsPointer || r.ElementType.FullName == "System.IntPtr"))) continue;
                if (HostHasType(e) && HostHas(e.FullName, S(plain))) continue;
                var there = Find(e, S(plain), out _);
                if (there != null && !there.HasBody && Answer(there.DeclaringType, there) == null) return true;
            }
            return false;
        }

        void Copy(MethodDefinition from, MethodDefinition to, TypeDefinition owner) => Copy(from, to, owner, owner, to);

        void Copy(MethodDefinition from, MethodDefinition to, TypeDefinition owner, IGenericParameterProvider type, IGenericParameterProvider method)
        {
            var what = from.DeclaringType.FullName + "::" + from.Name;
            if (Answer(from.DeclaringType, from) is MethodDefinition answer) { Ask(answer, from, to); return; }
            if (!from.HasBody || from.Body.Instructions.Count == 0) { Stub(to, what); return; }
            if (what == "UnityEngine.EntityId::op_Implicit" || what == "UnityEngine.EntityId::From") { if (Numbered(from, to)) return; }
            if (Unfilled(from)) { Stub(to, what + " (nothing to read)"); return; }
            try
            {
                var body = new MethodBody(to) { InitLocals = from.Body.InitLocals, MaxStackSize = from.Body.MaxStackSize };
                foreach (var v in from.Body.Variables) body.Variables.Add(new VariableDefinition(GI.Type(v.VariableType, method, type)));
                var map = new Dictionary<Instruction, Instruction>();
                foreach (var i in from.Body.Instructions)
                {
                    var n = Instruction.Create(OpCodes.Nop); n.OpCode = i.OpCode; n.Operand = i.Operand;
                    map[i] = n; body.Instructions.Add(n);
                }
                // an instance function became a static one with the object first: argument numbers stay the same
                int shift = from.HasThis && !to.HasThis ? 1 : 0;
                foreach (var n in body.Instructions)
                    switch (n.Operand)
                    {
                        case Instruction target: n.Operand = map[target]; break;
                        case Instruction[] targets: n.Operand = targets.Select(x => map[x]).ToArray(); break;
                        case VariableDefinition v: n.Operand = body.Variables[v.Index]; break;
                        case ParameterDefinition p:
                            if (p.Index < 0 && shift == 0) n.Operand = body.ThisParameter;
                            else n.Operand = to.Parameters[p.Index + shift];
                            break;
                    }
                foreach (var h in from.Body.ExceptionHandlers)
                    body.ExceptionHandlers.Add(new ExceptionHandler(h.HandlerType)
                    {
                        TryStart = map[h.TryStart], TryEnd = h.TryEnd == null ? null : map[h.TryEnd],
                        HandlerStart = map[h.HandlerStart], HandlerEnd = h.HandlerEnd == null ? null : map[h.HandlerEnd],
                        FilterStart = h.FilterStart == null ? null : map[h.FilterStart],
                        CatchType = h.CatchType == null ? null : GI.Type(h.CatchType, method, type),
                    });
                to.Body = body;
                Repoint(to, GI, method, type, everything: true);
                Result.Copied++;
            }
            catch (NotSupportedException e) { Stub(to, what + " (" + e.Message + ")"); }
        }

        /// <summary>
        /// Points a body's uses of engine members at what the running engine has, or at the bridge.
        /// <paramref name="everything"/>: the body comes from another module, so each reference is rebuilt.
        /// </summary>
        int Repoint(MethodDefinition m, Into into, IGenericParameterProvider method, IGenericParameterProvider type, bool everything)
        {
            int n = 0;
            var il = m.Body.GetILProcessor();
            foreach (var i in m.Body.Instructions.ToList())
            {
                if (i.Operand is MethodReference call)
                {
                    var plain = call.GetElementMethod();
                    var e = Element(call.DeclaringType);
                    if (!(call.DeclaringType is ArrayType) && IsEngineName(e) && HostHasType(e) && (!HostHas(e.FullName, S(plain)) || Changed(e, plain)))
                    {
                        Replace(il, i, call, plain, into, method, type);
                        n++;
                    }
                    else if (everything) i.Operand = into.Method(call, method, type);
                }
                else if (i.Operand is FieldReference f)
                {
                    var e = Element(f.DeclaringType);
                    if (IsEngineName(e) && HostHasType(e) && !HostHas(e.FullName, S(f))) { Replace(il, i, f, into, method, type); n++; }
                    else if (everything) i.Operand = into.Field(f, method, type);
                }
                else if (everything && i.Operand is TypeReference t) i.Operand = into.Type(t, method, type);
                else if (everything && i.Operand is CallSite c)
                {
                    var s = new CallSite(into.Type(c.ReturnType, method, type)) { HasThis = c.HasThis, ExplicitThis = c.ExplicitThis, CallingConvention = c.CallingConvention };
                    foreach (var p in c.Parameters) s.Parameters.Add(new ParameterDefinition(into.Type(p.ParameterType, method, type)));
                    i.Operand = s;
                }
            }
            return n;
        }

        void Replace(ILProcessor il, Instruction i, MethodReference call, MethodReference plain, Into into, IGenericParameterProvider method, IGenericParameterProvider type)
        {
            var target = (i.OpCode == OpCodes.Callvirt || i.OpCode == OpCodes.Ldvirtftn ? Latest(plain) : null) ?? Bridged(plain, plain.Name == ".ctor" && i.OpCode == OpCodes.Newobj);
            MethodReference r = target;
            if (into.M != G)
            {
                var decl = new TypeReference(target.DeclaringType.Namespace, target.DeclaringType.Name, into.M, GeneratedScope(into.M), false);
                r = new MethodReference(target.Name, into.M.TypeSystem.Void, decl);
                foreach (var _ in target.GenericParameters) r.GenericParameters.Add(new GenericParameter(r));
                r.ReturnType = into.Type(target.ReturnType, r, null);
                foreach (var p in target.Parameters) r.Parameters.Add(new ParameterDefinition(into.Type(p.ParameterType, r, null)));
            }
            if (target.HasGenericParameters)
            {
                var g = new GenericInstanceMethod(r);
                if (call.DeclaringType is GenericInstanceType d) foreach (var a in d.GenericArguments) g.GenericArguments.Add(into.Type(a, method, type));
                if (call is GenericInstanceMethod c) foreach (var a in c.GenericArguments) g.GenericArguments.Add(into.Type(a, method, type));
                if (g.GenericArguments.Count != target.GenericParameters.Count) throw new NotSupportedException("generic arguments of " + plain.FullName);
                r = g;
            }
            if (i.OpCode == OpCodes.Ldvirtftn) { il.InsertBefore(i, il.Create(OpCodes.Pop)); i.OpCode = OpCodes.Ldftn; }
            else if (i.OpCode != OpCodes.Ldftn && i.OpCode != OpCodes.Ldtoken)
            {
                if (i.OpCode == OpCodes.Callvirt && i.Previous != null && i.Previous.OpCode == OpCodes.Constrained)
                { i.Previous.OpCode = OpCodes.Nop; i.Previous.Operand = null; }
                i.OpCode = OpCodes.Call;
            }
            i.Operand = r;
        }

        void Replace(ILProcessor il, Instruction i, FieldReference f, Into into, IGenericParameterProvider method, IGenericParameterProvider type)
        {
            if (i.OpCode.Code != Code.Ldtoken && (i.Previous == null || i.Previous.OpCode.OpCodeType != OpCodeType.Prefix) && Twin(f) is FieldDefinition twin) { Convert(il, i, f, twin, into, method, type); return; }
            if (i.OpCode.Code == Code.Ldfld || i.OpCode.Code == Code.Ldflda || i.OpCode.Code == Code.Stfld)
                if (Beside(f) is (MethodDefinition at, MethodDefinition put))
                {
                    if (i.Previous?.OpCode.Code == Code.Volatile) i.Previous.OpCode = OpCodes.Nop;
                    var use = i.OpCode.Code == Code.Stfld ? put : at; MethodReference there = use;
                    if (into.M != G)
                    {
                        there = new MethodReference(use.Name, into.Type(use.ReturnType, null, null), new TypeReference(use.DeclaringType.Namespace, use.DeclaringType.Name, into.M, GeneratedScope(into.M), false));
                        foreach (var x in use.Parameters) there.Parameters.Add(new ParameterDefinition(into.Type(x.ParameterType, null, null)));
                    }
                    if (i.OpCode.Code == Code.Ldfld) il.InsertAfter(i, il.Create(OpCodes.Ldobj, ((ByReferenceType)there.ReturnType).ElementType));
                    i.OpCode = OpCodes.Call; i.Operand = there; return;
                }
            var a = Aside(f);
            FieldReference r = a;
            TypeReference home = a.DeclaringType;
            if (into.M != G)
            {
                home = new TypeReference(home.Namespace, home.Name, into.M, GeneratedScope(into.M), false);
                foreach (var _ in a.DeclaringType.GenericParameters) home.GenericParameters.Add(new GenericParameter(home));
            }
            if (a.DeclaringType.HasGenericParameters)
            {
                var g = new GenericInstanceType(home);
                if (!(f.DeclaringType is GenericInstanceType d)) throw new NotSupportedException("generic arguments of " + f.FullName);
                foreach (var x in d.GenericArguments) g.GenericArguments.Add(into.Type(x, method, type));
                r = new FieldReference(a.Name, into.M == G ? a.FieldType : into.Type(a.FieldType, null, home), g);
            }
            else if (into.M != G) r = new FieldReference(a.Name, into.Type(a.FieldType, null, null), home);
            i.Operand = r;
            switch (i.OpCode.Code)
            {
                case Code.Ldfld: case Code.Ldflda:
                    var load = il.Create(i.OpCode.Code == Code.Ldfld ? OpCodes.Ldsfld : OpCodes.Ldsflda, r);
                    i.OpCode = OpCodes.Pop; i.Operand = null; il.InsertAfter(i, load);
                    break;
                case Code.Stfld:
                    i.OpCode = OpCodes.Stsfld; il.InsertAfter(i, il.Create(OpCodes.Pop));
                    break;
            }
        }

        AssemblyNameReference GeneratedScope(ModuleDefinition m)
        {
            var r = m.AssemblyReferences.FirstOrDefault(x => x.Name == GeneratedName);
            if (r == null) { r = new AssemblyNameReference(GeneratedName, new Version(1, 0, 0, 0)); m.AssemblyReferences.Add(r); }
            return r;
        }

        // ---- classes that build on engine classes ------------------------------------------------------

        /// <summary>
        /// A class deriving from an engine class (or implementing an engine interface) that gained abstract members
        /// since can't be loaded at all: give it the members it couldn't know about.
        /// </summary>
        void Complete(TypeDefinition t, Into into)
        {
            if (t.IsInterface || t.IsAbstract && t.IsSealed) return;
            var have = new HashSet<string>();
            // through a generic base the same member reads differently on each level: those are compared by count
            // (one that returns something else isn't the one asked for, whatever C# thinks of two that differ in that only)
            string Slot(MethodReference m) => m.Name + "(" + string.Join(",", m.Parameters.Select(p => MovedName(p.ParameterType))) + ")" + MovedName(m.ReturnType);
            string Count(MethodReference m) => m.Name + "/" + m.Parameters.Count;
            void Add(TypeDefinition d)
            {
                foreach (var m in d.Methods)
                {
                    if (!m.IsAbstract) { have.Add(Slot(m)); if (Generic(m)) have.Add(Count(m)); }
                    foreach (var o in m.Overrides) { have.Add(Slot(o)); if (Generic(o)) have.Add(Count(o)); }
                }
            }
            // what the game's own engine version asked for already, the game has
            bool Known(MethodDefinition m) => original.TryGetValue(m.DeclaringType.FullName, out var was) && was.Methods.Any(x => x.IsAbstract && S(x) == S(m));
            bool Lacks(MethodDefinition m) => m.IsAbstract && !Known(m) && !have.Contains(Slot(m)) && !have.Contains(Count(m)) && !have.Contains(m.DeclaringType.FullName + "." + Slot(m));
            var wanted = new List<(MethodDefinition m, bool face)>();
            var faces = new List<string>();
            Add(t);
            foreach (var i in t.Interfaces) faces.Add(Element(i.InterfaceType).FullName);
            var b = t.BaseType;
            for (int depth = 0; b != null && depth < 40; depth++)
            {
                var name = Element(b).FullName;
                TypeDefinition d;
                if (host.TryGetValue(Moved(name), out d))
                {
                    foreach (var m in d.Methods) if (Lacks(m)) wanted.Add((m, false));
                }
                else if (!ghosts.TryGetValue(name, out d) && !gameTypes.TryGetValue(name, out d)) break;
                Add(d);
                b = d.BaseType;
            }
            if (!t.IsAbstract) foreach (var (m, _) in wanted) Implement(t, m, into, false);
            foreach (var f in faces)
                if (host.TryGetValue(Moved(f), out var d))
                    foreach (var m in d.Methods)
                        if (Lacks(m)) Implement(t, m, into, true);
        }

        static bool Generic(MethodReference m) => m.HasGenericParameters || Element(m.DeclaringType).HasGenericParameters || m.DeclaringType is GenericInstanceType || m.Parameters.Any(p => p.ParameterType.ContainsGenericParameter);
        string MovedName(TypeReference t) { var n = N(t); return renamed.ContainsKey(n) || n.StartsWith("UnityEngine.Experimental.", StringComparison.Ordinal) ? Moved(n) : n; }

        void Implement(TypeDefinition t, MethodDefinition m, Into into, bool face)
        {
            // members typed by a generic base need its arguments; engine classes with those keep their contract
            if (m.DeclaringType.HasGenericParameters || m.HasGenericParameters) return;
            var c = new MethodDefinition(m.Name, (m.Attributes & ~MethodAttributes.Abstract & ~MethodAttributes.VtableLayoutMask) | (face ? MethodAttributes.NewSlot : MethodAttributes.ReuseSlot), into.M.TypeSystem.Void);
            if (face) c.Attributes = (c.Attributes & ~MethodAttributes.MemberAccessMask) | MethodAttributes.Public | MethodAttributes.Final;
            c.ReturnType = into.Type(m.ReturnType, c, null);
            foreach (var p in m.Parameters) c.Parameters.Add(new ParameterDefinition(p.Name, p.Attributes & ~ParameterAttributes.HasDefault & ~ParameterAttributes.HasFieldMarshal, into.Type(p.ParameterType, c, null)));
            Empty(c);
            t.Methods.Add(c);
            Result.Implemented++;
        }

        /// <summary>Gives a function a body that does nothing and returns zero.</summary>
        static void Empty(MethodDefinition c)
        {
            c.Body.InitLocals = true;
            var il = c.Body.GetILProcessor();
            foreach (var p in c.Parameters)
                if (p.IsOut && p.ParameterType is ByReferenceType r) { il.Emit(OpCodes.Ldarg, p); il.Emit(OpCodes.Initobj, r.ElementType); }
            if (c.ReturnType.MetadataType != MetadataType.Void) { var v = new VariableDefinition(c.ReturnType); c.Body.Variables.Add(v); il.Emit(OpCodes.Ldloc, v); }
            il.Emit(OpCodes.Ret);
        }

        // ---- classes whose unused members were cut -----------------------------------------------------

        /// <summary>
        /// Unity's build can cut code nothing uses out of a game ("managed stripping"), interface members included, and
        /// then the game's own copy of .NET no longer asks for them. The phone's does (IEnumerator.Reset, say), and a
        /// class without them can't be loaded, so they are put back, empty: the build made sure nobody calls them.
        /// </summary>
        void Restore(TypeDefinition t, Into into)
        {
            if (t.IsInterface || t.IsValueType && !t.HasInterfaces || t.IsAbstract && t.IsSealed) return;
            var own = t.GenericParameters.Cast<TypeReference>().ToArray();
            var faces = new List<TypeReference>();
            bool Own(string name) => gameTypes.ContainsKey(name);   // some games bring a class of the same name (Mono.Cecil)
            foreach (var i in t.Interfaces) { var n = Element(i.InterfaceType).FullName; if (runtime.ContainsKey(n) && !Own(n)) faces.Add(i.InterfaceType); }
            var have = new HashSet<string>(); var asked = new List<(MethodDefinition m, TypeReference home, TypeReference[] args)>();
            var level = t; var args = own; TypeReference at = t;
            for (int depth = 0; ; depth++)
            {
                foreach (var m in level.Methods)
                {
                    if (m.IsStatic) continue;
                    if (level != t && m.IsAbstract && !t.IsAbstract && runtime.TryGetValue(level.FullName, out var r) && r == level && !m.HasGenericParameters && !have.Contains(Call(m, args))) asked.Add((m, at, args));
                    if (m.IsVirtual || level == t) have.Add(Call(m, args));
                    foreach (var o in m.Overrides) have.Add(N(Filled(o.DeclaringType, args)) + "::" + Call(o, Arguments(Filled(o.DeclaringType, args))));
                }
                if (level.BaseType == null) break;
                at = Filled(level.BaseType, args); var name = Element(at).FullName;
                if (depth > 40 || !gameTypes.TryGetValue(name, out var next) && !runtime.TryGetValue(name, out next) && !ghosts.TryGetValue(name, out next) && !host.TryGetValue(Moved(name), out next)) return;   // can't tell what it has
                level = next; args = Arguments(at);
            }
            foreach (var face in faces)
            {
                var given = Arguments(face);
                foreach (var m in runtime[Element(face).FullName].Methods)
                    if (m.IsAbstract && !m.IsStatic && !m.HasGenericParameters && !have.Contains(Call(m, given)) && !have.Contains(N(face) + "::" + Call(m, given))) asked.Add((m, face, given));
            }
            foreach (var (m, home, given) in asked)
            {
                bool face = m.DeclaringType.IsInterface;
                var c = new MethodDefinition(face ? N(Element(home)) + "." + m.Name : m.Name, face
                    ? MethodAttributes.Private | MethodAttributes.Final | MethodAttributes.Virtual | MethodAttributes.HideBySig | MethodAttributes.NewSlot
                    : (m.Attributes & ~MethodAttributes.Abstract & ~MethodAttributes.VtableLayoutMask) | MethodAttributes.ReuseSlot, into.M.TypeSystem.Void);
                c.ReturnType = into.Type(Filled(m.ReturnType, given), c, t);
                foreach (var p in m.Parameters) c.Parameters.Add(new ParameterDefinition(p.Name, p.Attributes & ~ParameterAttributes.HasDefault & ~ParameterAttributes.HasFieldMarshal, into.Type(Filled(p.ParameterType, given), c, t)));
                if (face)
                {
                    var slot = new MethodReference(m.Name, m.ReturnType, home) { HasThis = true };
                    foreach (var p in m.Parameters) slot.Parameters.Add(new ParameterDefinition(p.ParameterType));
                    c.Overrides.Add(into.Method(slot, c, t));
                }
                Empty(c);
                t.Methods.Add(c); Result.Implemented++;
            }
        }

        static TypeReference[] Arguments(TypeReference t) => t is GenericInstanceType g ? g.GenericArguments.ToArray() : new TypeReference[0];
        static string Call(MethodReference m, TypeReference[] args) => N(Filled(m.ReturnType, args)) + " " + m.Name + "(" + string.Join(",", m.Parameters.Select(p => N(Filled(p.ParameterType, args)))) + ")";

        /// <summary>A type written with its class's own placeholders, with those filled in.</summary>
        static TypeReference Filled(TypeReference t, TypeReference[] args)
        {
            if (args.Length == 0) return t;
            switch (t)
            {
                case GenericParameter p: return p.Type == GenericParameterType.Type && p.Position < args.Length ? args[p.Position] : t;
                case GenericInstanceType i: var g = new GenericInstanceType(i.ElementType); foreach (var a in i.GenericArguments) g.GenericArguments.Add(Filled(a, args)); return g;
                case ArrayType a: return new ArrayType(Filled(a.ElementType, args), a.Rank);
                case ByReferenceType r: return new ByReferenceType(Filled(r.ElementType, args));
                case PointerType q: return new PointerType(Filled(q.ElementType, args));
                case IModifierType o: return Filled(o.ElementType, args);
                default: return t;
            }
        }

        /// <summary>A library that won't be loaded on the phone: System.Runtime and the like only forward to the real ones.</summary>
        bool Homeless(string assembly) => frameworkAssemblies.Count > 0 && !frameworkAssemblies.Contains(assembly) && !gameAssemblies.Contains(assembly) && !hostAssemblies.Contains(assembly) && assembly != GeneratedName;

        // ---- game assemblies ---------------------------------------------------------------------------

        void Drain() { while (pending.Count > 0) pending.Dequeue()(); }

        /// <summary>Rewrites one of the game's DLLs. Returns false when it needs nothing.</summary>
        /// <summary>
        /// Since 6000.5 whole packages (Unity.Mathematics, Unity.Burst, Unity.Collections) are part of the engine and their
        /// DLLs only pass the names on. Whoever uses those classes gets them from here by name; a name passed on to an
        /// engine that hasn't got it only keeps the DLL from loading.
        /// </summary>
        bool Shells(ModuleDefinition module)
        {
            if (!module.HasExportedTypes) return false;
            bool any = false;
            for (int k = module.ExportedTypes.Count - 1; k >= 0; k--)
            {
                var e = module.ExportedTypes[k]; var outer = e; while (outer.DeclaringType != null) outer = outer.DeclaringType;
                if (!(outer.Scope is AssemblyNameReference to) || !(originalAssemblies.Contains(to.Name) || to.Name.StartsWith("UnityEngine"))) continue;
                if (host.TryGetValue(e.FullName, out var home) && home.Module.Assembly.Name.Name == to.Name) continue;
                module.ExportedTypes.RemoveAt(k); any = true;
                if (home != null && e.DeclaringType == null) module.ExportedTypes.Add(new ExportedType(e.Namespace, e.Name, module, ScopeOf(module, home.Module.Assembly.Name.Name)) { Attributes = e.Attributes });
            }
            return any;
        }

        /// <summary>
        /// A structure may say how big it is, and some say less than their own fields take up. On a PC the fields win; this engine
        /// takes the number, and in a row of them each one's last fields are the next one's first. Unity's Input System has said 56
        /// instead of 68 bytes for years (InputActionState.TriggerState): the frame of one press became the next action's phase and
        /// buttons no longer heard any clicks.
        /// </summary>
        static int Sizes(IEnumerable<TypeDefinition> types)
        {
            int n = 0;
            foreach (var t in types)
            {
                if (!t.IsValueType || t.IsEnum || !t.HasLayoutInfo || t.ClassSize <= 0 || t.HasGenericParameters) continue;
                var (size, _) = Extent(t, 0);
                if (size > t.ClassSize) { t.ClassSize = size; n++; }
            }
            return n;
        }

        /// <summary>Bytes the fields of a structure need, and what they are aligned to; -1 if that can't be told.</summary>
        static (int, int) Extent(TypeDefinition t, int depth)
        {
            int end = 0, most = 1, pack = t.PackingSize > 0 ? t.PackingSize : 8;
            foreach (var f in t.Fields)
            {
                if (f.IsStatic) continue;
                var (size, align) = Extent(f.FieldType, depth + 1);
                if (size < 0) return (-1, 1);
                align = Math.Min(align, pack); most = Math.Max(most, align);
                int at = t.IsExplicitLayout ? f.Offset : (end + align - 1) / align * align;
                end = Math.Max(end, at + size);
            }
            return ((end + most - 1) / most * most, most);
        }
        static (int, int) Extent(TypeReference t, int depth)
        {
            if (depth > 16) return (-1, 1);
            switch (t.MetadataType)
            {
                case MetadataType.Boolean: case MetadataType.Byte: case MetadataType.SByte: return (1, 1);
                case MetadataType.Char: case MetadataType.Int16: case MetadataType.UInt16: return (2, 2);
                case MetadataType.Int32: case MetadataType.UInt32: case MetadataType.Single: return (4, 4);
                case MetadataType.ValueType: break;
                case MetadataType.GenericInstance: case MetadataType.Var: case MetadataType.MVar: case MetadataType.RequiredModifier: case MetadataType.OptionalModifier: return t.IsValueType || t is GenericParameter || t is IModifierType ? (-1, 1) : (8, 8);
                default: return (8, 8);   // long, double, pointers, objects
            }
            TypeDefinition d; try { d = t.Resolve(); } catch (AssemblyResolutionException) { d = null; }
            if (d == null || d.HasGenericParameters) return (-1, 1);
            if (d.IsEnum) return Extent(d.Fields.First(f => !f.IsStatic).FieldType, depth + 1);
            var (size, align) = Extent(d, depth);
            return size < 0 ? (-1, 1) : (Math.Max(Math.Max(size, d.ClassSize), 1), align);
        }

        public bool Rewrite(ModuleDefinition module)
        {
            var into = new Into(this, module);
            int before = Result.Calls + Result.Implemented + Result.Attributes + Result.References + Result.Named;
            var types = module.GetTypes().ToList();
            int sizes = Sizes(types); Result.Sizes += sizes;
            foreach (var t in types)
            {
                foreach (var m in t.Methods)
                {
                    for (int i = m.Overrides.Count - 1; i >= 0; i--) if (!Reachable(m.Overrides[i])) { m.Overrides.RemoveAt(i); Result.Calls++; }
                    if (m.HasBody) Result.Calls += Repoint(m, into, m, t, false);
                }
                Complete(t, into);
                Faces(t, into);
                Restore(t, into);
            }
            foreach (var p in Attributed(module, types)) Prune(p);
            Result.Named += AttributeNames.Fix(module, Attributed(module, types), t => Renamed(t, into));
            Drain();

            // classes: the same name, now in the generated assembly (or where the engine keeps it today)
            bool changed = Result.Calls + Result.Implemented + Result.Attributes + Result.References + Result.Named != before || sizes > 0;
            var references = module.GetTypeReferences().ToList();
            foreach (var r in references)   // all copies first: once an outer class has moved, its nested ones look moved too
                if (Outer(r).Scope is AssemblyNameReference s && s.Name != GeneratedName && IsEngineName(r) && !HostHasType(r)) Ghost(r);
            changed |= Shells(module);
            var lost = references.Where(Nowhere).ToList();
            foreach (var r in lost) Hollow(r);
            if (hollow.Count > 0)   // while the names still are the game's own
            {
                foreach (var r in module.GetMemberReferences()) if (r is MethodReference m && IsHollow(m.DeclaringType, out var g)) Member(g, m);
                foreach (var t in types) foreach (var m in t.Methods.Where(x => x.HasBody)) foreach (var i in m.Body.Instructions)
                    if (i.Operand is FieldReference f && IsHollow(f.DeclaringType, out var g)) Member(g, f, i.OpCode.Code == Code.Ldsfld || i.OpCode.Code == Code.Ldsflda || i.OpCode.Code == Code.Stsfld);
                foreach (var t in types) Overrides(t);
                Drain();
            }
            foreach (var r in references)
            {
                if (r.Scope == null || !(Outer(r).Scope is AssemblyNameReference a) || a.Name == GeneratedName || !IsEngineName(r)) continue;
                if (HostHasType(r))
                {
                    if (r.DeclaringType != null) continue;
                    var home = host[Moved(r.FullName)];
                    var name = home.Module.Assembly.Name.Name;
                    if (home.Namespace != r.Namespace) { r.Namespace = home.Namespace; changed = true; }
                    if (home.Name != r.Name) { r.Name = home.Name; changed = true; }
                    if (a.Name != name) { r.Scope = ScopeOf(module, name); changed = true; }
                    continue;
                }
                var g = Ghost(r);
                if (g.DeclaringType == null) { r.DeclaringType = null; r.Namespace = g.Namespace; r.Name = g.Name; r.Scope = GeneratedScope(module); changed = true; }
            }
            foreach (var r in references)
                if (r.DeclaringType == null && r.Scope is AssemblyNameReference a && Homeless(a.Name)
                    && (framework.TryGetValue(r.FullName, out var home) || gameTypes.TryGetValue(r.FullName, out var own) && (home = own.Module.Assembly.Name.Name) != module.Assembly.Name.Name))
                { r.Scope = ScopeOf(module, home); Result.Forwarded++; changed = true; }
            foreach (var r in lost) if (r.DeclaringType == null) { r.Scope = GeneratedScope(module); changed = true; }
            Drain();
            // the engine loads every assembly a DLL names, used or not
            var used = new HashSet<string>(module.GetTypeReferences().Select(r => (Outer(r).Scope as AssemblyNameReference)?.Name).Where(x => x != null));
            foreach (var r in module.AssemblyReferences.ToList())
                if ((r.Name.StartsWith("UnityEngine") && !hostAssemblies.Contains(r.Name) && !gameAssemblies.Contains(r.Name) || Homeless(r.Name)) && !used.Contains(r.Name))
                { module.AssemblyReferences.Remove(r); Result.References++; changed = true; }
            return changed;
        }

        static AssemblyNameReference ScopeOf(ModuleDefinition m, string name)
        {
            var r = m.AssemblyReferences.FirstOrDefault(x => x.Name == name);
            if (r == null) { r = new AssemblyNameReference(name, new Version(name.StartsWith("Unity") ? 0 : 4, 0, 0, 0)); m.AssemblyReferences.Add(r); }
            return r;
        }

        /// <summary>Where a class named in an attribute is on the phone; null when the name is right as it is.</summary>
        TypeReference Renamed(TypeReference t, Into into)
        {
            var o = Outer(t); var scope = (o.Scope as AssemblyNameReference)?.Name;
            if (t is TypeDefinition || scope == null) return null;
            if (IsEngineName(t))
            {
                if (host.TryGetValue(t.FullName, out var h) && h.Module.Assembly.Name.Name == scope) return null;
                return into.Named(t);
            }
            if (framework.TryGetValue(o.FullName, out var home))
                return home == scope || !Homeless(scope) && scope != "netstandard" ? null : AttributeNames.At(t, new AssemblyNameReference(home, new Version(4, 0, 0, 0)));
            return Nowhere(t) ? into.Named(t) : null;
        }

        internal static IEnumerable<ICustomAttributeProvider> Attributed(ModuleDefinition module, List<TypeDefinition> types)
        {
            yield return module.Assembly; yield return module;
            foreach (var t in types)
            {
                yield return t;
                foreach (var x in t.Fields) yield return x;
                foreach (var x in t.Properties) yield return x;
                foreach (var x in t.Events) yield return x;
                foreach (var x in t.Methods) { yield return x; foreach (var p in x.Parameters) yield return p; }
            }
        }

        /// <summary>Attributes whose constructor is gone only describe the code: leave them out.</summary>
        void Prune(ICustomAttributeProvider p)
        {
            if (!p.HasCustomAttributes) return;
            for (int i = p.CustomAttributes.Count - 1; i >= 0; i--)
            {
                var c = p.CustomAttributes[i].Constructor; var e = Element(c.DeclaringType);
                if (Nowhere(e)) { p.CustomAttributes.RemoveAt(i); Result.Attributes++; continue; }
                if (!IsEngineName(e) || !HostHasType(e) || HostHas(e.FullName, S(c))) continue;
                p.CustomAttributes.RemoveAt(i); Result.Attributes++;
            }
        }

        /// <summary>The generated assembly, or null when the game needs nothing from it. Call after every Rewrite.</summary>
        public byte[] Generated()
        {
            Drain();
            if (G.Types.Count <= 1) return null;
            foreach (var t in G.GetTypes().ToList()) Restore(t, GI);
            Drain();
            using (var o = new MemoryStream()) { Finish(generated.MainModule, o); return o.ToArray(); }
        }

        // ---- the generated library comes first ------------------------------------------------------------

        // It is loaded before the game's own, and with it the types of all fields, parameters and results. A copied class
        // that names one of the game's classes there (Unity's shop asks the game's statistics) would stop the game. It gets
        // "object" in that place, a number for an enum; the code that uses them stays as it is, and is only read when it runs.

        /// <summary>One of the game's own classes is part of it.</summary>
        bool Later(TypeReference t)
        {
            if (t == null || t is GenericParameter || t is FunctionPointerType) return false;
            if (t is GenericInstanceType i && i.GenericArguments.Any(Later)) return true;
            return t is TypeSpecification s ? Later(s.ElementType) : gameTypes.ContainsKey(t.FullName);
        }
        TypeReference Early(TypeReference t, ModuleDefinition m)
        {
            if (!Later(t)) return t;
            switch (t)
            {
                case ByReferenceType r: return new ByReferenceType(Early(r.ElementType, m));
                case PointerType p: return new PointerType(Early(p.ElementType, m));
                case RequiredModifierType q: return new RequiredModifierType(q.ModifierType, Early(q.ElementType, m));
            }
            if (!t.IsValueType) return m.TypeSystem.Object;
            if (gameTypes.TryGetValue(t.FullName, out var d) && d.IsEnum)
                switch (d.Fields.First(f => !f.IsStatic).FieldType.MetadataType)
                {
                    case MetadataType.SByte: return m.TypeSystem.SByte; case MetadataType.Byte: return m.TypeSystem.Byte;
                    case MetadataType.Int16: return m.TypeSystem.Int16; case MetadataType.UInt16: return m.TypeSystem.UInt16;
                    case MetadataType.UInt32: return m.TypeSystem.UInt32; case MetadataType.Int64: return m.TypeSystem.Int64;
                    case MetadataType.UInt64: return m.TypeSystem.UInt64; default: return m.TypeSystem.Int32;
                }
            if (!(t is GenericInstanceType i) || gameTypes.ContainsKey(i.ElementType.FullName)) return t;
            var same = new GenericInstanceType(i.ElementType); foreach (var x in i.GenericArguments) same.GenericArguments.Add(Early(x, m));
            return same;
        }
        void Early(MethodReference f, ModuleDefinition m)
        {
            f.ReturnType = Early(f.ReturnType, m);
            foreach (var p in f.Parameters) p.ParameterType = Early(p.ParameterType, m);
        }
        /// <summary>In the generated library: what its classes say about themselves. Everywhere: what is said about its classes.</summary>
        void ComeFirst(ModuleDefinition m)
        {
            bool own = m == G;
            foreach (var t in m.GetTypes())
            {
                if (own)
                {
                    for (int i = t.Interfaces.Count - 1; i >= 0; i--) if (Later(t.Interfaces[i].InterfaceType)) t.Interfaces.RemoveAt(i);
                    foreach (var f in t.Fields) f.FieldType = Early(f.FieldType, m);
                }
                foreach (var f in t.Methods)
                {
                    if (own) Early(f, m);
                    if (!f.HasBody) continue;
                    foreach (var i in f.Body.Instructions)
                    {
                        if (!(i.Operand is MemberReference r) || r is TypeReference || r is IMemberDefinition) continue;
                        if (r is MethodReference g && g.IsGenericInstance) r = g.GetElementMethod();
                        if (r.DeclaringType == null) continue;
                        var home = Outer(Element(r.DeclaringType));
                        if (!(own && home is TypeDefinition) && (home.Scope as AssemblyNameReference)?.Name != GeneratedName) continue;
                        if (r is MethodReference c) Early(c, m); else if (r is FieldReference v) v.FieldType = Early(v.FieldType, m);
                    }
                }
            }
        }
        public void Finish(ModuleDefinition m, Stream o) { ComeFirst(m); Save(m, o); }

        /// <summary>
        /// Writes a changed assembly. The short form of a jump reaches 127 bytes, and Cecil doesn't notice when code that was
        /// put in between makes the way longer: the jump would land somewhere else. So longer functions get the long form.
        /// </summary>
        public static void Save(ModuleDefinition m, Stream o)
        {
            foreach (var t in m.GetTypes())
                foreach (var f in t.Methods)
                {
                    if (!f.HasBody) continue;
                    int size = 0; bool shorts = false;
                    foreach (var i in f.Body.Instructions) { size += i.GetSize(); shorts |= i.OpCode.OperandType == OperandType.ShortInlineBrTarget; }
                    if (!shorts || size <= 127) continue;
                    foreach (var i in f.Body.Instructions) if (i.OpCode.OperandType == OperandType.ShortInlineBrTarget) i.OpCode = Longer(i.OpCode.Code);
                }
            m.Write(o);
        }
        static OpCode Longer(Code c)
        {
            switch (c)
            {
                case Code.Br_S: return OpCodes.Br; case Code.Brfalse_S: return OpCodes.Brfalse; case Code.Brtrue_S: return OpCodes.Brtrue;
                case Code.Beq_S: return OpCodes.Beq; case Code.Bge_S: return OpCodes.Bge; case Code.Bgt_S: return OpCodes.Bgt;
                case Code.Ble_S: return OpCodes.Ble; case Code.Blt_S: return OpCodes.Blt; case Code.Bne_Un_S: return OpCodes.Bne_Un;
                case Code.Bge_Un_S: return OpCodes.Bge_Un; case Code.Bgt_Un_S: return OpCodes.Bgt_Un; case Code.Ble_Un_S: return OpCodes.Ble_Un;
                case Code.Blt_Un_S: return OpCodes.Blt_Un; case Code.Leave_S: return OpCodes.Leave;
                default: throw new InvalidOperationException("unknown short jump " + c);
            }
        }
    }

    /// <summary>
    /// [RequireComponent(typeof(X))] holds "X, Library" as plain text. The engine reads it without any chance to catch an
    /// error: a name that isn't there any more ends the game.
    /// </summary>
    static class AttributeNames
    {
        /// <summary>The same class (nested ones included) in another library.</summary>
        public static TypeReference At(TypeReference t, AssemblyNameReference home)
        {
            var r = new TypeReference(t.DeclaringType == null ? t.Namespace : "", t.Name, t.Module, home, t.IsValueType);
            if (t.DeclaringType != null) r.DeclaringType = At(t.DeclaringType, home);
            foreach (var _ in t.GenericParameters) r.GenericParameters.Add(new GenericParameter(r));
            return r;
        }

        /// <summary>Only the names are exchanged; the rest of each attribute stays byte for byte as the compiler wrote it.</summary>
        /// <param name="map">where a class is now, or null to leave it</param>
        public static int Fix(ModuleDefinition module, IEnumerable<ICustomAttributeProvider> all, Func<TypeReference, TypeReference> map)
        {
            int n = 0;
            foreach (var p in all)
            {
                if (!p.HasCustomAttributes) continue;
                for (int i = 0; i < p.CustomAttributes.Count; i++)
                {
                    byte[] blob; try { blob = p.CustomAttributes[i].GetBlob(); } catch (NotSupportedException) { continue; }
                    var made = Blob(module, p.CustomAttributes[i].Constructor, blob, map, ref n);
                    if (made != null) p.CustomAttributes[i] = new CustomAttribute(p.CustomAttributes[i].Constructor, made);
                }
            }
            return n;
        }

        /// <summary>
        /// "[Attribute(Name = ...)]" with a field or property the attribute got from its base class: the interpreter only looks in the class
        /// itself and throws, in the middle of whatever asked. Unity reads the attributes of every class when it meets the first
        /// [SerializeReference] object, and its loader never recovers from an exception. The setting is left out; so are those of
        /// attributes this engine doesn't have (their generated classes have no properties, and nothing here reads them).
        /// </summary>
        public static int Inherited(IEnumerable<ICustomAttributeProvider> all)
        {
            int n = 0; var known = new Dictionary<string, HashSet<string>>();   // attribute -> its own fields and properties; null: nothing to do
            foreach (var p in all)
            {
                if (!p.HasCustomAttributes) continue;
                for (int i = 0; i < p.CustomAttributes.Count; i++)
                {
                    var c = p.CustomAttributes[i]; var type = c.AttributeType;
                    if (!known.TryGetValue(type.FullName, out var own))
                    {
                        TypeDefinition t = null; try { t = type.Resolve(); } catch (AssemblyResolutionException) { }
                        own = type is GenericInstanceType || type.Scope?.Name == Bridge.GeneratedName ? new HashSet<string>() : t?.BaseType == null || t.BaseType.FullName == "System.Attribute" ? null : new HashSet<string>(t.Fields.Select(f => "f " + f.Name).Concat(t.Properties.Select(f => "p " + f.Name)));
                        known[type.FullName] = own;
                    }
                    if (own == null) continue;
                    byte[] b; try { b = c.GetBlob(); } catch (NotSupportedException) { continue; }
                    var reader = new Reader(c.Constructor.Module, b, new List<(int, int, int)>());
                    try { reader.Read(c.Constructor); } catch (Exception e) when (e is IndexOutOfRangeException || e is FormatException || e is ArgumentException) { continue; }
                    var gone = reader.Settings.Where(x => !own.Contains((x.field ? "f " : "p ") + x.name)).ToList();
                    if (gone.Count == 0) continue;
                    var made = new List<byte>(b); int left = reader.Settings.Count - gone.Count;
                    foreach (var x in gone.AsEnumerable().Reverse()) made.RemoveRange(x.from, x.to - x.from);
                    made[reader.Counted] = (byte)left; made[reader.Counted + 1] = (byte)(left >> 8);
                    p.CustomAttributes[i] = new CustomAttribute(c.Constructor, made.ToArray()); n++;
                }
            }
            return n;
        }

        static byte[] Blob(ModuleDefinition module, MethodReference constructor, byte[] b, Func<TypeReference, TypeReference> map, ref int n)
        {
            bool any = false; for (int i = 2; i + 1 < b.Length && !any; i++) any = b[i] == ',' && b[i + 1] == ' ';
            if (!any) return null;
            var names = new List<(int at, int head, int length)>();
            try { new Reader(module, b, names).Read(constructor); }
            catch (Exception e) when (e is IndexOutOfRangeException || e is FormatException || e is ArgumentException) { return null; }   // not as the format says: leave it
            var made = new List<byte>(); int copied = 0, before = n;
            foreach (var (at, head, length) in names)
            {
                var text = Encoding.UTF8.GetString(b, at + head, length); int end = 0, had = n;
                var to = Name(module, text, ref end, map, ref n);
                if (to == null || end != text.Length || n == had) { n = had; continue; }
                for (; copied < at; copied++) made.Add(b[copied]);
                var bytes = Encoding.UTF8.GetBytes(to);
                if (bytes.Length < 0x80) made.Add((byte)bytes.Length); else { made.Add((byte)(bytes.Length >> 8 | 0x80)); made.Add((byte)bytes.Length); }
                made.AddRange(bytes); copied = at + head + length;
            }
            if (n == before) return null;
            for (; copied < b.Length; copied++) made.Add(b[copied]);
            return made.ToArray();
        }

        /// <summary>Walks an attribute's data (ECMA-335 II.23.3) and notes where the class names are.</summary>
        sealed class Reader
        {
            readonly ModuleDefinition module; readonly byte[] b; readonly List<(int, int, int)> names; int at = 2;
            /// <summary>The settings by name (where each one is, field or property), and where their number is.</summary>
            public readonly List<(int from, int to, bool field, string name)> Settings = new List<(int, int, bool, string)>(); public int Counted;
            public Reader(ModuleDefinition module, byte[] b, List<(int, int, int)> names) { this.module = module; this.b = b; this.names = names; }

            public void Read(MethodReference constructor)
            {
                foreach (var p in constructor.Parameters) Value(p.ParameterType);
                Counted = at; int count = b[at] | b[at + 1] << 8; at += 2;
                for (; count > 0; count--)
                {
                    if (b[at] != 0x53 && b[at] != 0x54) throw new FormatException();
                    int from = at++; var read = Tag(); int name = at; Text(false); int skip = b[name] < 0x80 ? 1 : 2;
                    var called = Encoding.UTF8.GetString(b, name + skip, at - name - skip); read(); Settings.Add((from, at, b[from] == 0x53, called));
                }
                if (at != b.Length) throw new FormatException();
            }

            void Skip(int n) { at += n; if (at > b.Length) throw new FormatException(); }

            string Text(bool isName)
            {
                if (b[at] == 0xFF) { at++; return null; }
                int head = b[at] < 0x80 ? 1 : (b[at] & 0xC0) == 0x80 ? 2 : 4;
                int length = head == 1 ? b[at] : head == 2 ? (b[at] & 0x3F) << 8 | b[at + 1] : (b[at] & 0x1F) << 24 | b[at + 1] << 16 | b[at + 2] << 8 | b[at + 3];
                if (at + head + length > b.Length) throw new FormatException();
                if (isName && head < 4 && length > 0) names.Add((at, head, length));
                var text = isName ? Encoding.UTF8.GetString(b, at + head, length) : null;
                at += head + length;
                return text;
            }

            void Many(Action one)
            {
                int count = b[at] | b[at + 1] << 8 | b[at + 2] << 16 | b[at + 3] << 24; at += 4;
                if (count > b.Length) throw new FormatException();
                for (; count > 0; count--) one();
            }

            /// <summary>The type written before a named or boxed value; returns what reads that value.</summary>
            Action Tag()
            {
                int tag = b[at++];
                switch (tag)
                {
                    case 0x02: case 0x04: case 0x05: return () => Skip(1);
                    case 0x03: case 0x06: case 0x07: return () => Skip(2);
                    case 0x08: case 0x09: case 0x0C: return () => Skip(4);
                    case 0x0A: case 0x0B: case 0x0D: return () => Skip(8);
                    case 0x0E: return () => Text(false);
                    case 0x50: return () => Text(true);
                    case 0x51: return () => Tag()();
                    case 0x1D: var one = Tag(); return () => Many(one);
                    case 0x55:
                        var name = Text(true); int comma = name.IndexOf(',');
                        var t = comma < 0 ? module.GetType(name.Replace('+', '/')) : Make(module, name.Substring(0, comma), name.Substring(comma + 2).Split(',')[0]);
                        int size = Size(t); return () => Skip(size);
                    default: throw new FormatException();
                }
            }

            void Value(TypeReference t)
            {
                switch (t.FullName)
                {
                    case "System.Boolean": case "System.Byte": case "System.SByte": Skip(1); return;
                    case "System.Char": case "System.Int16": case "System.UInt16": Skip(2); return;
                    case "System.Int32": case "System.UInt32": case "System.Single": Skip(4); return;
                    case "System.Int64": case "System.UInt64": case "System.Double": Skip(8); return;
                    case "System.String": Text(false); return;
                    case "System.Type": Text(true); return;
                    case "System.Object": Tag()(); return;
                }
                if (t is ArrayType a) { Many(() => Value(a.ElementType)); return; }
                Skip(Size(t));
            }

            /// <summary>Bytes of an enum: four unless it says otherwise.</summary>
            static int Size(TypeReference t)
            {
                TypeDefinition d = null;
                try { d = t?.Resolve(); } catch (AssemblyResolutionException) { }
                switch (d == null || !d.IsEnum ? "" : d.Fields.First(f => !f.IsStatic).FieldType.FullName)
                {
                    case "System.Byte": case "System.SByte": case "System.Boolean": return 1;
                    case "System.Int16": case "System.UInt16": case "System.Char": return 2;
                    case "System.Int64": case "System.UInt64": return 8;
                    default: return 4;
                }
            }
        }

        /// <summary>Name[[argument],[argument]][], Library, Version=..., Culture=..., PublicKeyToken=...</summary>
        static string Name(ModuleDefinition module, string s, ref int at, Func<TypeReference, TypeReference> map, ref int n)
        {
            int start = at;
            while (at < s.Length && s[at] != '[' && s[at] != ',' && s[at] != ']') at++;
            var name = s.Substring(start, at - start); var tail = new StringBuilder();
            if (at + 1 < s.Length && s[at] == '[' && s[at + 1] == '[')
            {
                tail.Append('['); at++;
                while (at < s.Length && s[at] == '[')
                {
                    at++; var a = Name(module, s, ref at, map, ref n);
                    if (a == null || at >= s.Length || s[at] != ']') return null;
                    tail.Append('[').Append(a).Append(']'); at++;
                    if (at < s.Length && s[at] == ',') { tail.Append(','); at++; }
                }
                if (at >= s.Length || s[at] != ']') return null;
                tail.Append(']'); at++;
            }
            while (at < s.Length && s[at] == '[') { while (at < s.Length && s[at] != ']') tail.Append(s[at++]); if (at < s.Length) tail.Append(s[at++]); }
            if (at + 1 >= s.Length || s[at] != ',' || s[at + 1] != ' ') return name + tail;   // no library named: this one, or the core library
            int from = at; at += 2;
            int comma = s.IndexOf(',', at); if (comma < 0) return null;
            var library = s.Substring(at, comma - at);
            at = comma; while (at < s.Length && s[at] != ']') at++;
            var to = map(Make(module, name, library));
            if (to == null) return name + tail + s.Substring(from, at - from);
            n++;
            var o = to; while (o.DeclaringType != null) o = o.DeclaringType;
            var home = o.Scope as AssemblyNameReference ?? (o.Scope as ModuleDefinition)?.Assembly?.Name;
            return to.FullName.Replace('/', '+') + tail + ", " + home.Name + ", Version=" + (home.Version ?? new Version(0, 0, 0, 0)) + ", Culture=neutral, PublicKeyToken=null";
        }

        static TypeReference Make(ModuleDefinition module, string name, string library)
        {
            TypeReference t = null; var scope = new AssemblyNameReference(library, new Version(0, 0, 0, 0));
            foreach (var part in name.Split('+'))
            {
                int dot = t == null ? part.LastIndexOf('.') : -1;
                t = new TypeReference(dot < 0 ? "" : part.Substring(0, dot), part.Substring(dot + 1), module, scope, false) { DeclaringType = t };
                int tick = part.LastIndexOf('`');
                if (tick > 0 && int.TryParse(part.Substring(tick + 1), out var arity)) for (int i = 0; i < arity; i++) t.GenericParameters.Add(new GenericParameter(t));
            }
            return t;
        }
    }
}
