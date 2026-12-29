using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using UnityEngine;
using UnityEngine.SceneManagement;

namespace Unidroid
{
    /// <summary>
    /// Replacements for engine calls in the game's code. AssemblyPatcher rewrites the game's IL at
    /// build time so these are called instead of the originals (IL2CPP can't be hooked like Mono).
    /// Every member keeps the original signature.
    /// </summary>
    /// <summary>
    /// runner.json (written by the Unidroid app), read on first use: the game's own
    /// [RuntimeInitializeOnLoadMethod]s can run before the boot scene does.
    /// </summary>
    public static class UnidroidEnv
    {
        [Serializable] public class PathOverride { public string source, destination; }
        [Serializable] public class Manifest
        {
            public int format;
            public string gameData;            // the PC game's "_Data" folder (external storage)
            public string bundles;             // folder with scene/resources bundles converted on the phone
            public List<string> scenes = new List<string>();
            public List<string> levels = new List<string>();
            public List<string> preload = new List<string>();   // non-scene bundles, loaded up front
            public bool sceneBundles;                            // levels are real scene bundles (load by path)
            public List<PathOverride> pathOverrides = new List<PathOverride>();
            public List<string> assemblyRenames = new List<string>();   // version runner: "SomeGameAsm=U0______________" (same length)
        }

        public static Manifest M;
        public static string FilePath;
        static bool bundlesLoaded;

        public static string ManifestPath()
        {
#if UNITY_ANDROID && !UNITY_EDITOR
            try
            {
                using (var up = new AndroidJavaClass("com.unity3d.player.UnityPlayer"))
                using (var act = up.GetStatic<AndroidJavaObject>("currentActivity"))
                using (var intent = act.Call<AndroidJavaObject>("getIntent"))
                {
                    var p = intent.Call<string>("getStringExtra", "unidroid.runner");
                    if (!string.IsNullOrEmpty(p)) return p;
                }
            }
            catch (Exception e) { Debug.LogWarning("[Unidroid] no intent: " + e.Message); }
#endif
            return Path.Combine(Application.persistentDataPath, "runner.json");
        }

        /// <summary>A type by full name in any loaded assembly (a version runner may have renamed the game's assemblies).</summary>
        public static Type FindType(string fullName)
        {
            foreach (var a in AppDomain.CurrentDomain.GetAssemblies())
            {
                Type t = null;
                try { t = a.GetType(fullName); } catch { }
                if (t != null) return t;
            }
            return null;
        }

        public static bool Ensure()
        {
            if (M != null) return true;
            try
            {
                var p = ManifestPath();
                if (p == null || !File.Exists(p)) return false;
                M = JsonUtility.FromJson<Manifest>(File.ReadAllText(p));
                FilePath = p;
                UnidroidScenes.ScenePaths = M.scenes;
                UnidroidScenes.Levels = M.levels;
                UnidroidScenes.BundleDir = M.bundles;
                UnidroidScenes.Native = M.sceneBundles;
                return true;
            }
            catch (Exception e) { Debug.LogWarning("[Unidroid] runner.json: " + e.Message); return false; }
        }

        /// <summary>Every non-scene bundle (the game's MonoScripts, Resources, each scene's shared assets), once.</summary>
        public static void EnsureBundles()
        {
            UnidroidBootstrapper.EnsureStarted();   // game code can get here before the runner's own start-up hook
            ShaderFixer.Init();   // record the runner's own shaders before the game's arrive
            if (bundlesLoaded || !Ensure()) return;
            bundlesLoaded = true;
            var names = M.preload != null && M.preload.Count > 0 ? M.preload : new List<string> { "shared", "resources" };
            foreach (var name in names)
            {
                var f = Path.Combine(M.bundles ?? "", name + ".bundle");
                if (!File.Exists(f)) { Debug.LogWarning($"[Unidroid] {f} missing"); continue; }
                var b = AssetBundle.LoadFromFile(f);
                if (b == null) { Debug.LogError($"[Unidroid] can't load {f}"); continue; }
                Debug.Log($"[Unidroid] loaded {name}.bundle ({b.GetAllAssetNames().Length} entries)");
                if (name == "resources") UnidroidResources.Bundles.Add(b);
            }
        }
    }

    public static class UnidroidPaths
    {
        /// <summary>Folder that holds the game's own files (its "_Data" folder on PC).</summary>
        public static string GameData => UnidroidEnv.Ensure() ? UnidroidEnv.M.gameData ?? "" : "";

        // Application.streamingAssetsPath -> the PC game's StreamingAssets on external storage
        public static string get_streamingAssetsPath() => Path.Combine(GameData, "StreamingAssets");
        // Application.dataPath -> the PC game's _Data folder
        public static string get_dataPath() => GameData;
    }

    /// <summary>
    /// Scenes come from bundles converted on the phone: each holds the scene's root objects. Loading a
    /// game scene loads the runner's empty "Empty" scene (so Unity's scene events still happen) and
    /// fills it with clones of those roots. Game code calling SceneManager.LoadScene* is redirected here.
    /// </summary>
    public static class UnidroidScenes
    {
        public const string Host = "Empty";
        public static List<string> ScenePaths = new List<string>();   // build index -> original scene path
        public static List<string> Levels = new List<string>();       // build index -> "levelN" bundle name
        public static string BundleDir = "";
        static readonly Queue<int> pending = new Queue<int>();
        static readonly Dictionary<int, AssetBundle> bundles = new Dictionary<int, AssetBundle>();

        public static int IndexOf(string name)
        {
            for (int i = 0; i < ScenePaths.Count; i++)
            {
                var p = ScenePaths[i];
                if (string.Equals(p, name, StringComparison.OrdinalIgnoreCase) ||
                    string.Equals(Path.GetFileNameWithoutExtension(p), Path.GetFileNameWithoutExtension(name), StringComparison.OrdinalIgnoreCase))
                    return i;
            }
            return -1;   // not in the build list: maybe in one of the game's own scene bundles
        }

        /// <summary>
        /// True when Prepare wrote each game scene as a real scene bundle: Unity then loads it natively by path,
        /// so references between its objects, Awake order and scene settings are exactly as in the game.
        /// Otherwise the scene's roots are cloned into the "Empty" host scene (older Prepare output).
        /// </summary>
        public static bool Native;

        static string Queue(int i)
        {
            if (Native)
            {
                if (i < 0 || i >= ScenePaths.Count) return Host;
                Bundle(i);   // must be loaded before Unity can find the scene
                return ScenePaths[i];
            }
            if (i >= 0) pending.Enqueue(i);
            return Host;
        }

