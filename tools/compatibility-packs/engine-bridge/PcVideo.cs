using System;
using System.Collections.Generic;
using System.Reflection;
using UnityEngine;
using UnityEngine.Video;

namespace Unidroid.Compat.EngineBridge
{
    /// <summary>
    /// Videos that can't be shown must not stop a game. Most games wait for the end of their intro (loopPointReached, or
    /// isPlaying turning false) and never look at errors, so a file the phone can't open would leave them on a black screen
    /// for good. Every video player is watched: one that fails, isn't ready in time or stands still counts as played to its
    /// end, at once. The game's calls to VideoPlayer come here; they are the engine's own as long as nothing is wrong.
    /// Some phones also hand out a picture or two less than a file says it has. The engine waits for them for good: a
    /// background that repeats would freeze after its first round, a scene would stay on the last picture. See End.
    /// </summary>
    public static class PcVideo
    {
        const float Ready = 6, Web = 15, Still = 5;   // seconds of a running game; a loading pause counts as one frame
        const float Last = 0.3f;                      // no new picture for that long close to the end is the end
        const float Handled = 0.7f;                   // for a game that deals with errors itself

        sealed class Seen
        {
            internal VideoPlayer player; internal string source, why; internal bool play, prepare, failed, wasReady, toldReady, ended, again, over; internal float waited, still, since; internal long frame = -1; internal int frames;
        }
        static readonly Dictionary<int, Seen> all = new Dictionary<int, Seen>();
        static readonly List<Seen> now = new List<Seen>();
        static readonly BindingFlags hidden = BindingFlags.NonPublic | BindingFlags.Static | BindingFlags.Instance;

        internal static void Start()
        {
            var host = new GameObject("Unidroid Videos") { hideFlags = HideFlags.HideAndDontSave };
            UnityEngine.Object.DontDestroyOnLoad(host); host.AddComponent<Watcher>();
        }
        sealed class Watcher : MonoBehaviour
        {
            int next;
            void Update()
            {
                if (Time.frameCount >= next) { next = Time.frameCount + 20; foreach (var p in FindObjectsOfType<VideoPlayer>()) Of(p); }
                if (all.Count == 0) return;
                now.Clear(); now.AddRange(all.Values);
                foreach (var s in now) if (s.player == null) { List<int> gone = null; foreach (var a in all) if (a.Value == s) (gone = gone ?? new List<int>()).Add(a.Key); foreach (var k in gone) all.Remove(k); } else Look(s);
            }
        }

        static string Source(VideoPlayer p) => p.source == VideoSource.Url ? p.url ?? "" : p.clip != null ? "clip " + p.clip.name + " " + p.clip.GetInstanceID() : "";

        static Seen Of(VideoPlayer p)
        {
            if (all.TryGetValue(p.GetInstanceID(), out var s))
            {
                if (s.failed && Source(p) is string other && other != s.source) { s.failed = s.toldReady = s.ended = s.wasReady = s.play = s.prepare = false; s.waited = s.still = 0; s.frame = -1; s.source = other; }
                return s;
            }
            all[p.GetInstanceID()] = s = new Seen { player = p, source = Source(p), play = p.playOnAwake && p.isActiveAndEnabled };
            p.errorReceived += (_, why) => { if (!s.failed) Fail(s, why, true); };
            return s;
        }

        static void Fail(Seen s, string why, bool reported)
        {
            var p = s.player; s.source = Source(p); s.why = why; s.failed = true; s.since = Time.unscaledTime; s.frames = 0;
            s.wasReady = p.isPrepared; if (!s.prepare) s.play = true;   // started from somewhere this class doesn't see
            Debug.LogWarning("[Unidroid] engine bridge: the video '" + (p.source == VideoSource.Url ? p.url : p.clip != null ? p.clip.name + "' (" + p.clip.originalPath + ")'" : "") + "' can't be shown (" + why + "); the game goes on as if it had ended");
            if (!reported) Tell("InvokeErrorReceivedCallback_Internal", p, why);
            if (p.targetTexture != null) { var old = RenderTexture.active; RenderTexture.active = p.targetTexture; GL.Clear(true, true, Color.black); RenderTexture.active = old; }
        }
        static void Tell(string what, VideoPlayer p, string why = null)
        {
            try { typeof(VideoPlayer).GetMethod(what, hidden).Invoke(null, why == null ? new object[] { p } : new object[] { p, why }); }
            catch (TargetInvocationException e) { Debug.LogException(e.InnerException); }   // the game's own mistake, as when Unity calls it
        }
        /// <summary>How many functions of the game wait for this event.</summary>
        static int Listeners(VideoPlayer p, string name) => (typeof(VideoPlayer).GetField(name, hidden | BindingFlags.Public)?.GetValue(p) as Delegate)?.GetInvocationList().Length ?? 0;

