using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using UnityEngine;
using UnityEngine.UI;

namespace Unidroid.Compat.EngineBridge
{
    /// <summary>
    /// The game's side of low-end mode and of noticing trouble. The app's native part (native/src/pictures.cpp) looks at a tiny
    /// copy of the screen a few times a second and writes down what it sees; here something is done about it.
    ///   Rest: while nothing on the screen moves and nobody touches it, only a few pictures a second are drawn.
    ///   Tidy: what the game no longer uses is thrown away in a quiet moment instead of in the middle of a scene.
    ///   Heal: pink means that the phone refused one of the game's effects. Each effect in use is swapped for a plain one until
    ///   the pink is gone; that one stays swapped, now and at the next start.
    /// What was noticed goes into "noticed.txt" beside the game's prepared files, for the app and for a report.
    /// </summary>
    static unsafe class PcLow
    {
        // the numbers in the order of "Board" in pictures.cpp
        internal const int Still = 3, Pink = 6, Looks = 10, Wish = 13, Can = 14;
        static int* board; internal static int* Board => board; static string notes; static int level; static bool rest; static readonly HashSet<string> said = new HashSet<string>();
        internal static readonly HashSet<string> Plain = new HashSet<string>();

        /// <summary>Low-end mode's level (0 off, 1 on, 2 for very little memory) and the height it draws in (0: the PC's) instead of the PC's, out of the app's "play.txt".</summary>
        internal static int Height, Full;
        internal static void Read(string[] options, string folder)
        {
            int Number(string name) { var l = options.FirstOrDefault(x => x.StartsWith(name + "=", StringComparison.Ordinal)); return l != null && int.TryParse(l.Substring(name.Length + 1), out var n) ? n : 0; }
            level = Number("low"); Height = Number("height"); Full = Number("full"); rest = Number("rest") == 1; notes = Path.Combine(folder, "noticed.txt");
            if (File.Exists(notes)) foreach (var l in File.ReadAllLines(notes)) { said.Add(l); if (l.StartsWith("plain=", StringComparison.Ordinal)) Plain.Add(l.Substring(6)); }
        }
        internal static bool IsOn => level > 0;

        internal static void Start()
        {
            try { using (var eye = new AndroidJavaClass("dev.unidroid.runtime.GamePictures")) board = (int*)eye.CallStatic<long>("board"); }
            catch (Exception e) { Debug.LogWarning("[Unidroid] engine bridge: nobody looks at the picture: " + e.Message); }
            var g = new GameObject("Unidroid Low") { hideFlags = HideFlags.HideAndDontSave }; UnityEngine.Object.DontDestroyOnLoad(g); g.AddComponent<Low>();
            if (level > 0) { Simple(); UnityEngine.SceneManagement.SceneManager.sceneLoaded += (_, __) => Simple(); }
            Debug.Log("[Unidroid] engine bridge: low-end mode " + (level == 0 ? "off" : "level " + level) + ", rest " + (rest ? "on" : "off") + ", picture " + (board == null ? "not watched" : "watched"));
        }
        /// <summary>What a weak graphics chip pays most for and a reader notices least. After each scene, because games set these themselves.</summary>
        static void Simple()
        {
            QualitySettings.antiAliasing = 0; QualitySettings.anisotropicFiltering = AnisotropicFiltering.Disable; QualitySettings.softParticles = false; QualitySettings.shadowCascades = 1;
            if (QualitySettings.shadowResolution > ShadowResolution.Medium) QualitySettings.shadowResolution = ShadowResolution.Medium;
            QualitySettings.asyncUploadBufferSize = 4; QualitySettings.asyncUploadPersistentBuffer = false;
        }
        internal static void Note(string line) { if (notes == null || !said.Add(line)) return; try { File.AppendAllText(notes, line + "\n"); } catch (Exception) { } Debug.Log("[Unidroid] noticed: " + line); }

        sealed class Low : MonoBehaviour
        {
            float touched, tidied, pinkSince = -1; const int Pace = 15; bool resting; int pace, sync; long used; bool quiet; Healer healer;
            void OnEnable() => Application.logMessageReceived += Heard;
            void OnDisable() => Application.logMessageReceived -= Heard;

            /// <summary>The same error over and over is worth a line in a report.</summary>
            readonly Dictionary<string, int> errors = new Dictionary<string, int>();
            void Heard(string what, string where, LogType kind)
            {
                if (kind != LogType.Exception || errors.Count > 200) return; string at = where == null ? "" : where.Split('\n')[0].Trim(), key = what.Split('\n')[0] + " @ " + at;
                errors.TryGetValue(key, out int n); errors[key] = ++n; if (n == 50) Note("error=" + key);
            }

            void Update()
            {
                float now = Time.realtimeSinceStartup; if (Input.anyKey || Input.touchCount > 0 || Input.mouseScrollDelta != Vector2.zero || touched == 0) { touched = now; }
                if (board == null || board[Looks] == 0) return;
                bool still = board[Still] > 1500 && now - touched > 1f; Rest(still);
                if (still && !quiet && board[Still] > 3000 && now - touched > 3f) { quiet = true; if (level > 0) Tidy(now); } else if (!still) quiet = false;
                if (healer != null) { if (healer.Step(now, board[Pink], board[Looks])) healer = null; }
                else if (board[Pink] >= 15) { if (pinkSince < 0) pinkSince = now; else if (now - pinkSince > 2.5f) { pinkSince = now + 20; healer = new Healer(board[Pink]); } }
                else pinkSince = -1;
            }

