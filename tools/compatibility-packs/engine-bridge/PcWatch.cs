using System;
using System.IO;
using UnityEngine;

namespace Unidroid.Compat.EngineBridge
{
    /// <summary>
    /// The game's side of the app's watch over it (native/src/watch.cpp): from here on the engine writes down what it was doing
    /// when a game stops by itself, and each picture is counted, so that the app can tell a game that is busy from one that hangs.
    /// </summary>
    static unsafe class PcWatch
    {
        static int* beats;

        /// <summary>To be called on the engine's own thread, before the game's code is even looked at.</summary>
        internal static void Start(string folder)
        {
            PcHeard.Start(folder);
            var ways = Path.Combine(folder, "ways.txt"); if (File.Exists(ways)) { PcWays.Read(File.ReadAllLines(ways)); Debug.Log("[Unidroid] engine bridge: this game runs another way: " + string.Join("; ", File.ReadAllLines(ways))); }
            try { using (var app = new AndroidJavaClass("dev.unidroid.runtime.GameWatch")) beats = (int*)app.CallStatic<long>("start", folder); }
            catch (Exception e) { Debug.LogWarning("[Unidroid] engine bridge: nobody watches this game: " + e.Message); }
        }
        /// <summary>Three ways to notice a picture: a game may throw away objects it doesn't know, or never open a menu.</summary>
        internal static void Count()
        {
            if (beats == null) return;
            var host = new GameObject("Unidroid Watch") { hideFlags = HideFlags.HideAndDontSave }; UnityEngine.Object.DontDestroyOnLoad(host); host.AddComponent<Beat>();
            Application.onBeforeRender += One; Canvas.willRenderCanvases += One;
        }
        static void One() => ++*beats;
        sealed class Beat : MonoBehaviour { void Update() => One(); }
    }
}
