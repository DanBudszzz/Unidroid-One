using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Reflection;
using MoonSharp.Interpreter;
using UnityEngine;
using UnityEngine.SceneManagement;

namespace Unidroid
{
    /// <summary>
    /// Run-time side of the patch hooks the builder puts at the start of every game method
    /// (see AssemblyPatcher.InjectHook). Patches register Lua functions for methods by name;
    /// only those methods get Active[id] = true, everything else runs untouched.
    /// </summary>
    public static class UnidroidHooks
    {
        /// <summary>Most methods the builder hooks (DDLC Plus has ~20k hookable ones).</summary>
        public const int Capacity = 1 << 18;
        public static readonly bool[] Active = new bool[Capacity];

        public enum Kind { Before, Replace, Returns, After }

        public class Hook { public Kind kind; public DynValue fn; public DynValue value; public Script script; public string patch; public bool failed; }

        class Method
        {
            public int id; public string asm, type, name, pars; public bool isStatic;
            public MethodInfo info; public bool resolved;
            public readonly List<Hook> hooks = new List<Hook>();
            public string Label => $"{type}::{name}({pars})";
        }

        /// <summary>Version runner: the hook list made when the game's DLLs were patched on the phone.</summary>
        public static string ExternalMap;

        static readonly Dictionary<int, Method> byId = new Dictionary<int, Method>();
        static Dictionary<string, List<Method>> byName;   // "Type::Name"
        static Dictionary<string, List<Method>> byShortName;   // "TypeName::Name" (no namespace)

        static void LoadMap()
        {
            if (byName != null) return;
            byName = new Dictionary<string, List<Method>>();
            byShortName = new Dictionary<string, List<Method>>();
            string text = ExternalMap;
            if (text == null)
            {
                var ta = Resources.Load<TextAsset>("unidroid-hooks");
                if (ta == null) { Debug.LogWarning("[Unidroid] patches: this runner has no hook list (built before patch support)"); return; }
                text = ta.text;
            }
            foreach (var line in text.Split('\n'))
            {
                var f = line.Split('\t');
                if (f.Length < 6 || !int.TryParse(f[0], out var id)) continue;
                var m = new Method { id = id, asm = f[1], type = f[2], name = f[3], isStatic = f[4] == "1", pars = f[5].Trim() };
                Add(byName, m.type + "::" + m.name, m);
                var shortType = m.type.Substring(m.type.LastIndexOfAny(new[] { '.', '+' }) + 1);
                Add(byShortName, shortType + "::" + m.name, m);
            }
        }

        static void Add(Dictionary<string, List<Method>> d, string k, Method m) { if (!d.TryGetValue(k, out var l)) d[k] = l = new List<Method>(); l.Add(m); }

        /// <summary>
        /// "Namespace.Type::Method", "Type::Method", "Namespace.Type.Method", optionally with
        /// "(Int32,String)" to pick one overload (parameter type names, as in the hook list).
        /// </summary>
        public static List<int> Find(string target)
        {
            LoadMap();
            string pars = null;
            int paren = target.IndexOf('(');
            if (paren >= 0) { pars = target.Substring(paren + 1).TrimEnd(')', ' ').Replace(" ", ""); target = target.Substring(0, paren); }
            string key = target.Contains("::") ? target : target.Substring(0, Math.Max(0, target.LastIndexOf('.'))) + "::" + target.Substring(target.LastIndexOf('.') + 1);
            if (!byName.TryGetValue(key, out var list) && !byShortName.TryGetValue(key, out list)) return new List<int>();
            return list.Where(m => pars == null || m.pars == pars).Select(m => m.id).ToList();
        }

        public static int Register(string target, Hook h)
        {
            var ids = Find(target);
            foreach (var id in ids)
            {
                if (!byId.TryGetValue(id, out var m)) byId[id] = m = AllMethods().First(x => x.id == id);
                m.hooks.Add(h);
                Active[id] = true;
            }
            return ids.Count;
        }

        static IEnumerable<Method> AllMethods() => byName.Values.SelectMany(l => l);