        public static void LoadScene(int i) => SceneManager.LoadScene(Queue(i));
        /// <summary>A scene the build list doesn't have may come from one of the game's own scene bundles: Unity knows it by name.</summary>
        static string ByName(string n)
        {
            var i = IndexOf(n);
            if (i >= 0) return Queue(i);
            Debug.Log($"[Unidroid] scene '{n}' isn't in the game's build list: loading it by name (game scene bundle)");
            return n;
        }

        public static void LoadScene(string n) => SceneManager.LoadScene(ByName(n));
        public static void LoadScene(int i, LoadSceneMode m) => SceneManager.LoadScene(Queue(i), m);
        public static void LoadScene(string n, LoadSceneMode m) => SceneManager.LoadScene(ByName(n), m);
        public static AsyncOperation LoadSceneAsync(int i) => SceneManager.LoadSceneAsync(Queue(i));
        public static AsyncOperation LoadSceneAsync(string n) => SceneManager.LoadSceneAsync(ByName(n));
        public static AsyncOperation LoadSceneAsync(int i, LoadSceneMode m) => SceneManager.LoadSceneAsync(Queue(i), m);
        public static AsyncOperation LoadSceneAsync(string n, LoadSceneMode m) => SceneManager.LoadSceneAsync(ByName(n), m);

        // host scene (by handle) -> the game scene it holds (build index)
        static readonly Dictionary<int, int> hosted = new Dictionary<int, int>();

        static int IndexOfQuiet(string name)
        {
            for (int i = 0; i < ScenePaths.Count; i++)
                if (string.Equals(ScenePaths[i], name, StringComparison.OrdinalIgnoreCase) ||
                    string.Equals(Path.GetFileNameWithoutExtension(ScenePaths[i]), Path.GetFileNameWithoutExtension(name ?? ""), StringComparison.OrdinalIgnoreCase))
                    return i;
            return -1;
        }

        static Scene HostOf(int index)
        {
            for (int k = 0; k < SceneManager.sceneCount; k++)
            {
                var s = SceneManager.GetSceneAt(k);
                if (hosted.TryGetValue(s.handle, out var i) && i == index) return s;
            }
            return default;
        }

        static bool Hosted(Scene s, out int index) { index = -1; return s.IsValid() && hosted.TryGetValue(s.handle, out index); }

        // SceneManager.* lookups by the game's names/indexes find the host scene holding that game scene
        public static Scene GetSceneByName(string name) { var h = HostOf(IndexOfQuiet(name)); return h.IsValid() ? h : SceneManager.GetSceneByName(name); }
        public static Scene GetSceneByPath(string path) { var h = HostOf(IndexOfQuiet(path)); return h.IsValid() ? h : SceneManager.GetSceneByPath(path); }
        public static Scene GetSceneByBuildIndex(int i) { var h = HostOf(i); return h.IsValid() ? h : SceneManager.GetSceneByBuildIndex(i); }
        public static bool SetActiveScene(Scene s)
        {
            if (!s.IsValid() || !s.isLoaded) { Debug.LogWarning("[Unidroid] SetActiveScene: scene not loaded, ignored"); return false; }
            return SceneManager.SetActiveScene(s);
        }
        public static AsyncOperation UnloadSceneAsync(string name) { var h = HostOf(IndexOfQuiet(name)); return h.IsValid() ? SceneManager.UnloadSceneAsync(h) : SceneManager.UnloadSceneAsync(name); }
        public static AsyncOperation UnloadSceneAsync(int i) { var h = HostOf(i); return h.IsValid() ? SceneManager.UnloadSceneAsync(h) : SceneManager.UnloadSceneAsync(i); }
        public static AsyncOperation UnloadSceneAsync(Scene s) => SceneManager.UnloadSceneAsync(s);
        // Scene.name/path/buildIndex of a host scene are those of the game scene inside it
        public static string get_name(ref Scene s) => Hosted(s, out var i) && i < ScenePaths.Count ? Path.GetFileNameWithoutExtension(ScenePaths[i]) : s.name;
        public static string get_path(ref Scene s) => Hosted(s, out var i) && i < ScenePaths.Count ? ScenePaths[i] : s.path;
        public static int get_buildIndex(ref Scene s)
        {
            if (Hosted(s, out var i)) return i;
            var byPath = IndexOfQuiet(s.path);   // scenes from bundles report -1
            return byPath >= 0 ? byPath : s.buildIndex;
        }

        static bool stylesLogged;
        /// <summary>Ren'Py style definitions the game loaded (are the "missing parent styles" in the data at all?).</summary>
        static void LogStyles()
        {
            if (stylesLogged) return;
            try
            {
                var t = UnidroidEnv.FindType("RenPyParser.VGPrompter.DataHolders.StyleDefinitions");
                if (t == null) return;
                foreach (var so in Resources.FindObjectsOfTypeAll(t))
                {
                    stylesLogged = true;
                    var list = t.GetField("styles")?.GetValue(so) as System.Collections.IEnumerable;
                    if (list == null) { Debug.Log($"[Unidroid] styles '{so.name}': no list"); continue; }
                    var names = new List<string>();
                    foreach (var e in list)
                    {
                        if (e == null) { names.Add("(null)"); continue; }
                        var et = e.GetType();
                        names.Add($"{et.GetField("name")?.GetValue(e)}<{et.GetField("parentStyle")?.GetValue(e)}");
                    }
                    Debug.Log($"[Unidroid] styles '{so.name}': {names.Count}: {string.Join(" ", names)}");
                }
            }
            catch (Exception e) { Debug.LogWarning("[Unidroid] style list: " + e.Message); }
        }

