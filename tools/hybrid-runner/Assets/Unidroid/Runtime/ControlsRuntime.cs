using System;
using System.Diagnostics;
using System.Globalization;
using System.Reflection;
using UnityEngine;
using Debug = UnityEngine.Debug;

namespace Unidroid.Controls
{
    public static class Runtime
    {
        static AndroidJavaClass bridge;
        static bool attempted, capped;
        static int originalLimit;
        static int appliedLimit, features = 1, reportedFeatures;
        static bool featureHostUnavailable;
        static long last, report;
        static readonly object[] noArgs = new object[0];
        static readonly State state = new State();
        static readonly FrameStats frames = new FrameStats();
        static readonly FrameMeter meter = new FrameMeter();
        static bool overlayChecked;
        static object overlay;
        static FieldInfo overlayFps;
        static void UpdateOverlay(long now)
        {
            if (!overlayChecked)
            {
                overlayChecked = true;
                try
                {
                    // Compatibility repair for the installed foundation: its
                    // corner label increments on every OnGUI event (often twice
                    // per frame). Keep that renderer, replace only its sampler.
                    var type = typeof(Unidroid.UnidroidEnv).Assembly.GetType("Unidroid.UnidroidBootstrapper", true);
                    var flags = BindingFlags.Instance | BindingFlags.NonPublic;
                    var fps = type.GetField("fps", flags); var at = type.GetField("fpsAt", flags);
                    if (fps == null || at == null || fps.FieldType != typeof(float) || at.FieldType != typeof(float))
                        throw new InvalidOperationException("Unexpected foundation FPS counter layout");
                    var instances = Resources.FindObjectsOfTypeAll(type);
                    if (instances.Length != 1) throw new InvalidOperationException("Expected one foundation FPS overlay");
                    overlay = instances[0]; overlayFps = fps;
                    // Disable the old GUI-event sampling clock for this process.
                    // A full restart/pack rollback restores its original state.
                    at.SetValue(overlay, float.PositiveInfinity); fps.SetValue(overlay, 0f);
                    Debug.Log("[Unidroid frames] corrected corner counter: once per Unity frame, elapsed time includes loading stalls");
                }
                catch (Exception error) { overlay = null; Debug.LogWarning("[Unidroid frames] counter repair unavailable: " + error.Message); }
            }
            if (meter.Step(Time.frameCount, now * 1000.0 / Stopwatch.Frequency) && overlay != null)
                overlayFps.SetValue(overlay, (float)meter.Fps);
        }
        static int polledFrame = -1;
        [UnityEngine.Scripting.Preserve]
        public static void Tick()
        {
            if (remoteTick != null) { remoteTick(); return; }
            if (polledFrame == Time.frameCount) return;
            polledFrame = Time.frameCount;
            long now = Stopwatch.GetTimestamp();
            if (!attempted)
            {
                attempted = true;
                try
                {
                    bridge = new AndroidJavaClass("dev.unidroid.controls.ControlBridge");

                    Debug.Log("[Unidroid input] controls mailbox connected; keyboard, pointer and wheel states read on the game thread");
                }
                catch (Exception error) { Debug.LogWarning("[Unidroid input] controls host unavailable: " + error.Message); }
            }
            if (bridge != null) try { state.Set(bridge.CallStatic<int[]>("poll", noArgs)); }
            catch (Exception error) { state.Clear(); bridge.Dispose(); bridge = null; Debug.LogWarning("[Unidroid input] mailbox disconnected: " + error.Message); }
            if (!Application.isFocused) { state.Clear(); last = report = 0; frames.Clear(); meter.Clear(); return; }
            ReportFeatures();
            if (state.FrameLimit != 0)
            {
                if (!capped) { originalLimit = Application.targetFrameRate; capped = true; }
                if (appliedLimit != state.FrameLimit) {
                    appliedLimit = state.FrameLimit;
                    Debug.Log("[Unidroid frames] optional " + appliedLimit + " FPS limit enabled; previous target=" + originalLimit);
                }
                if (Application.targetFrameRate != appliedLimit) Application.targetFrameRate = appliedLimit;
            }
            else if (capped) { Application.targetFrameRate = originalLimit; capped = false; appliedLimit = 0; Debug.Log("[Unidroid frames] restored target=" + originalLimit); }
            UpdateOverlay(now);
            if (last != 0) frames.Add((now - last) * 1000.0 / Stopwatch.Frequency);
            last = now;
            if (report == 0) report = now + Stopwatch.Frequency * 10;
            if (now < report || frames.Count == 0) return;
            Debug.Log("[Unidroid frames] update n=" + frames.Count + " avgMs=" + (frames.Total / frames.Count).ToString("F2", CultureInfo.InvariantCulture) +
                " peakMs=" + frames.Peak.ToString("F2", CultureInfo.InvariantCulture) + " over33=" + frames.Over33 +
                " over50=" + frames.Over50 + " over100=" + frames.Over100 + " target=" + Application.targetFrameRate +
                "; game Update intervals, not GPU presentation times");
            frames.Clear(); report = now + Stopwatch.Frequency * 10;
        }
        [UnityEngine.Scripting.Preserve]
        public static bool Key(bool original, int key) { Tick(); return remoteKey != null ? remoteKey(original, key) : original || state.Key(key); }
        [UnityEngine.Scripting.Preserve]
        public static bool Mouse(bool original, int button) { Tick(); return remoteMouse != null ? remoteMouse(original, button) : original || state.Mouse(button); }
        [UnityEngine.Scripting.Preserve]
        public static Vector2 Position(Vector2 original) { Tick(); return remotePosition != null ? remotePosition(original) : state.PointerActive
            ? new Vector2(state.X * Screen.width, (1f - state.Y) * Screen.height) : original; }
        [UnityEngine.Scripting.Preserve]
        public static Vector2 Scroll(Vector2 original) { Tick(); return remoteScroll != null ? remoteScroll(original) : state.Wheel == 0 ? original : new Vector2(0, state.Wheel * 120); }
        [UnityEngine.Scripting.Preserve]
        public static void Notice(string message) { if (remoteNotice != null) remoteNotice(message); else if (bridge != null) bridge.CallStatic("notice", new object[] { message }); }
        [UnityEngine.Scripting.Preserve]
        public static int RenderScale { get { Tick(); return remoteTick != null ? (remoteScale != null ? remoteScale() : 100) : state.RenderScale; } }
        [UnityEngine.Scripting.Preserve]
        public static bool CompactMemory { get { Tick(); return remoteTick != null ? remoteCompact != null && remoteCompact() : state.CompactMemory; } }
        [UnityEngine.Scripting.Preserve]
        public static void RegisterFeatures(int supported)
        {
            if (remoteTick != null) { if (remoteFeatures != null) remoteFeatures(supported); return; }
            features |= supported & 7;
        }
        static void ReportFeatures()
        {
            if (bridge == null || featureHostUnavailable || features == reportedFeatures) return;
            try { bridge.CallStatic("registerFeatures", new object[] { features }); reportedFeatures = features; }
            catch { featureHostUnavailable = true; } // Older hosts still receive the original input protocol.
        }
        // A retrofit pack defers to a newer foundation's service. Only that
        // owner polls the destructive mailbox, sets the target and samples time.
        static readonly Action remoteTick;
        static readonly Action<string> remoteNotice;
        static readonly Func<bool, int, bool> remoteKey, remoteMouse;
        static readonly Func<Vector2, Vector2> remotePosition, remoteScroll;
        static readonly Func<int> remoteScale;
        static readonly Func<bool> remoteCompact;
        static readonly Action<int> remoteFeatures;
        static Runtime()
        {
            var foundation = typeof(Unidroid.UnidroidEnv).Assembly.GetType(typeof(Runtime).FullName);
            if (foundation == null || foundation == typeof(Runtime)) return;
            remoteTick = (Action)Delegate.CreateDelegate(typeof(Action), foundation.GetMethod("Tick"));
            remoteNotice = (Action<string>)Delegate.CreateDelegate(typeof(Action<string>), foundation.GetMethod("Notice"));
            remoteKey = (Func<bool, int, bool>)Delegate.CreateDelegate(typeof(Func<bool, int, bool>), foundation.GetMethod("Key"));
            remoteMouse = (Func<bool, int, bool>)Delegate.CreateDelegate(typeof(Func<bool, int, bool>), foundation.GetMethod("Mouse"));
            remotePosition = (Func<Vector2, Vector2>)Delegate.CreateDelegate(typeof(Func<Vector2, Vector2>), foundation.GetMethod("Position"));
            remoteScroll = (Func<Vector2, Vector2>)Delegate.CreateDelegate(typeof(Func<Vector2, Vector2>), foundation.GetMethod("Scroll"));
            var scale = foundation.GetProperty("RenderScale");
            var compact = foundation.GetProperty("CompactMemory");
            var register = foundation.GetMethod("RegisterFeatures");
            if (scale != null) remoteScale = (Func<int>)Delegate.CreateDelegate(typeof(Func<int>), scale.GetGetMethod());
            if (compact != null) remoteCompact = (Func<bool>)Delegate.CreateDelegate(typeof(Func<bool>), compact.GetGetMethod());
            if (register != null) remoteFeatures = (Action<int>)Delegate.CreateDelegate(typeof(Action<int>), register);
        }
    }
}