            /// <summary>
            /// The whole game takes it slowly: 15 steps and pictures a second. (Only leaving out pictures, OnDemandRendering, is worse than
            /// nothing: the engine waits for pictures, not for steps, and those in between ran 300 times a second.) What the game sets
            /// itself meanwhile counts.
            /// </summary>
            void Rest(bool still)
            {
                if (!rest || still == resting) return; resting = still;
                if (still) { pace = Application.targetFrameRate; sync = QualitySettings.vSyncCount; QualitySettings.vSyncCount = 0; Application.targetFrameRate = Pace; }
                else { if (Application.targetFrameRate == Pace) Application.targetFrameRate = pace; if (QualitySettings.vSyncCount == 0) QualitySettings.vSyncCount = sync; }
            }

            /// <summary>Only if there is something to gain: the game has grown since the last time, or the phone is short of memory.</summary>
            void Tidy(float now)
            {
                if (now - tidied < 20) return; long uses = Memory("/proc/self/status", "VmRSS:"), free = Memory("/proc/meminfo", "MemAvailable:"), all = Memory("/proc/meminfo", "MemTotal:");
                if (uses - used < 96 << 10 && free * 6 > all) return;
                tidied = now; Resources.UnloadUnusedAssets(); used = Memory("/proc/self/status", "VmRSS:");
            }
            static long Memory(string file, string what)
            {
                try { foreach (var l in File.ReadAllLines(file)) if (l.StartsWith(what, StringComparison.Ordinal)) return long.Parse(new string(l.Where(char.IsDigit).ToArray())); } catch (Exception) { }
                return 0;
            }
        }

        /// <summary>Looks for the effect that comes out pink: one after the other gets a plain stand-in, and the picture tells which one it was.</summary>
        sealed class Healer
        {
            readonly List<Shader> left; readonly List<KeyValuePair<Material, Shader>> swapped = new List<KeyValuePair<Material, Shader>>(); Shader now; int before, look; readonly int first; float since;
            internal Healer(int pink) { first = before = pink; left = InUse(); Note("pink=" + pink / 10 + "% of the picture"); Debug.Log("[Unidroid] noticed: looking for the cause among " + left.Count + " effects"); }

            /// <summary>True when it is over.</summary>
            internal bool Step(float t, int pink, int looks)
            {
                if (now != null)
                {
                    if (looks < look + 4 && t - since < 1.5f) return false;       // the tiny copy arrives a moment later
                    if (pink * 3 <= before * 2)
                    {
                        Note("plain=" + now.name); Plain.Add(now.name); Swaps[now.name] = ShaderFixer.For(now.name); before = pink; swapped.Clear();
                        if (pink < 5) { Debug.Log("[Unidroid] noticed: the pink is gone"); return true; }
                    }
                    else { foreach (var s in swapped) if (s.Key != null) s.Key.shader = s.Value; swapped.Clear(); Swaps[now.name] = null; }
                    now = null;
                }
                while (left.Count > 0)
                {
                    now = left[0]; left.RemoveAt(0); Swaps.TryGetValue(now.name, out var kept); Swaps.Remove(now.name); var plain = ShaderFixer.For(now.name) ?? (now.name == "Hidden/InternalErrorShader" ? Shader.Find("Sprites/Default") : null);
                    if (plain == null || plain == now) { Swaps[now.name] = kept; now = null; continue; }
                    foreach (var m in Resources.FindObjectsOfTypeAll<Material>()) if (m.shader == now) { swapped.Add(new KeyValuePair<Material, Shader>(m, now)); int queue = m.renderQueue; m.shader = plain; m.renderQueue = queue; }
                    look = looks; since = t; return false;
                }
                if (before > first * 2 / 3) Note("pinkstays=" + before / 10 + "%");
                return true;
            }
            static Dictionary<string, Shader> Swaps => swaps ?? (swaps = (Dictionary<string, Shader>)typeof(ShaderFixer).GetField("cache", System.Reflection.BindingFlags.NonPublic | System.Reflection.BindingFlags.Static).GetValue(null));
            static Dictionary<string, Shader> swaps;

            /// <summary>What draws something right now, the most used first; those the engine itself calls broken before all others.</summary>
            static List<Shader> InUse()
            {
                var n = new Dictionary<Shader, int>(); void One(Material m) { if (m == null || m.shader == null || ShaderFixer.IsOurs(m.shader)) return; n.TryGetValue(m.shader, out int k); n[m.shader] = k + (m.shader.isSupported ? 1 : 100000); }
                foreach (var r in UnityEngine.Object.FindObjectsOfType<Renderer>()) if (r.isVisible) foreach (var m in r.sharedMaterials) One(m);
                foreach (var g in UnityEngine.Object.FindObjectsOfType<Graphic>()) if (g.isActiveAndEnabled) One(g.materialForRendering);
                return n.OrderByDescending(x => x.Value).Select(x => x.Key).Take(40).ToList();
            }
        }
    }
}