        /// <summary>Registered before any game code, so the scene is filled before the game's own sceneLoaded handlers run.</summary>
        public static void OnSceneLoaded(Scene scene, LoadSceneMode mode)
        {
            if (Native)
            {
                ShaderFixer.FixAll();
                Debug.Log($"[Unidroid] scene {IndexOfQuiet(scene.path)} ({scene.path}): {scene.rootCount} root objects (scene bundle)");
                LogStyles();
                UnidroidPatches.SceneLoaded(scene);
                return;
            }
            if (scene.name != Host || pending.Count == 0) return;
            int i = pending.Dequeue();
            hosted[scene.handle] = i;
            var b = Bundle(i);
            if (b == null) return;
            var names = b.GetAllAssetNames();
            Array.Sort(names, (x, y) => Num(x).CompareTo(Num(y)));
            // Like a real scene load: every object exists before any of them wakes up. Each root is cloned
            // switched off, and only when all are there are they switched on, in scene order. (Cloning them
            // live made the first ones' Awake look for objects that didn't exist yet: the game's screen
            // manager found no screens and threw every frame.)
            var clones = new List<(GameObject go, bool active)>();
            foreach (var name in names)
            {
                var prefab = b.LoadAsset<GameObject>(name);
                if (prefab == null) continue;
                bool wasActive = prefab.activeSelf;
                prefab.SetActive(false);
                var go = UnityEngine.Object.Instantiate(prefab);
                prefab.SetActive(wasActive);
                go.name = prefab.name;
                SceneManager.MoveGameObjectToScene(go, scene);
                clones.Add((go, wasActive));
            }
            ShaderFixer.FixAll();   // materials are fixed before anything renders
            foreach (var (go, active) in clones)
                if (active)
                    try { go.SetActive(true); } catch (Exception e) { Debug.LogException(e); }
            int n = clones.Count;
            ShaderFixer.FixAll();
            Debug.Log($"[Unidroid] scene {i} ({(i < ScenePaths.Count ? ScenePaths[i] : "?")}): {n} root objects");
        }

        static int Num(string s) { var d = new string(s.Where(char.IsDigit).ToArray()); return int.TryParse(d, out var v) ? v : 0; }

        static AssetBundle Bundle(int i)
        {
            if (bundles.TryGetValue(i, out var b)) return b;
            var level = i >= 0 && i < Levels.Count ? Levels[i] : "level" + i;
            var f = Path.Combine(BundleDir, level + ".bundle");
            b = File.Exists(f) ? AssetBundle.LoadFromFile(f) : null;
            Debug.Log(b != null ? $"[Unidroid] loaded {f}: {b.GetAllAssetNames().Length} entries" : $"[Unidroid] can't load scene bundle {f}");
            bundles[i] = b;
            return b;
        }
    }

    /// <summary>
    /// Unity refuses to open a bundle whose files are already open ("another AssetBundle with the same files is
    /// already loaded") and returns null, which games treat as "doesn't exist". Some load the same bundle from
    /// two places (DDLC Plus: its jukebox and its story both open bgm-coarse). Every bundle opened through
    /// here is remembered by the names of the files inside it, and a second open gets the first bundle back.
    /// </summary>
    public static class UnidroidBundles
    {
        static readonly Dictionary<string, AssetBundle> byFile = new Dictionary<string, AssetBundle>();

        public static AssetBundle LoadFromStream(Stream s) => Open(s, () => AssetBundle.LoadFromStream(s));
        public static AssetBundle LoadFromStream(Stream s, uint crc) => Open(s, () => AssetBundle.LoadFromStream(s, crc));
        public static AssetBundle LoadFromStream(Stream s, uint crc, uint buffer) => Open(s, () => AssetBundle.LoadFromStream(s, crc, buffer));
        public static AssetBundle LoadFromFile(string path) { path = UnidroidFiles.ReadPath(path); return OpenFile(path, () => AssetBundle.LoadFromFile(path)); }
        public static AssetBundle LoadFromFile(string path, uint crc) { path = UnidroidFiles.ReadPath(path); return OpenFile(path, () => AssetBundle.LoadFromFile(path, crc)); }
        public static AssetBundle LoadFromFile(string path, uint crc, ulong offset) { path = UnidroidFiles.ReadPath(path); return OpenFile(path, () => AssetBundle.LoadFromFile(path, crc, offset)); }
        public static AssetBundleCreateRequest LoadFromFileAsync(string path) => AssetBundle.LoadFromFileAsync(UnidroidFiles.ReadPath(path));
        public static AssetBundleCreateRequest LoadFromFileAsync(string path, uint crc) => AssetBundle.LoadFromFileAsync(UnidroidFiles.ReadPath(path), crc);
        public static AssetBundleCreateRequest LoadFromFileAsync(string path, uint crc, ulong offset) => AssetBundle.LoadFromFileAsync(UnidroidFiles.ReadPath(path), crc, offset);

        static AssetBundle OpenFile(string path, Func<AssetBundle> load)
        {
            List<string> names = null;
            try { using (var f = File.OpenRead(path)) names = NodeNames(f); } catch { }
            return Finish(names, load);
        }

        static AssetBundle Open(Stream s, Func<AssetBundle> load)
        {
            List<string> names = null;
            if (s != null && s.CanSeek)
                try { var at = s.Position; names = NodeNames(s); s.Position = at; } catch { }
            return Finish(names, load);
        }

        static AssetBundle Finish(List<string> names, Func<AssetBundle> load)
        {
            if (names != null)
                foreach (var n in names)
                    if (byFile.TryGetValue(n, out var open) && open != null) return open;   // already open: hand it back
            var b = load();
            if (b != null && names != null) foreach (var n in names) byFile[n] = b;
            return b;
        }

        /// <summary>Names of the serialized files in a UnityFS archive (directory uncompressed or LZ4), or null.</summary>
        static List<string> NodeNames(Stream s)
        {
            var start = s.Position;
            var head = new byte[512]; int got = s.Read(head, 0, head.Length);
            int p = 0;
            string CStr(byte[] b, ref int q) { int e = Array.IndexOf(b, (byte)0, q); var r = System.Text.Encoding.ASCII.GetString(b, q, e - q); q = e + 1; return r; }
            uint BE(byte[] b, ref int q) { uint v = (uint)(b[q] << 24 | b[q + 1] << 16 | b[q + 2] << 8 | b[q + 3]); q += 4; return v; }
            if (CStr(head, ref p) != "UnityFS") return null;
            uint ver = BE(head, ref p); CStr(head, ref p); CStr(head, ref p);
            p += 8; int cSize = (int)BE(head, ref p), uSize = (int)BE(head, ref p); uint flags = BE(head, ref p);
            if (ver >= 7) p = (p + 15) & ~15;
            if ((flags & 0x80) != 0) return null;   // directory at the end: not worth it here
            var info = new byte[cSize];
            s.Position = start + p; int read = 0; while (read < cSize) { int n = s.Read(info, read, cSize - read); if (n <= 0) return null; read += n; }
            int kind = (int)(flags & 0x3f);
            if (kind == 2 || kind == 3) info = Lz4(info, uSize); else if (kind != 0) return null;
            int q2 = 16;
            int blocks = (int)BE(info, ref q2); q2 += blocks * 10;
            int nodes = (int)BE(info, ref q2);
            var names = new List<string>();
            for (int i = 0; i < nodes; i++) { q2 += 16; uint fl = BE(info, ref q2); var nm = CStr(info, ref q2); if ((fl & 4) != 0) names.Add(nm); }
            return names;
        }

