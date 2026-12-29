using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Reflection;
using System.Text;
using System.Text.RegularExpressions;
using UnityEngine;
using UnityEngine.EventSystems;
using UnityEngine.UI;

namespace Unidroid.Compat.EngineBridge
{
    /// <summary>
    /// Help with reading. What the story says is written down line by line ("lines.txt" beside the game's prepared files), so that the
    /// app's menu can show it again, larger, and hand it to a dictionary. On request the story's text is drawn as large as its box allows.
    /// It also finds the game's own quick saving and loading, so that the menu can offer them.
    /// </summary>
    static unsafe class PcRead
    {
        internal static bool Larger; static string file; static readonly List<string> lines = new List<string>(); const int Most = 400;

        internal static void Read(string[] options, string folder)
        {
            Larger = options.Contains("larger=1"); file = Path.Combine(folder, "lines.txt");
            try { if (File.Exists(file)) { lines.AddRange(File.ReadAllLines(file)); if (lines.Count > Most) { lines.RemoveRange(0, lines.Count - Most / 2); File.WriteAllLines(file, lines); } } } catch (Exception e) { Debug.LogWarning("[Unidroid] engine bridge: earlier lines can't be read: " + e.Message); }
        }
        internal static void Say(string who, string what)
        {
            var l = who.Replace('\t', ' ').Replace("\n", " ").Trim() + "\t" + what.Trim().Replace("\\", "\\\\").Replace("\r", "").Replace("\n", "\\n");
            if (lines.Count > 0 && lines[lines.Count - 1] == l || file == null) return; lines.Add(l);
            try { File.AppendAllText(file, l + "\n"); } catch (Exception) { file = null; }
        }

        static readonly Regex tags = new Regex("<[^<>\n]{1,60}>"), ruby = new Regex("<(ruby|rt|r)=[^>]*>|</?(ruby|rt|r)>", RegexOptions.IgnoreCase);
        internal static string Plain(string s) => s == null ? "" : s.IndexOf('<') < 0 ? s : tags.Replace(ruby.Replace(s, ""), "");
        /// <summary>A sentence, or at least a few words. Two characters of Japanese or Chinese already say something.</summary>
        internal static bool Tells(string s) { int n = 0; foreach (var c in s) if (char.IsLetter(c)) n += c >= 0x2E80 ? 3 : 1; return n >= 9; }

        /// <summary>Unity's text or TextMeshPro's, which is part of the game and only known by name.</summary>
        internal sealed class Kind
        {
            readonly PropertyInfo text, size, height, auto; internal readonly bool Is;
            internal Kind(Type t)
            {
                for (var b = t; b != null; b = b.BaseType) if (b == typeof(Text) || b.FullName == "TMPro.TMP_Text") { Is = true; break; }
                if (!Is) return; PropertyInfo P(string n) { for (var b = t; b != null; b = b.BaseType) { var p = b.GetProperty(n, BindingFlags.Public | BindingFlags.Instance | BindingFlags.DeclaredOnly); if (p != null) return p; } return null; }
                text = P("text"); size = P("fontSize"); height = P("preferredHeight"); auto = P(typeof(Text).IsAssignableFrom(t) ? "resizeTextForBestFit" : "enableAutoSizing"); Is = text != null;
            }
            internal string Text(Graphic g) => g is Text t ? t.text : text.GetValue(g) as string;
            internal bool Fixed => size != null && height != null && auto != null;
            internal bool Auto(Graphic g) => (bool)auto.GetValue(g);
            internal float Size(Graphic g) => Convert.ToSingle(size.GetValue(g));
            internal void Size(Graphic g, float v) => size.SetValue(g, size.PropertyType == typeof(int) ? (object)Mathf.FloorToInt(v) : v);
            internal float Height(Graphic g) => (float)height.GetValue(g);
        }
        static readonly Dictionary<Type, Kind> kinds = new Dictionary<Type, Kind>();
        internal static Kind Of(Graphic g) { var t = g.GetType(); if (!kinds.TryGetValue(t, out var k)) kinds[t] = k = new Kind(t); return k; }

        internal static void Start() { var g = new GameObject("Unidroid Read") { hideFlags = HideFlags.HideAndDontSave }; UnityEngine.Object.DontDestroyOnLoad(g); g.AddComponent<Reader>(); }

        sealed class Seen { public string Last = ""; public int Changes; public float Own, Set; }

        sealed class Reader : MonoBehaviour
        {
            readonly Dictionary<Graphic, Seen> seen = new Dictionary<Graphic, Seen>(); float next; static readonly Regex names = new Regex("name|speaker|chara|actor|author|who", RegexOptions.IgnoreCase); int wish;

            void Update()
            {
                var b = PcLow.Board; float now = Time.realtimeSinceStartup;
                if (b != null && b[PcLow.Wish] != 0) { wish = b[PcLow.Wish]; b[PcLow.Wish] = 0; PcQuick.Do(wish == 2); }
                // a line is there when the picture has come to rest; some games have something that always blinks
                if (now < next && !(b != null && b[PcLow.Still] > 250 && now > next - 1.1f)) return; next = now + 1.8f; Look();
            }