        public static int Count => byId.Count;
        public static IEnumerable<string> Labels => byId.Values.Select(m => m.Label);

        static MethodInfo Resolve(Method m)
        {
            if (m.resolved) return m.info;
            m.resolved = true;
            try
            {
                var t = Type.GetType(m.type + ", " + m.asm)
                        ?? AppDomain.CurrentDomain.GetAssemblies().FirstOrDefault(a => a.GetName().Name == m.asm)?.GetType(m.type);
                if (t == null) throw new Exception("type not found");
                const BindingFlags all = BindingFlags.Public | BindingFlags.NonPublic | BindingFlags.Instance | BindingFlags.Static | BindingFlags.DeclaredOnly;
                m.info = t.GetMethods(all).FirstOrDefault(x => x.Name == m.name && x.IsStatic == m.isStatic
                    && string.Join(",", x.GetParameters().Select(p => p.ParameterType.Name)) == m.pars);
                if (m.info == null) throw new Exception("method not found");
            }
            catch (Exception e) { Debug.LogWarning($"[Unidroid] patch: can't resolve {m.Label}: {e.Message}"); }
            return m.info;
        }

        static object Default(Type t) => t == null || t == typeof(void) || !t.IsValueType ? null : Activator.CreateInstance(t);

        static object Convert(DynValue v, Type t)
        {
            if (t == null || t == typeof(void)) return null;
            if (v == null || v.IsNil()) return Default(t);
            try { return v.ToObject(t); } catch { return Default(t); }
        }

        static DynValue[] LuaArgs(Script s, object self, object extra, bool withExtra, object[] args)
        {
            var l = new List<DynValue> { DynValue.FromObject(s, self) };
            if (withExtra) l.Add(DynValue.FromObject(s, extra));
            foreach (var a in args) l.Add(DynValue.FromObject(s, a));
            return l.ToArray();
        }

        static DynValue Call(Hook h, object self, object extra, bool withExtra, object[] args, Method m)
        {
            try { return h.script.Call(h.fn, LuaArgs(h.script, self, extra, withExtra, args)); }
            catch (Exception e)
            {
                if (!h.failed) { h.failed = true; Debug.LogError($"[Unidroid] patch '{h.patch}' failed in {h.kind} {m.Label}: {(e is InterpreterException ie ? ie.DecoratedMessage : e.Message)}"); }
                return null;
            }
        }

        /// <summary>Called by the injected prologue. True: the method returns [result] without running its own code.</summary>
        public static bool Run(int id, object self, object[] args, out object result)
        {
            result = null;
            if (!byId.TryGetValue(id, out var m)) return false;
            var info = Resolve(m);
            var rt = info?.ReturnType;
            // Before: run first; returning true skips the method (it then returns its default value)
            foreach (var h in m.hooks)
                if (h.kind == Kind.Before)
                {
                    var r = Call(h, self, null, false, args, m);
                    if (r != null && r.Type == DataType.Boolean && r.Boolean) { result = Default(rt); return true; }
                }
            foreach (var h in m.hooks)
                if (h.kind == Kind.Replace) { result = Convert(Call(h, self, null, false, args, m), rt); return true; }
            foreach (var h in m.hooks)
                if (h.kind == Kind.Returns) { result = Convert(h.value, rt); return true; }
            if (info != null && m.hooks.Any(h => h.kind == Kind.After))
            {
                object orig;
                Active[id] = false;   // let the original run without coming back here
                try { orig = info.Invoke(info.IsStatic ? null : self, args); }
                catch (TargetInvocationException e) { Active[id] = true; throw e.InnerException ?? e; }
                finally { Active[id] = true; }
                result = orig;
                foreach (var h in m.hooks)
                    if (h.kind == Kind.After)
                    {
                        var r = Call(h, self, orig, true, args, m);
                        if (r != null && !r.IsNil() && rt != typeof(void)) result = Convert(r, rt);
                    }
                return true;
            }
            return false;
        }
    }