        static void Look(Seen s)
        {
            var p = s.player; float step = Mathf.Min(Time.unscaledDeltaTime, 0.1f);
            if (s.failed)
            {
                s.frames++;
                if (s.ended || s.frames < 2 || !p.gameObject.activeInHierarchy) return;
                if (!s.wasReady && !s.toldReady) { s.toldReady = true; Tell("InvokePrepareCompletedCallback_Internal", p); return; }
                if (!s.play) return;
                // one of the listeners is this class; if the game has one as well, it may be on its way already
                if (Listeners(p, "errorReceived") > 1 && Time.unscaledTime - s.since < Handled) return;
                s.ended = true; s.play = false;
                if (!s.wasReady) Tell("InvokeStartedCallback_Internal", p);
                Tell("InvokeLoopPointReachedCallback_Internal", p);
                return;
            }
            if (!p.isActiveAndEnabled) { s.waited = s.still = 0; return; }
            if (p.isPrepared)
            {
                s.waited = 0;
                if (!p.isPlaying || p.isPaused || p.playbackSpeed <= 0 || Time.timeScale <= 0 || p.frame != s.frame) { if (p.frame > s.frame && s.frame > 2) s.again = false; s.still = 0; s.frame = p.frame; }
                else if ((s.still += step) > Last && !s.again && AtEnd(p) || s.still > Still && !s.again && p.isLooping && p.frame > 2) End(s);
                else if (s.still > 1 && s.again) { s.again = false; s.still = 0; s.frame = -1; p.Stop(); p.Play(); }   // going back wasn't enough
                else if (s.still > Still) Fail(s, "no new picture for " + Still + " s", false);
            }
            else if (!s.play && !s.prepare) s.waited = 0;
            else if (Source(p).Length == 0) s.waited = 0;   // nothing chosen yet
            else if ((s.waited += step) > (p.source == VideoSource.Url && p.url.Contains("://") && !p.url.StartsWith("file") && !p.url.StartsWith("jar") ? Web : Ready)) Fail(s, "not ready after " + s.waited.ToString("0") + " s", false);
        }

        static bool AtEnd(VideoPlayer p) => p.frame > 2 && p.frameCount > 0 && (long)p.frameCount - p.frame <= Math.Max(4, p.frameRate * 0.25f);

        /// <summary>What the engine does at the end of a video, had it noticed.</summary>
        static void End(Seen s)
        {
            var p = s.player; s.still = 0;
            if (p.isLooping) { s.again = true; if (p.canSetTime) p.time = 0; else s.still = 1; }
            else { s.over = true; s.play = false; p.Pause(); }
            Tell("InvokeLoopPointReachedCallback_Internal", p);
        }

        public static void Prepare(VideoPlayer p) { var s = Of(p); s.prepare = true; if (!s.failed) p.Prepare(); else s.toldReady = s.wasReady = false; }
        public static void Play(VideoPlayer p)
        {
            var s = Of(p); s.play = true;
            if (!s.failed) { if (s.over) p.Stop(); s.over = false; p.Play(); return; }   // from the start again
            s.ended = false; s.frames = 0;
        }
        public static void Stop(VideoPlayer p) { var s = Of(p); s.play = s.prepare = s.over = false; s.waited = 0; p.Stop(); }
        public static void Pause(VideoPlayer p) { var s = Of(p); if (s.failed) s.play = false; p.Pause(); }

        // what a game that asks instead of listening gets to see: ready, playing for a moment, then at its end
        static bool Failed(VideoPlayer p, out Seen s) => all.TryGetValue(p.GetInstanceID(), out s) && s.failed;
        public static bool IsPrepared(VideoPlayer p) => Failed(p, out _) || p.isPrepared;
        public static bool IsPlaying(VideoPlayer p) => Failed(p, out var s) ? s.play && !s.ended : p.isPlaying;
        public static double Time_(VideoPlayer p) => Failed(p, out _) ? Length(p) : p.time;
        public static double Length(VideoPlayer p) => Failed(p, out _) ? p.clip != null && p.source == VideoSource.VideoClip ? p.clip.length : 0 : p.length;
        public static ulong FrameCount(VideoPlayer p) => Failed(p, out _) ? p.clip != null && p.source == VideoSource.VideoClip ? Math.Max(2, p.clip.frameCount) : 2 : p.frameCount;
        public static long Frame(VideoPlayer p) => Failed(p, out _) ? (long)FrameCount(p) - 1 : p.frame;

        internal static string StandIn(string name)
        {
            switch (name)
            {
                case "Prepare": case "Play": case "Stop": case "Pause": return "PcVideo." + name;
                case "get_isPrepared": return "PcVideo.IsPrepared";
                case "get_isPlaying": return "PcVideo.IsPlaying";
                case "get_time": return "PcVideo.Time_";
                case "get_length": return "PcVideo.Length";
                case "get_frame": return "PcVideo.Frame";
                case "get_frameCount": return "PcVideo.FrameCount";
                default: return null;
            }
        }
    }
}