            void Look()
            {
                var there = new List<KeyValuePair<Graphic, string>>(); int pages = 0;
                foreach (var g in FindObjectsOfType<Graphic>())
                {
                    var k = Of(g); if (!k.Is || !g.enabled || g.color.a < .1f || !Shown(g)) continue;
                    var s = Plain(k.Text(g)); if (s.Length == 0) continue; there.Add(new KeyValuePair<Graphic, string>(g, s)); if (Tells(s)) pages++;
                }
                if (seen.Count > 2000) foreach (var g in seen.Keys.Where(x => x == null).ToList()) seen.Remove(g);
                PcQuick.Look();
                // a menu, a list of saves or the game's own backlog has many texts at once: that is no story
                if (pages == 0 || pages > 6) return; var fresh = new List<KeyValuePair<Graphic, string>>();
                foreach (var x in there) { if (!seen.TryGetValue(x.Key, out var w)) seen[x.Key] = w = new Seen(); if (w.Last == x.Value) continue; w.Changes++; w.Last = x.Value; if (Tells(x.Value)) fresh.Add(x); }
                var line = fresh.OrderByDescending(x => x.Value.Length * Math.Min(3, seen[x.Key].Changes)).FirstOrDefault(); if (line.Key == null) return;
                var root = line.Key.transform; for (int i = 0; i < 3 && root.parent != null; i++) root = root.parent;
                var who = there.Where(x => x.Key != line.Key && x.Value.Length < 25 && names.IsMatch(x.Key.name + "/" + (x.Key.transform.parent != null ? x.Key.transform.parent.name : "")) && x.Key.transform.IsChildOf(root)).Select(x => x.Value).FirstOrDefault() ?? "";
                Say(who, line.Value); if (Larger && seen[line.Key].Changes > 1) Grow(line.Key, seen[line.Key]);
            }

            /// <summary>Not faded out, and its middle is on the screen.</summary>
            static bool Shown(Graphic g)
            {
                if (g.canvasRenderer != null && g.canvas != null && (g.canvasRenderer.GetInheritedAlpha() < .1f || g.canvasRenderer.cull || !g.canvas.enabled)) return false;
                var c = g.canvas == null ? null : g.canvas.rootCanvas; var r = g.rectTransform; var at = RectTransformUtility.WorldToScreenPoint(c == null || c.renderMode == RenderMode.ScreenSpaceOverlay ? (c == null ? Camera.main : null) : c.worldCamera, r.TransformPoint(r.rect.center));
                return at.x > 0 && at.y > 0 && at.x < Screen.width && at.y < Screen.height;
            }

            /// <summary>Up to a third larger, but never so large that the longest line so far leaves its box.</summary>
            static bool grown;
            static void Grow(Graphic g, Seen w)
            {
                var k = Of(g); if (!k.Fixed || k.Auto(g)) return; float now = k.Size(g), room = g.rectTransform.rect.height; if (room < 10 || now <= 0) return;
                if (w.Own == 0 || Mathf.Abs(now - w.Set) > .6f) { w.Own = now; w.Set = now; }   // the game chose this size itself
                float want = w.Set > w.Own ? w.Set : w.Own * 1.34f; if (w.Set == w.Own) k.Size(g, want);
                for (int i = 0; i < 6 && want > w.Own && k.Height(g) > room; i++) { want = Mathf.Max(w.Own, want * .94f); k.Size(g, want); }
                w.Set = k.Size(g); if (!grown) { grown = true; Debug.Log("[Unidroid] engine bridge: the story's text is drawn " + w.Set + " instead of " + w.Own); }
            }
        }
    }

    /// <summary>The game's own quick saving and loading: a button that is called so, a function without parameters that is, or Naninovel's.</summary>
    static unsafe class PcQuick
    {
        static readonly Regex[] words = { Make("save|セーブ"), Make("load|ロード") }; static Regex Make(string w) => new Regex("(^|[^a-z])(q|quick|クイック)[ _.-]*(" + w + ")", RegexOptions.IgnoreCase);
        static readonly Regex[] calls = { Call("Save"), Call("Load") }; static Regex Call(string w) => new Regex("^(On)?_?(Click|Tap|Push|Press|Exec|Do|Button)?_?(Fes_)?(Q|Quick)_?" + w + "(Async|Game|Button|Data|Start|Exec|Clicked)?$", RegexOptions.IgnoreCase);
        static readonly Dictionary<Type, MethodInfo[]> known = new Dictionary<Type, MethodInfo[]>(); static readonly Func<bool>[] ways = new Func<bool>[2]; static float next;