    /// <summary>
    /// Patches next to runner.json: patches/&lt;folder&gt;/ with an optional patch.json
    /// ({"name": "...", "enabled": true, "description": "..."}), patch.lua, and other files
    /// (shader bundles, ...). Loaded in folder order before any game code runs. Manage them in the
    /// Unidroid app (Patches) or put folders there by hand.
    /// </summary>
    public static class UnidroidPatches
    {
        [Serializable] class Meta { public string name = ""; public bool enabled = true; public string description = ""; public int patchApi = 1; }

        class Loaded { public string name, dir; public Script script; }
        static readonly List<Loaded> loaded = new List<Loaded>();
        static readonly List<(Loaded p, string scene, DynValue fn)> sceneHooks = new List<(Loaded, string, DynValue)>();
        static bool done;

        public static string Dir => UnidroidEnv.FilePath != null ? Path.Combine(Path.GetDirectoryName(UnidroidEnv.FilePath), "patches") : null;
        static int PatchApi(string file)
        {
            var meta = new Meta();
            JsonUtility.FromJsonOverwrite(File.ReadAllText(file), meta);
            return meta.patchApi;
        }

        public static void LoadAll()
        {
            if (done) return;
            done = true;
            var dir = Dir;
            if (dir == null) { Debug.Log("[Unidroid] patches: no runner.json"); return; }
            UserData.RegistrationPolicy = MoonSharp.Interpreter.Interop.InteropRegistrationPolicy.Automatic;
            Script.DefaultOptions.DebugPrint = s => Debug.Log("[Patch] " + s);
            IEnumerable<string> directories = Directory.Exists(dir) ? Directory.GetDirectories(dir) : new string[0];
#if UNIDROID_HYBRIDCLR
            directories = directories.Where(d => !File.Exists(Path.Combine(d, "patch.json")) ||
                PatchApi(Path.Combine(d, "patch.json")) == 1)
                .OrderBy(d => d, StringComparer.Ordinal).Concat(UnidroidCompatibility.Packs.Select(p => p.dir));
#endif
            foreach (var d in directories)
            {
                var meta = new Meta { name = Path.GetFileName(d) };
                var mj = Path.Combine(d, "patch.json");
                try { if (File.Exists(mj)) JsonUtility.FromJsonOverwrite(File.ReadAllText(mj), meta); }
                catch (Exception e) { Debug.LogWarning($"[Unidroid] patch {Path.GetFileName(d)}: bad patch.json: {e.Message}"); }
                if (string.IsNullOrEmpty(meta.name)) meta.name = Path.GetFileName(d);
                if (!meta.enabled) { Debug.Log($"[Unidroid] patch '{meta.name}': disabled"); continue; }
                var lua = Path.Combine(d, "patch.lua");
                var p = new Loaded { name = meta.name, dir = d };
                int before = UnidroidHooks.Count;
                try
                {
                    p.script = NewScript(p);
                    string script = File.Exists(lua) ? File.ReadAllText(lua) : null;
#if UNIDROID_HYBRIDCLR
                    var compatibilityPack = UnidroidCompatibility.Packs.FirstOrDefault(pack => pack.dir == d);
                    if (compatibilityPack != null && compatibilityPack.meta.files.Any(f => f.path == "patch.lua"))
                        script = System.Text.Encoding.UTF8.GetString(UnidroidCompatibility.ReadPayload(compatibilityPack, "patch.lua"));
#endif
                    if (script != null) p.script.DoString(script, null, meta.name + "/patch.lua");
                    loaded.Add(p);
                    Debug.Log($"[Unidroid] patch '{meta.name}' loaded ({(File.Exists(lua) ? "patch.lua" : "no patch.lua")}), methods hooked: {UnidroidHooks.Count - before}");
                }
                catch (Exception e)
                {
                    throw new InvalidOperationException($"Patch '{meta.name}' failed before game initialization: {(e is InterpreterException ie ? ie.DecoratedMessage : e.Message)}", e);
                }
            }
            if (UnidroidHooks.Count > 0) Debug.Log("[Unidroid] patched methods: " + string.Join(", ", UnidroidHooks.Labels.Take(40)));
            Debug.Log("[Unidroid] settings: " + UnidroidSettings.Describe());
        }