        static byte[] Lz4(byte[] src, int n)
        {
            var o = new byte[n]; int i = 0, j = 0;
            while (i < src.Length)
            {
                int t = src[i++], l = t >> 4;
                if (l == 15) { int x; do { x = src[i++]; l += x; } while (x == 255); }
                Array.Copy(src, i, o, j, l); i += l; j += l;
                if (i >= src.Length) break;
                int off = src[i] | (src[i + 1] << 8); i += 2;
                int m = t & 15; if (m == 15) { int x; do { x = src[i++]; m += x; } while (x == 255); }
                m += 4;
                for (int k = 0; k < m; k++) { o[j] = o[j - off]; j++; }
            }
            return o;
        }
    }

    /// <summary>Marshal calls that can't work under IL2CPP for PC-only native code (which is stubbed).</summary>
    public static class UnidroidInterop
    {
        public static IntPtr GetFunctionPointerForDelegate(Delegate d) => IntPtr.Zero;
        public static IntPtr GetFunctionPointerForDelegate<TDelegate>(TDelegate d) => IntPtr.Zero;
    }

    /// <summary>
    /// Inspector-wired events (Button.onClick etc.) store their argument's type as text, e.g.
    /// "DDLC.Screens.PoetryGameScreen.WordSelect, Assembly-CSharp". The game's Assembly-CSharp is
    /// Assembly-GameCS in the runner, so Unity can't find that type and drops the call silently
    /// (DDLC's poem words did nothing). Rewrite those names before the events are first used.
    /// </summary>
    public static class UnidroidEvents
    {
        static readonly HashSet<int> seen = new HashSet<int>();
        static readonly Dictionary<Type, System.Reflection.FieldInfo[]> eventFields = new Dictionary<Type, System.Reflection.FieldInfo[]>();
        static System.Reflection.FieldInfo fCalls, fList, fArgs, fTypeName;
        static System.Reflection.MethodInfo mDirty;
        static bool broken;
        static int fixedTotal;
        const System.Reflection.BindingFlags Inst = System.Reflection.BindingFlags.Instance | System.Reflection.BindingFlags.Public | System.Reflection.BindingFlags.NonPublic;

        static bool Init()
        {
            if (fCalls != null) return true;
            if (broken) return false;
            try
            {
                var ueb = typeof(UnityEngine.Events.UnityEventBase);
                fCalls = ueb.GetField("m_PersistentCalls", Inst);
                mDirty = ueb.GetMethod("DirtyPersistentCalls", Inst);
                fList = fCalls?.FieldType.GetField("m_Calls", Inst);
                var callType = fList?.FieldType.GetGenericArguments()[0];
                fArgs = callType?.GetField("m_Arguments", Inst);
                fTypeName = fArgs?.FieldType.GetField("m_ObjectArgumentAssemblyTypeName", Inst);
                if (fCalls == null || fList == null || fArgs == null || fTypeName == null) throw new Exception("UnityEvent internals not found");
                return true;
            }
            catch (Exception e) { broken = true; fCalls = null; Debug.LogWarning("[Unidroid] event fix unavailable: " + e.Message); return false; }
        }

        static System.Reflection.FieldInfo[] FieldsOf(Type t)
        {
            if (eventFields.TryGetValue(t, out var f)) return f;
            var l = new List<System.Reflection.FieldInfo>();
            for (var c = t; c != null && c != typeof(MonoBehaviour); c = c.BaseType)
                foreach (var fi in c.GetFields(Inst | System.Reflection.BindingFlags.DeclaredOnly))
                    if (typeof(UnityEngine.Events.UnityEventBase).IsAssignableFrom(fi.FieldType)) l.Add(fi);
            return eventFields[t] = l.ToArray();
        }

        public static void FixAll()
        {
            if (!Init()) return;
            int n = 0;
            foreach (var mb in Resources.FindObjectsOfTypeAll<MonoBehaviour>())
            {
                if (mb == null || !seen.Add(mb.GetInstanceID())) continue;
                foreach (var fi in FieldsOf(mb.GetType()))
                    try { if (fi.GetValue(mb) is UnityEngine.Events.UnityEventBase ev) n += Fix(ev); } catch { }
            }
            if (n > 0) { fixedTotal += n; Debug.Log($"[Unidroid] event argument types renamed to Assembly-GameCS: {n} (total {fixedTotal})"); }
        }

        static int Fix(UnityEngine.Events.UnityEventBase ev)
        {
            var group = fCalls.GetValue(ev);
            if (!(fList.GetValue(group) is System.Collections.IList calls)) return 0;
            int n = 0;
            foreach (var call in calls)
            {
                var args = fArgs.GetValue(call);
                if (args == null) continue;
                var name = fTypeName.GetValue(args) as string;
                if (string.IsNullOrEmpty(name) || !name.Contains("Assembly-CSharp")) continue;
                fTypeName.SetValue(args, name.Replace("Assembly-CSharp", "Assembly-GameCS"));
                n++;
            }
            if (n > 0) mDirty?.Invoke(ev, null);   // rebuild if it was already used
            return n;
        }
    }

    /// <summary>
    /// Shader.Find and Material.Set* from the game's code. A game shader asked for by name comes back as the
    /// runner shader it maps to; a material the game touches is fixed right away; values set under a game
    /// property name also go to the runner property it was mapped to (patches: shader(..., {...})).
    /// </summary>
    public static class UnidroidMaterials
    {
        public static Shader Find(string name)
        {
            var sh = Shader.Find(name);
            if (sh == null && UnidroidSettings.ShaderFix && !string.IsNullOrEmpty(name) && !name.StartsWith("Hidden/"))
            {
                // the game's shader isn't loaded here at all (e.g. one of its "always included" shaders): use the
                // runner's mapping for it (patch: shader(...)) or its stand-in, rather than null (crashes the caller)
                var mapped = ShaderFixer.For(name);
                if (mapped != null) Debug.Log($"[Unidroid] Shader.Find('{name}'): not in the game data here, using '{mapped.name}'");
                return mapped;
            }
            if (sh == null || ShaderFixer.IsOurs(sh) || !UnidroidSettings.ShaderFix) return sh;
            if (name.StartsWith("Hidden/") || name.StartsWith("Skybox/")) return sh;
            return ShaderFixer.For(name) ?? sh;
        }

