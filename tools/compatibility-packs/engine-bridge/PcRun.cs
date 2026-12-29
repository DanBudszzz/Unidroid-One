using System;
using System.Globalization;
using System.IO;
using System.Linq;
using System.Text;
using UnityEngine;
using UnityEngine.SceneManagement;

namespace Unidroid.Compat.EngineBridge
{
    /// <summary>
    /// The engine's side of a run's log (player/RunLog.kt): every ten seconds a line with what only the engine knows, and one for
    /// each new scene. Which file, and since when, is in the app's "play.txt".
    /// </summary>
    static class PcRun
    {
        static string file; static long began; static readonly DateTime Epoch = new DateTime(1970, 1, 1, 0, 0, 0, DateTimeKind.Utc);
        internal static void Read(string[] options)
        {
            string Of(string name) => options.FirstOrDefault(x => x.StartsWith(name + "=", StringComparison.Ordinal))?.Substring(name.Length + 1);
            file = Of("run"); if (!long.TryParse(Of("began"), out began) || file == null || !File.Exists(file)) file = null;
        }
        internal static void Start()
        {
            if (file == null) return; var g = new GameObject("Unidroid Run") { hideFlags = HideFlags.HideAndDontSave }; UnityEngine.Object.DontDestroyOnLoad(g); g.AddComponent<Watch>();
        }
        static void Write(string text)
        {
            try { File.AppendAllText(file, Math.Max(0, (long)(DateTime.UtcNow - Epoch).TotalMilliseconds - began) / 1000 + "s " + text + "\n"); } catch (Exception) { file = null; }
        }

        sealed class Watch : MonoBehaviour
        {
            const float Each = 10; float next, listen, longest, loud; int errors; readonly float[] heard = new float[256]; bool silent; readonly StringBuilder line = new StringBuilder();
            void OnEnable() { Application.logMessageReceived += Count; SceneManager.sceneLoaded += Scene; next = Time.realtimeSinceStartup + Each; }
            void OnDisable() { Application.logMessageReceived -= Count; SceneManager.sceneLoaded -= Scene; }
            void Count(string what, string where, LogType kind) { if (kind == LogType.Exception || kind == LogType.Error || kind == LogType.Assert) errors++; }
            void Scene(Scene s, LoadSceneMode how) { if (file != null) Write("scene " + s.name + (how == LoadSceneMode.Additive ? " as well" : "")); }
            /// <summary>Android stops the engine while the game isn't on the screen; that break is no wait.</summary>
            void OnApplicationPause(bool on) { skip = true; }
            bool skip = true;

            void Update()
            {
                if (file == null) { enabled = false; return; }
                float now = Time.realtimeSinceStartup; if (skip) skip = false; else longest = Mathf.Max(longest, Time.unscaledDeltaTime);
                if (now >= listen && !silent)
                {
                    listen = now + .5f;
                    try { for (int c = 0; c < 2; c++) { AudioListener.GetOutputData(heard, c); foreach (float x in heard) if (x > loud) loud = x; else if (-x > loud) loud = -x; } } catch (Exception) { silent = true; }
                }
                if (now < next) return; next = now + Each;
                int all = 0, on = 0; foreach (var a in FindObjectsOfType<AudioSource>()) { all++; if (a.isPlaying) on++; }
                line.Clear().Append("in longest=").Append((int)(longest * 1000)).Append(" sound=").Append(loud.ToString("0.###", CultureInfo.InvariantCulture)).Append(" playing=").Append(on).Append(" sources=").Append(all)
                    .Append(" textures=").Append(Texture.currentTextureMemory >> 20).Append(" heap=").Append(GC.GetTotalMemory(false) >> 20).Append(" errors=").Append(errors);
                if (Time.timeScale != 1) line.Append(" time=").Append(Time.timeScale.ToString("0.##", CultureInfo.InvariantCulture));
                Write(line.ToString()); longest = loud = 0;
            }
        }
    }
}