        static Script NewScript(Loaded p)
        {
            var s = new Script(CoreModules.Preset_SoftSandbox);
            var g = s.Globals;
            g["patchDir"] = p.dir;
            g["patchName"] = p.name;
            g["log"] = (Action<DynValue>)(v => Debug.Log($"[Patch {p.name}] {v.ToPrintString()}"));
            UnidroidHooks.Hook H(UnidroidHooks.Kind k, DynValue fn, DynValue value) => new UnidroidHooks.Hook { kind = k, fn = fn, value = value, script = s, patch = p.name };
            void Reg(string t, UnidroidHooks.Hook h)
            {
                var n = UnidroidHooks.Register(t, h);
                Debug.Log(n > 0 ? $"[Unidroid] patch '{p.name}': {h.kind} {t} ({n} method{(n == 1 ? "" : "s")})" : $"[Unidroid] patch '{p.name}': {h.kind} {t}: no such method");
            }
            g["before"] = (Action<string, DynValue>)((t, fn) => Reg(t, H(UnidroidHooks.Kind.Before, fn, null)));
            g["replace"] = (Action<string, DynValue>)((t, fn) => Reg(t, H(UnidroidHooks.Kind.Replace, fn, null)));
            g["after"] = (Action<string, DynValue>)((t, fn) => Reg(t, H(UnidroidHooks.Kind.After, fn, null)));
            g["returns"] = (Action<string, DynValue>)((t, v) => Reg(t, H(UnidroidHooks.Kind.Returns, null, v)));
            g["skip"] = (Action<string>)(t => Reg(t, H(UnidroidHooks.Kind.Returns, null, DynValue.Nil)));
            g["onScene"] = (Action<string, DynValue>)((scene, fn) => sceneHooks.Add((p, scene, fn)));
            g["find"] = (Func<string, GameObject>)FindPath;
            g["disable"] = (Action<string>)(path => { var o = FindPath(path); if (o != null) o.SetActive(false); else Debug.Log($"[Patch {p.name}] disable: {path} not found"); });
            g["type"] = (Func<string, DynValue>)(n => { var t = FindType(n); return t != null ? UserData.CreateStatic(t) : DynValue.Nil; });
            // private members (Lua sees public ones directly): get(obj, "field"), set(obj, "field", v), call(obj, "Method", ...)
            // obj can also be a type from type("Namespace.Type") for static members
            g["get"] = (Func<DynValue, string, DynValue>)((o, n) => DynValue.FromObject(s, Member.Get(Target(o), n)));
            g["set"] = (Action<DynValue, string, DynValue>)((o, n, v) => Member.Set(Target(o), n, v));
            g["call"] = DynValue.NewCallback((ctx, a) =>
            {
                var rest = new DynValue[Math.Max(0, a.Count - 2)];
                for (int i = 0; i < rest.Length; i++) rest[i] = a[i + 2];
                return DynValue.FromObject(s, Member.Call(Target(a[0]), a[1].CastToString(), rest));
            });
            g["shader"] = DynValue.NewCallback((ctx, a) =>
            {
                Dictionary<string, string> props = null;
                if (a.Count > 2 && a[2].Type == DataType.Table)
                {
                    props = new Dictionary<string, string>();
                    foreach (var kv in a[2].Table.Pairs) props[kv.Key.CastToString()] = kv.Value.CastToString();
                }
                Dictionary<string, string> kws = null;
                if (a.Count > 3 && a[3].Type == DataType.Table)
                {
                    kws = new Dictionary<string, string>();
                    foreach (var kv in a[3].Table.Pairs) kws[kv.Key.CastToString()] = kv.Value.CastToString();
                }
                ShaderFixer.Map(a[0].CastToString(), a[1].CastToString(), props, kws);
                return DynValue.Nil;
            });
            g["setting"] = (Func<string, DynValue, bool>)((n, v) => UnidroidSettings.Set(n, v.ToObject()));
            g["loadShaders"] = (Action<string>)(file => ShaderFixer.LoadBundle(Path.Combine(p.dir, file)));
            g["ignoreController"] = (Action<string>)(n => UnidroidInput.Ignored.Add(n.ToLowerInvariant()));
            g["postProcessing"] = (Action<bool>)(on => ShaderFixer.PostProcessingOff = !on);
            return s;
        }