        static int Rename(Material m, int id)
        {
            if (m == null) return -1;
            var sh = m.shader;
            if (sh != null && !ShaderFixer.IsOurs(sh) && UnidroidSettings.ShaderFix) { ShaderFixer.Fix(m); sh = m.shader; }
            return sh != null && ShaderFixer.Renames.TryGetValue(sh.GetInstanceID(), out var r) && r.TryGetValue(id, out var to) ? to : -1;
        }

        public static void SetFloat(Material m, string name, float v) => SetFloat(m, Shader.PropertyToID(name), v);
        public static void SetFloat(Material m, int id, float v) { m.SetFloat(id, v); var to = Rename(m, id); if (to >= 0) m.SetFloat(to, v); }
        public static void SetInt(Material m, string name, int v) => SetInt(m, Shader.PropertyToID(name), v);
        public static void SetInt(Material m, int id, int v) { m.SetInt(id, v); var to = Rename(m, id); if (to >= 0) m.SetInt(to, v); }
        public static void SetColor(Material m, string name, Color v) => SetColor(m, Shader.PropertyToID(name), v);
        public static void SetColor(Material m, int id, Color v) { m.SetColor(id, v); var to = Rename(m, id); if (to >= 0) m.SetColor(to, v); }
        public static void SetVector(Material m, string name, Vector4 v) => SetVector(m, Shader.PropertyToID(name), v);
        public static void SetVector(Material m, int id, Vector4 v) { m.SetVector(id, v); var to = Rename(m, id); if (to >= 0) m.SetVector(to, v); }
        static string RenameKeyword(Material m, string k)
        {
            if (m == null || k == null) return null;
            var sh = m.shader;
            if (sh != null && !ShaderFixer.IsOurs(sh) && UnidroidSettings.ShaderFix) { ShaderFixer.Fix(m); sh = m.shader; }
            return sh != null && ShaderFixer.KeywordRenames.TryGetValue(sh.GetInstanceID(), out var r) && r.TryGetValue(k, out var to) ? to : null;
        }
        public static void EnableKeyword(Material m, string k) { m.EnableKeyword(k); var to = RenameKeyword(m, k); if (to != null) m.EnableKeyword(to); }
        public static void DisableKeyword(Material m, string k) { m.DisableKeyword(k); var to = RenameKeyword(m, k); if (to != null) m.DisableKeyword(to); }

        public static void SetTexture(Material m, string name, Texture v) => SetTexture(m, Shader.PropertyToID(name), v);
        public static void SetTexture(Material m, int id, Texture v) { m.SetTexture(id, v); var to = Rename(m, id); if (to >= 0) m.SetTexture(to, v); }
    }

    /// <summary>
    /// The runner's general behaviours, each switchable from patches with setting("name", value).
    /// Defaults are what works for most Unity games.
    /// </summary>
    public static class UnidroidSettings
    {
        public static bool Overlay = true;            // corner label (scene, fps)
        public static bool TapLog = true;             // what each tap hits (first 40)
        public static bool Reports = true;            // screen/graphics/text reports every 10 s
        public static bool ShaderFix = true;          // replace the game's PC-only shaders
        public static bool EventFix = true;           // rename Assembly-CSharp in inspector-wired events
        public static bool ControllerFilter = true;   // hide the phone's pseudo controllers
        public static bool ResolutionFix = true;      // phone-sized Screen.resolutions, ignore SetResolution

        public static bool Set(string name, object value)
        {
            var f = typeof(UnidroidSettings).GetField(name, System.Reflection.BindingFlags.Public | System.Reflection.BindingFlags.Static | System.Reflection.BindingFlags.IgnoreCase);
            if (f == null || f.FieldType != typeof(bool)) { Debug.LogWarning($"[Unidroid] setting '{name}' doesn't exist"); return false; }
            f.SetValue(null, Convert.ToBoolean(value));
            Debug.Log($"[Unidroid] setting {f.Name} = {f.GetValue(null)}");
            return true;
        }

        public static string Describe() => string.Join(", ", typeof(UnidroidSettings).GetFields(System.Reflection.BindingFlags.Public | System.Reflection.BindingFlags.Static)
            .Where(f => f.FieldType == typeof(bool)).Select(f => $"{f.Name}={f.GetValue(null)}"));
    }

    /// <summary>Input calls: hide the phone's own pseudo controllers from the game.</summary>
    public static class UnidroidInput
    {
        static string lastLogged;
        /// <summary>Same length and order as Unity's list (indices matter); pseudo devices come back as "" (= no controller).</summary>
        public static string[] GetJoystickNames()
        {
            var names = Input.GetJoystickNames();
            if (!UnidroidSettings.ControllerFilter) return names;
            var outp = new string[names.Length];
            for (int i = 0; i < names.Length; i++) outp[i] = IsPseudo(names[i]) ? "" : names[i];
            var key = string.Join("|", names);
            if (key != lastLogged && names.Length > 0) { lastLogged = key; Debug.Log($"[Unidroid] controllers: {string.Join(", ", names.Select(n => IsPseudo(n) ? n + " (ignored)" : n))}"); }
            return outp;
        }

        /// <summary>More names to hide (lower case), from patches: ignoreController("...").</summary>
        public static readonly HashSet<string> Ignored = new HashSet<string>();

        static bool IsPseudo(string n)
        {
            if (string.IsNullOrEmpty(n)) return true;
            var l = n.ToLowerInvariant();
            if (Ignored.Contains(l)) return true;
            return l == "virtual" || l.StartsWith("uinput") || l.Contains("gpio") || l.Contains("keypad") || l.Contains("touch")
                || l.Contains("fingerprint") || l.Contains("qwerty") || l.Contains("pmic") || l.Contains("haptic");
        }
    }

