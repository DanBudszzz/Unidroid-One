using System;
using System.Collections.Generic;
using System.Linq;
using System.Runtime.CompilerServices;
using UnityEngine;
using Object = UnityEngine.Object;

namespace Unidroid.Compat.EngineBridge
{
    /// <summary>
    /// UnityEngine.Resources for the game's code, over the bundles Prepare made. One path can stand for several objects
    /// (a picture and the sprites cut from it) and for a folder of the same name, and a script is found on its prefab.
    /// </summary>
    public static class PcResources
    {
        static SortedDictionary<string, List<AssetBundle>> places;
        static readonly HashSet<string> missing = new HashSet<string>();

        static string Key(string path) => (path ?? "").Replace('\\', '/').Trim('/').ToLowerInvariant();

        static List<AssetBundle> Homes(string key)
        {
            if (places == null)
            {
                UnidroidEnv.EnsureBundles();
                var all = new SortedDictionary<string, List<AssetBundle>>(StringComparer.Ordinal);
                foreach (var b in AssetBundle.GetAllLoadedAssetBundles().Where(b => b.name == "resources" || b.name == "shared" || b.name.StartsWith("sharedassets")).OrderBy(b => b.name == "resources" ? 0 : 1))
                    foreach (var n in b.GetAllAssetNames())
                    {
                        if (n.StartsWith("unidroid/")) continue;
                        if (!all.TryGetValue(n, out var l)) all[n] = l = new List<AssetBundle>();
                        if (!l.Contains(b)) l.Add(b);
                    }
                places = all;
            }
            return places.TryGetValue(key, out var at) ? at : null;
        }

        static bool Script(Type t) => typeof(Component).IsAssignableFrom(t) && t != typeof(Component);

        public static Object Load(string path) => Load(path, typeof(Object));
        public static T Load<T>(string path) where T : Object => (T)Load(path, typeof(T));
        public static Object Load(string path, Type type)
        {
            var key = Key(path);
            foreach (var b in Homes(key) ?? new List<AssetBundle>())
            {
                if (Script(type)) { var g = b.LoadAsset<GameObject>(key); var c = g != null ? g.GetComponent(type) : null; if (c != null) return c; continue; }
                Object o; try { o = b.LoadAsset(key, type); }
                catch (Exception e) { Debug.LogError("[Unidroid] engine bridge: reading '" + path + "' broke off: " + e); throw; }   // games tend to swallow this, but nothing loads after it
                if (o != null) return o;
            }
            var own = Resources.Load(path, type);
            if (own == null && missing.Count < 100 && missing.Add(key + type.Name)) Debug.Log("[Unidroid] Resources.Load('" + path + "', " + type.Name + "): not there");
            return own;
        }

        public static Object[] LoadAll(string path) => LoadAll(path, typeof(Object));
        public static T[] LoadAll<T>(string path) where T : Object => LoadAll(path, typeof(T)).Cast<T>().ToArray();
        public static Object[] LoadAll(string path, Type type)
        {
            var key = Key(path); var found = new List<Object>(); var seen = new HashSet<int>();
            Homes(key);
            foreach (var p in places)
            {
                if (key.Length > 0 && p.Key != key && !p.Key.StartsWith(key + "/", StringComparison.Ordinal)) continue;
                foreach (var b in p.Value)
                    if (Script(type)) { var g = b.LoadAsset<GameObject>(p.Key); if (g != null) foreach (var c in g.GetComponents(type)) if (seen.Add(c.GetInstanceID())) found.Add(c); }
                    else foreach (var o in b.LoadAssetWithSubAssets(p.Key, type)) if (o != null && seen.Add(o.GetInstanceID())) found.Add(o);
            }
            if (found.Count == 0) found.AddRange(Resources.LoadAll(path ?? "", type));
            return found.ToArray();
        }

        public static ResourceRequest LoadAsync(string path) => LoadAsync(path, typeof(Object));
        public static ResourceRequest LoadAsync<T>(string path) where T : Object => LoadAsync(path, typeof(T));
        public static ResourceRequest LoadAsync(string path, Type type)
        {
            var key = Key(path); var b = Homes(key)?[0];
            if (b == null) return Resources.LoadAsync(path, type);
            var r = b.LoadAssetAsync(key, Script(type) ? typeof(GameObject) : type);
            if (Script(type)) Side.At<Type>(r, -1, out _) = type;
            return r;
        }
        /// <summary>What a request brought (ResourceRequest.asset).</summary>
        public static Object Asset(ResourceRequest r)
        {
            var o = r.asset;
            var type = Side.At<Type>(r, -1, out _); return type != null && o is GameObject g ? g.GetComponent(type) : o;
        }

        /// <summary>Since Unity 2022.2 the engine's own font is called LegacyRuntime.ttf, and a game that builds its texts in code asks for it by that name. It is the same font.</summary>
        static string BuiltIn(string path) => path == "LegacyRuntime.ttf" ? "Arial.ttf" : path;
        public static Object GetBuiltinResource(Type type, string path) => Resources.GetBuiltinResource(type, BuiltIn(path));
        public static T GetBuiltinResource<T>(string path) where T : Object => Resources.GetBuiltinResource<T>(BuiltIn(path));

        static readonly List<Object> kept = new List<Object>();
        /// <summary>
        /// Objects the game's settings name to be there before anything else ("Preloaded Assets"). Many games and add-ons
        /// keep their central objects this way and never load them by themselves.
        /// </summary>
        internal static void Preload()
        {
            UnidroidEnv.EnsureBundles();
            var names = AssetBundle.GetAllLoadedAssetBundles().SelectMany(b => b.GetAllAssetNames().Where(n => n.StartsWith("unidroid/preload/")).Select(n => (n, b))).OrderBy(x => int.Parse(x.n.Substring(17))).ToList();
            foreach (var (n, b) in names)
                try { var o = b.LoadAsset(n); if (o != null) kept.Add(o); }
                catch (Exception e) { Debug.LogException(e); }
            if (names.Count > 0) Debug.Log("[Unidroid] engine bridge: " + kept.Count + " of " + names.Count + " preloaded objects: " + string.Join(", ", kept.Take(12).Select(o => o.GetType().Name + " " + o.name)));
        }
    }
}