        /// <summary>The object behind a Lua value: an instance, or (for type("...")) the Type for static access.</summary>
        static object Target(DynValue v)
        {
            if (v.Type == DataType.UserData) return v.UserData.Object ?? (object)v.UserData.Descriptor.Type;
            return v.ToObject();
        }

        /// <summary>Reflection on public and private members, instance or static.</summary>
        static class Member
        {
            const BindingFlags All = BindingFlags.Public | BindingFlags.NonPublic | BindingFlags.Instance | BindingFlags.Static | BindingFlags.FlattenHierarchy;
            static (Type t, object inst) Split(object o)
            {
                if (o is Type t) return (t, null);
                return (o.GetType(), o);
            }

            static MemberInfo Find(Type t, string n)
            {
                for (var c = t; c != null; c = c.BaseType)
                {
                    var f = c.GetField(n, All | BindingFlags.DeclaredOnly); if (f != null) return f;
                    var p = c.GetProperty(n, All | BindingFlags.DeclaredOnly); if (p != null) return p;
                }
                throw new ScriptRuntimeException($"{t.Name} has no field or property '{n}'");
            }

            public static object Get(object o, string n)
            {
                var (t, inst) = Split(o);
                var m = Find(t, n);
                return m is FieldInfo f ? f.GetValue(inst) : ((PropertyInfo)m).GetValue(inst, null);
            }

            public static void Set(object o, string n, DynValue v)
            {
                var (t, inst) = Split(o);
                var m = Find(t, n);
                if (m is FieldInfo f) f.SetValue(inst, v.ToObject(f.FieldType));
                else { var p = (PropertyInfo)m; p.SetValue(inst, v.ToObject(p.PropertyType), null); }
            }

            public static object Call(object o, string n, DynValue[] args)
            {
                var (t, inst) = Split(o);
                for (var c = t; c != null; c = c.BaseType)
                    foreach (var mi in c.GetMethods(All | BindingFlags.DeclaredOnly))
                    {
                        if (mi.Name != n) continue;
                        var ps = mi.GetParameters();
                        if (ps.Length != args.Length) continue;
                        var conv = new object[ps.Length];
                        for (int i = 0; i < ps.Length; i++) conv[i] = args[i].ToObject(ps[i].ParameterType);
                        return mi.Invoke(mi.IsStatic ? null : inst, conv);
                    }
                throw new ScriptRuntimeException($"{t.Name} has no method '{n}' taking {args.Length} arguments");
            }
        }

        static Type FindType(string n)
        {
            var t = Type.GetType(n);
            if (t != null) return t;
            foreach (var a in AppDomain.CurrentDomain.GetAssemblies()) { t = a.GetType(n); if (t != null) return t; }
            return null;
        }

        /// <summary>"Root/Child/Grandchild" in any loaded scene, inactive objects included.</summary>
        public static GameObject FindPath(string path)
        {
            var parts = path.Split(new[] { '/' }, 2);
            for (int i = 0; i < SceneManager.sceneCount; i++)
            {
                var sc = SceneManager.GetSceneAt(i);
                if (!sc.isLoaded) continue;
                foreach (var root in sc.GetRootGameObjects())
                {
                    if (root.name != parts[0]) continue;
                    if (parts.Length == 1) return root;
                    var t = root.transform.Find(parts[1]);
                    if (t != null) return t.gameObject;
                }
            }
            return null;
        }

        public static void SceneLoaded(Scene scene)
        {
            foreach (var (p, name, fn) in sceneHooks)
            {
                if (name != "*" && name != scene.name && name != scene.path) continue;
                try { p.script.Call(fn, scene.name); }
                catch (Exception e) { Debug.LogError($"[Unidroid] patch '{p.name}' onScene {name}: {(e is InterpreterException ie ? ie.DecoratedMessage : e.Message)}"); }
            }
        }
    }
}