    /// <summary>Screen calls from the game's PC settings screen.</summary>
    public static class UnidroidScreen
    {
        /// <summary>The phone's own size (landscape) plus the usual 16:9 sizes, so PC resolution menus have entries.</summary>
        public static Resolution[] get_resolutions()
        {
            if (!UnidroidSettings.ResolutionFix) return Screen.resolutions;
            int w = Math.Max(Screen.width, Screen.height), h = Math.Min(Screen.width, Screen.height);
            var sizes = new List<Vector2Int> { new Vector2Int(1280, 720), new Vector2Int(1600, 900), new Vector2Int(1920, 1080), new Vector2Int(w, h) };
            int hz = Screen.currentResolution.refreshRate;
            return sizes.Distinct().OrderBy(v => v.x * v.y).Select(v => new Resolution { width = v.x, height = v.y, refreshRate = hz }).ToArray();
        }
        // the phone always runs at its own size; the game's choice is ignored
        public static void SetResolution(int width, int height, bool fullscreen) { if (!UnidroidSettings.ResolutionFix) Screen.SetResolution(width, height, fullscreen); }
        public static void SetResolution(int width, int height, bool fullscreen, int preferredRefreshRate) { if (!UnidroidSettings.ResolutionFix) Screen.SetResolution(width, height, fullscreen, preferredRefreshRate); }
        public static void SetResolution(int width, int height, FullScreenMode fullscreenMode) { if (!UnidroidSettings.ResolutionFix) Screen.SetResolution(width, height, fullscreenMode); }
        public static void SetResolution(int width, int height, FullScreenMode fullscreenMode, int preferredRefreshRate) { if (!UnidroidSettings.ResolutionFix) Screen.SetResolution(width, height, fullscreenMode, preferredRefreshRate); }
    }

    /// <summary>Resources.* served from the bundle made from the game's resources.assets.</summary>
    public static class UnidroidResources
    {
        public static List<AssetBundle> Bundles = new List<AssetBundle>();

        static string Key(string path) => path.Replace('\\', '/').ToLowerInvariant();

        public static UnityEngine.Object Load(string path) => Load(path, typeof(UnityEngine.Object));
        static int logged;
        static void Note(string what) { if (logged++ < 120) Debug.Log("[Unidroid] " + what); }

        public static UnityEngine.Object Load(string path, Type type)
        {
            UnidroidEnv.EnsureBundles();
            foreach (var b in Bundles) { var o = b.LoadAsset(Key(path), type); if (o != null) { Note($"Resources.Load('{path}', {type.Name}): {o.GetType().Name} from the game"); return o; } }
            var r = Resources.Load(path, type);
            Note($"Resources.Load('{path}', {type.Name}): {(r != null ? "runner's own " + r.GetType().Name : "NOT FOUND")} ({Bundles.Count} game bundle(s))");
            return r;
        }
        public static T Load<T>(string path) where T : UnityEngine.Object => (T)Load(path, typeof(T));
        public static UnityEngine.Object[] LoadAll(string path) => LoadAll(path, typeof(UnityEngine.Object));
        public static UnityEngine.Object[] LoadAll(string path, Type type)
        {
            UnidroidEnv.EnsureBundles();
            var prefix = Key(path).TrimEnd('/') + "/";
            var all = new List<UnityEngine.Object>();
            foreach (var b in Bundles)
                foreach (var n in b.GetAllAssetNames())
                    if (n.StartsWith(prefix)) { var o = b.LoadAsset(n, type); if (o != null) all.Add(o); }
            Note($"Resources.LoadAll('{path}', {type.Name}): {all.Count} from the game");
            return all.ToArray();
        }
        public static T[] LoadAll<T>(string path) where T : UnityEngine.Object
        {
            var a = LoadAll(path, typeof(T)); var r = new T[a.Length];
            for (int i = 0; i < a.Length; i++) r[i] = (T)a[i];
            return r;
        }
        public static ResourceRequest LoadAsync(string path) => LoadAsync(path, typeof(UnityEngine.Object));
        public static ResourceRequest LoadAsync(string path, Type type)
        {
            UnidroidEnv.EnsureBundles();
            bool inGame = Bundles.Any(b => b.Contains(Key(path)));
            Note($"Resources.LoadAsync('{path}', {type.Name}): {(inGame ? "IN A GAME BUNDLE, but async loads go to the runner's Resources (not handled yet)" : "runner's Resources")}");
            return Resources.LoadAsync(path, type);
        }
    }

    /// <summary>Windows-only shaders can't run on Android: swap them for the runner's built-in equivalents.</summary>
    public static class ShaderFixer
    {
        // The game's shaders hold PC code only. Unity still reports most of them as supported (isSupported
        // only checks the shader's structure), then draws them magenta or not at all ("Desired shader
        // compiler platform 9 is not available"). So any shader that didn't ship with the runner is replaced.
        static readonly Dictionary<string, Shader> ours = new Dictionary<string, Shader>();
        static readonly HashSet<int> ourIds = new HashSet<int>();
        static readonly Dictionary<string, Shader> cache = new Dictionary<string, Shader>();
        static readonly HashSet<int> seen = new HashSet<int>();
        static readonly HashSet<string> logged = new HashSet<string>();
        static int channelsFixed, channelsLogged;

        static readonly string[] Builtin = { "Sprites/Default", "UI/Default", "Unlit/Transparent", "Unlit/Transparent Cutout", "Unlit/Texture", "Unlit/Color",
            "TextMeshPro/Distance Field", "TextMeshPro/Mobile/Distance Field", "TextMeshPro/Sprite", "Hidden/Internal-GUITexture", "Hidden/Internal-GUITextureClip",
            "Sprites/Mask", "Sprites/Diffuse", "UI/DefaultETC1", "UI/Unlit/Transparent", "UI/Unlit/Text", "UI/Default Font" };

        /// <summary>Records the runner's own shaders. Must run before any game bundle is loaded.</summary>
        public static void Init()
        {
            if (ours.Count > 0) return;
            void Add(Shader x) { if (x == null || !ourIds.Add(x.GetInstanceID())) return; if (!ours.ContainsKey(x.name)) ours[x.name] = x; }
            foreach (var n in Builtin) Add(Shader.Find(n));
            foreach (var sh in Resources.LoadAll<Shader>("")) Add(sh);
            Debug.Log($"[Unidroid] runner shaders: {ours.Count} ({string.Join(", ", ours.Keys.Where(k => !k.StartsWith("Hidden/")).OrderBy(k => k))})");
        }

        /// <summary>
        /// Text must draw from both sides and without the perspective fade: on the phone the camera image can be
        /// flipped (post-processing renders through a texture), which turns text "back-facing", and TMP's
        /// perspective filter fades text by its normal. UI/Default (images) has neither, which is why images showed.
        /// </summary>
        public static void TmpScreenSafe(Material m)
        {
            if (m.HasProperty("_CullMode")) m.SetFloat("_CullMode", 0f);
            if (m.renderQueue < 2450) m.renderQueue = -1;   // copies of materials made before the fix carry queue 2000
            if (m.HasProperty("_PerspectiveFilter")) m.SetFloat("_PerspectiveFilter", 0f);
        }