        /// <summary>What is possible right now goes to the app: 1 for saving, 2 for loading.</summary>
        internal static void Look()
        {
            float now = Time.realtimeSinceStartup; if (now < next) return; next = now + 6; var b = PcLow.Board; if (b == null) return;
            try { ways[0] = Find(0); ways[1] = Find(1); } catch (Exception e) { next = now + 600; Debug.LogWarning("[Unidroid] engine bridge: quick saving can't be looked for: " + e.Message); }
            int can = (ways[0] != null ? 1 : 0) | (ways[1] != null ? 2 : 0); if (can != b[PcLow.Can]) { b[PcLow.Can] = can; if (can != 0 && said != can) { said = can; Debug.Log("[Unidroid] engine bridge: the game can quick save and load itself: " + how[0] + "; " + how[1]); } }
        }
        static int said; static readonly string[] how = { "", "" };

        static Func<bool> Find(int what)
        {
            // what a finger could press
            foreach (var s in UnityEngine.Object.FindObjectsOfType<Selectable>())
            {
                if (!s.IsInteractable() || !s.isActiveAndEnabled || !(s is IPointerClickHandler)) continue;
                if (!words[what].IsMatch(s.name)) { var t = s.GetComponentsInChildren<Graphic>().Where(g => PcRead.Of(g).Is).Select(g => PcRead.Plain(PcRead.Of(g).Text(g))).FirstOrDefault(); if (t == null || t.Length > 16 || !words[what].IsMatch(t)) continue; }
                how[what] = "button " + s.name; return () => { if (s == null || !s.isActiveAndEnabled) return false; ExecuteEvents.Execute(s.gameObject, new PointerEventData(EventSystem.current), ExecuteEvents.pointerClickHandler); return true; };
            }
            var nani = Naninovel(what); if (nani != null) return nani;
            // what the game's own parts can do
            foreach (var m in UnityEngine.Object.FindObjectsOfType<MonoBehaviour>())
            {
                if (m == null || !m.isActiveAndEnabled) continue; var t = m.GetType(); if (!known.TryGetValue(t, out var f)) known[t] = f = Own(t); if (f == null || f[what] == null) continue; var call = f[what];
                how[what] = t.Name + "." + call.Name; return () => { if (m == null || !m.isActiveAndEnabled) return false; if (call.Invoke(m, null) is System.Collections.IEnumerator e) m.StartCoroutine(e); return true; };
            }
            how[what] = "no"; return null;
        }
        static MethodInfo[] Own(Type t)
        {
            var home = t.Assembly.GetName().Name; if (home.StartsWith("Unity", StringComparison.Ordinal) || home.StartsWith("Unidroid", StringComparison.Ordinal)) return null; var f = new MethodInfo[2];
            for (var b = t; b != null && b != typeof(MonoBehaviour); b = b.BaseType)
                foreach (var m in b.GetMethods(BindingFlags.Public | BindingFlags.NonPublic | BindingFlags.Instance | BindingFlags.DeclaredOnly))
                    if (!m.ContainsGenericParameters && m.GetParameters().Length == 0 && m.ReturnType != typeof(bool)) for (int i = 0; i < 2; i++) if (f[i] == null && calls[i].IsMatch(m.Name)) f[i] = m;
            return f[0] == null && f[1] == null ? null : f;
        }

        static Type engine, states; static bool looked; static object manager;
        static Func<bool> Naninovel(int what)
        {
            if (!looked) { looked = true; foreach (var a in AppDomain.CurrentDomain.GetAssemblies()) { if (a.GetName().Name.IndexOf("Naninovel", StringComparison.OrdinalIgnoreCase) < 0) continue; engine = engine ?? a.GetType("Naninovel.Engine"); states = states ?? a.GetType("Naninovel.IStateManager"); } }
            if (engine == null || states == null) return null;
            if (manager == null) { if (!(engine.GetProperty("Initialized", BindingFlags.Public | BindingFlags.Static)?.GetValue(null) is bool ready) || !ready) return null; var get = engine.GetMethods(BindingFlags.Public | BindingFlags.Static).FirstOrDefault(m => m.Name == "GetService" && m.IsGenericMethodDefinition && m.GetGenericArguments().Length == 1 && m.GetParameters().Length == 0); manager = get?.MakeGenericMethod(states).Invoke(null, null); if (manager == null) return null; }
            var call = manager.GetType().GetMethods(BindingFlags.Public | BindingFlags.Instance).FirstOrDefault(m => (m.Name == (what == 0 ? "QuickSaveAsync" : "QuickLoadAsync") || m.Name == (what == 0 ? "QuickSave" : "QuickLoad")) && m.GetParameters().Length == 0); if (call == null) return null;
            if (what == 1 && manager.GetType().GetProperty("QuickLoadAvailable")?.GetValue(manager) is bool can && !can) return null;
            how[what] = "Naninovel"; return () => { call.Invoke(manager, null); return true; };
        }

        internal static void Do(bool load)
        {
            bool done = false; try { done = ways[load ? 1 : 0]?.Invoke() ?? false; } catch (Exception e) { Debug.LogError("[Unidroid] engine bridge: quick " + (load ? "loading" : "saving") + ": " + (e.InnerException ?? e)); }
            Debug.Log("[Unidroid] engine bridge: quick " + (load ? "load: " : "save: ") + (done ? how[load ? 1 : 0] : "not possible here")); next = 0;
        }
    }
}