        /// <summary>From patches: shader("Game/Shader", "Runner/Shader").</summary>
        /// <summary>Game shader name -> (game property -> runner property), from patches.</summary>
        static readonly Dictionary<string, Dictionary<string, string>> propMaps = new Dictionary<string, Dictionary<string, string>>();
        /// <summary>Runner shader instance -> (game property id -> runner property id): what UnidroidMaterials renames.</summary>
        public static readonly Dictionary<int, Dictionary<int, int>> Renames = new Dictionary<int, Dictionary<int, int>>();
        /// <summary>Runner shader instance -> (game keyword -> runner keyword).</summary>
        public static readonly Dictionary<int, Dictionary<string, string>> KeywordRenames = new Dictionary<int, Dictionary<string, string>>();

        /// <summary>
        /// From patches: shader("Game/Shader", "Runner/Shader"[, { _GameProp = "_RunnerProp", ... }]).
        /// Materials using the game shader get the runner one; the game's values for the listed properties go to
        /// the runner's names, now and whenever the game sets them later.
        /// </summary>
        public static void Map(string gameShader, string ourShader, Dictionary<string, string> props = null, Dictionary<string, string> keywords = null)
        {
            Init();
            if (!(ours.TryGetValue(ourShader, out var s) || (s = Shader.Find(ourShader)) != null)) { Debug.LogWarning($"[Unidroid] shader map: '{ourShader}' not found"); return; }
            cache[gameShader] = s;
            if (props != null && props.Count > 0)
            {
                propMaps[gameShader] = props;
                if (!Renames.TryGetValue(s.GetInstanceID(), out var r)) Renames[s.GetInstanceID()] = r = new Dictionary<int, int>();
                foreach (var kv in props) if (kv.Key != kv.Value) r[Shader.PropertyToID(kv.Key)] = Shader.PropertyToID(kv.Value);
            }
            if (keywords != null && keywords.Count > 0)
            {
                if (!KeywordRenames.TryGetValue(s.GetInstanceID(), out var kr)) KeywordRenames[s.GetInstanceID()] = kr = new Dictionary<string, string>();
                foreach (var kv in keywords) kr[kv.Key] = kv.Value;
            }
            Debug.Log($"[Unidroid] shader map: '{gameShader}' -> '{ourShader}'" + (props != null && props.Count > 0 ? " (" + string.Join(", ", props.Select(kv => kv.Key + "→" + kv.Value)) + ")" : "")
                + (keywords != null && keywords.Count > 0 ? " keywords " + string.Join(", ", keywords.Select(kv => kv.Key + "→" + kv.Value)) : ""));
        }

        /// <summary>Copies the game's values for mapped properties (read while the game shader is still set).</summary>
        static void CopyMapped(Material m, Dictionary<string, string> map, Shader from, Shader to)
        {
#if !UNITY_2019_3_OR_NEWER
            // no shader property reflection before 2019.3: floats and textures by name, the rest is forwarded as the game sets it
            var fl = new List<(string to, float v)>(); var tx = new List<(string to, Texture v)>();
            foreach (var kv in map)
            {
                if (!m.HasProperty(kv.Key)) continue;
                var tex = kv.Key.Contains("Tex") ? m.GetTexture(kv.Key) : null;
                if (tex != null) tx.Add((kv.Value, tex)); else fl.Add((kv.Value, m.GetFloat(kv.Key)));
            }
            m.shader = to;
            foreach (var (n, v) in fl) if (m.HasProperty(n)) m.SetFloat(n, v);
            foreach (var (n, v) in tx) if (m.HasProperty(n)) m.SetTexture(n, v);
            return;
#else
            var vals = new List<(string to, int type, object v)>();
            foreach (var kv in map)
            {
                int fi = from.FindPropertyIndex(kv.Key), ti = to.FindPropertyIndex(kv.Value);
                if (fi < 0 || ti < 0) continue;
                var t = to.GetPropertyType(ti);
                object v = t == UnityEngine.Rendering.ShaderPropertyType.Texture ? (object)m.GetTexture(kv.Key)
                    : t == UnityEngine.Rendering.ShaderPropertyType.Color ? (object)m.GetColor(kv.Key)
                    : t == UnityEngine.Rendering.ShaderPropertyType.Vector ? (object)m.GetVector(kv.Key)
                    : m.GetFloat(kv.Key);
                vals.Add((kv.Value, (int)t, v));
            }
            m.shader = to;
            foreach (var (name, type, v) in vals)
            {
                if (v is Texture tex) m.SetTexture(name, tex);
                else if (v is Color c) m.SetColor(name, c);
                else if (v is Vector4 vec) m.SetVector(name, vec);
                else if (v is float f) m.SetFloat(name, f);
            }
#endif
        }

        /// <summary>From patches: loadShaders("file.bundle") - an AssetBundle of shaders built with the game's Unity version.</summary>
        public static void LoadBundle(string file)
        {
            Init();
            try
            {
                var b = AssetBundle.LoadFromFile(file);
                if (b == null) { Debug.LogWarning($"[Unidroid] shader bundle {file}: can't open"); return; }
                var list = b.LoadAllAssets<Shader>();
                foreach (var sh in list)
                {
                    ourIds.Add(sh.GetInstanceID());
                    ours[sh.name] = sh;
                    cache.Remove(sh.name);
                }
                Debug.Log($"[Unidroid] shader bundle {Path.GetFileName(file)}: {string.Join(", ", list.Select(x => x.name))}");
            }
            catch (Exception e) { Debug.LogWarning($"[Unidroid] shader bundle {file}: {e.Message}"); }
        }

        /// <summary>From patches: postProcessing(false).</summary>
        public static bool PostProcessingOff;
        static bool ppOffLogged;
        static readonly HashSet<string> leftAlone = new HashSet<string>();

        public static bool IsOurs(Shader s) => s != null && ourIds.Contains(s.GetInstanceID());

        /// <summary>The runner's shader to use instead of the game's [name].</summary>
        static Shader gameShader;
        static string Props(Shader sh)
        {
#if UNITY_2019_3_OR_NEWER
            try { var n = sh.GetPropertyCount(); var l = new List<string>(); for (int i = 0; i < n; i++) l.Add(sh.GetPropertyName(i)); return string.Join(" ", l); }
            catch (Exception e) { return "? " + e.Message; }
#else
            return "(property list needs Unity 2019.3+)";
#endif
        }

        public static Shader For(string name)
        {
            if (cache.TryGetValue(name, out var s)) return s;
            if (!ours.TryGetValue(name, out s))
            {
                string pick;
                if (name.StartsWith("TextMeshPro/"))
                    pick = name.Contains("Sprite") ? "TextMeshPro/Sprite" : name.Contains("Bitmap") ? "UI/Default"
                         : name.Contains("Mobile") ? "TextMeshPro/Mobile/Distance Field" : "TextMeshPro/Distance Field";
                else if (name.StartsWith("UI/") || name.Contains("/UI/") || name.Contains("UIImage")) pick = "UI/Default";
                else pick = "Sprites/Default";
                ours.TryGetValue(pick, out s);
            }
            cache[name] = s;
            Debug.Log($"[Unidroid] shader '{name}' -> '{(s != null ? s.name : "none")}'" + (gameShader != null ? " (game's properties: " + Props(gameShader) + ")" : ""));
            return s;
        }

        public static void Fix(Material m) => TryFix(m);

        /// <summary>Puts a runner shader on the material; false if it already has one or is left alone.</summary>
        static bool TryFix(Material m)
        {
            if (m == null || m.shader == null || ourIds.Count == 0 || IsOurs(m.shader)) return false;
            var n = m.shader.name;
            // Unity's own internal shaders (IMGUI, blits, error, skybox) are the engine's, not the game's: leave them
            if ((n.StartsWith("Hidden/") && !ours.ContainsKey(n)) || n.StartsWith("Skybox/"))
            {
                if (leftAlone.Add(n)) Debug.Log($"[Unidroid] shader '{n}' left as is (engine-internal name) on material '{m.name}'");
                return false;
            }
            gameShader = m.shader;
            var s = For(n);
            gameShader = null;
            if (s == null) return false;
            if (propMaps.TryGetValue(n, out var pm)) { try { CopyMapped(m, pm, m.shader, s); } catch (Exception e) { Debug.LogWarning($"[Unidroid] shader map {n}: {e.Message}"); m.shader = s; } }
            else m.shader = s;
            // Use the new shader's own draw order. The game's shader couldn't load here, so the material reported
            // the error shader's queue (2000, opaque): text drawn through a camera then went first and every UI
            // background was drawn over it.
            m.renderQueue = -1;
            return true;
        }

        /// <summary>Fixes every material not seen before (cheap to call repeatedly: bundles load more later).</summary>
        public static void FixAll()
        {
            if (UnidroidSettings.EventFix) try { UnidroidEvents.FixAll(); } catch (Exception e) { Debug.LogWarning("[Unidroid] event fix: " + e.Message); }
            if (ours.Count == 0 || !UnidroidSettings.ShaderFix) return;   // Init runs first, at start-up
            int fixedNow = 0;
            // Every material is checked each time, not only new ones: when the game unloads a bundle and loads it
            // again (Samurai Vandalism's maps), Unity gives the reloaded material the same instance id but the
            // game's PC shader again, so "already seen" doesn't mean "already fixed".
            foreach (var m in Resources.FindObjectsOfTypeAll<Material>())
                try
                {
                    bool fresh = seen.Add(m.GetInstanceID());
                    if (TryFix(m)) { fixedNow++; fresh = true; }
                    // TMP text under a perspective camera (DDLC's canvases) fades its edges by how much the text
                    // faces the camera, read from the vertex normal; without usable normals the text vanishes.
                    // Screen text never needs that: turn it off.
                    if (fresh && m.shader != null && m.shader.name.StartsWith("TextMeshPro/")) TmpScreenSafe(m);
                }
                catch (Exception e) { Debug.LogWarning("[Unidroid] material fix: " + e.Message); }
            // materials made at run time (TMP instances, UI clones) copy an already fixed one; still check the live ones
            foreach (var g in Resources.FindObjectsOfTypeAll<UnityEngine.UI.Graphic>())
                try { if (TryFix(g.materialForRendering)) fixedNow++; } catch { }
            if (fixedNow > 0) Debug.Log($"[Unidroid] materials switched to the runner's shaders: {fixedNow}");
            // TMP's shaders read per-vertex scale from UV1 (and normals/tangents): a canvas that doesn't pass
            // them draws SDF text with zero scale, i.e. not at all
            const AdditionalCanvasShaderChannels tmp = AdditionalCanvasShaderChannels.TexCoord1 | AdditionalCanvasShaderChannels.Normal | AdditionalCanvasShaderChannels.Tangent;
            foreach (var c in Resources.FindObjectsOfTypeAll<Canvas>())
                if (c.isRootCanvas && (c.additionalShaderChannels & tmp) != tmp) { c.additionalShaderChannels |= tmp; channelsFixed++; }
            if (channelsFixed != channelsLogged) { channelsLogged = channelsFixed; Debug.Log($"[Unidroid] canvases given TMP's vertex channels: {channelsFixed}"); }
            FixPostProcessing();
        }

        /// <summary>
        /// The game's post-processing (bloom, blur...) uses its PC shaders. Point its PostProcessResources at
        /// the runner's own builds of the same shaders (by name), then restart each PostProcessLayer so it
        /// makes new materials. A layer whose shaders still can't run is switched off: a missing effect is
        /// better than a grey screen ("Invalid pass number" every frame).
        /// </summary>
        public static void FixPostProcessing()
        {
            var resType = UnidroidEnv.FindType("UnityEngine.Rendering.PostProcessing.PostProcessResources");
            var layerType = UnidroidEnv.FindType("UnityEngine.Rendering.PostProcessing.PostProcessLayer");
            if (resType == null || layerType == null) return;
            bool allOk = true; int swapped = 0;
            foreach (var res in Resources.FindObjectsOfTypeAll(resType))
            {
                var shaders = resType.GetField("shaders")?.GetValue(res);
                if (shaders == null) continue;
                foreach (var f in shaders.GetType().GetFields())
                {
                    if (f.FieldType != typeof(Shader)) continue;
                    var sh = f.GetValue(shaders) as Shader;
                    if (sh == null || IsOurs(sh)) continue;
                    if (ours.TryGetValue(sh.name, out var mine)) { f.SetValue(shaders, mine); swapped++; }
                    else allOk = false;
                }
            }
            if (PostProcessingOff) allOk = false;
            foreach (Behaviour layer in UnityEngine.Object.FindObjectsOfType(layerType))
            {
                if (!allOk) { layer.enabled = false; continue; }
                if (swapped > 0 && layer.enabled) { layer.enabled = false; layer.enabled = true; }   // re-creates its materials
            }
            if (swapped > 0 || (!allOk && !ppOffLogged)) { ppOffLogged = !allOk; } else return;
            Debug.Log($"[Unidroid] post-processing: {swapped} shaders swapped" + (allOk ? "" : "; some not available on this phone, effects off"));
        }
    }
}
