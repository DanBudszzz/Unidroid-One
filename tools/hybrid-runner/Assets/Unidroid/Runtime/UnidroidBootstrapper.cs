using System;
using System.Collections;
using System.IO;
using System.Linq;
using UnityEngine;
using UnityEngine.SceneManagement;

namespace Unidroid
{
    /// <summary>
    /// Entry scene of the runner. The game's assemblies are compiled into this APK (patched at build
    /// time), so Unity already knows every script the game's data uses and runs the game's own
    /// [RuntimeInitializeOnLoadMethod]s. This only:
    /// 1. waits for file access (the game folder is on shared storage),
    /// 2. loads the bundles converted on the phone (runner.json, written by the Unidroid app),
    /// 3. starts the game's first scene in the "Empty" host scene.
    /// </summary>
    public class UnidroidBootstrapper : MonoBehaviour
    {
        static StreamWriter logFile;
        static string logDir;
        static readonly object logLock = new object();
        static readonly System.Diagnostics.Stopwatch clock = System.Diagnostics.Stopwatch.StartNew();

        /// <summary>Earliest hook: catch the log before any game code runs.</summary>
#if UNITY_2019_2_OR_NEWER
        [RuntimeInitializeOnLoadMethod(RuntimeInitializeLoadType.SubsystemRegistration)]
#else
        [RuntimeInitializeOnLoadMethod(RuntimeInitializeLoadType.BeforeSceneLoad)]   // earliest hook before 2019.2
#endif
        static void EarlyLog() => EnsureStarted();

        static bool started;
        /// <summary>
        /// Log, working folder, shader list and patches. Runs from the earliest hook, or sooner if game code
        /// gets to the runner first (before 2019.2 the game's own start-up hooks may run before ours).
        /// </summary>
        public static void EnsureStarted()
        {
            if (started) return;
            started = true;
            Application.logMessageReceivedThreaded -= OnLog;
            Application.logMessageReceivedThreaded += OnLog;
            OpenLog(UnidroidEnv.Ensure() ? Path.GetDirectoryName(UnidroidEnv.FilePath) : Application.persistentDataPath);
            // the game's relative paths ("ErrorLogs", "Save/...") are relative to its own folder on PC
            try
            {
                var data = UnidroidEnv.M?.gameData;
                var root = string.IsNullOrEmpty(data) ? null : Path.GetDirectoryName(data.TrimEnd('/'));
                if (root != null && Directory.Exists(root)) { Directory.SetCurrentDirectory(root); Debug.Log("[Unidroid] working folder: " + root); }
            }
            catch (Exception e) { Debug.LogWarning("[Unidroid] working folder: " + e.Message); }
            // before any game bundle loads: everything found now is the runner's own
            try { ShaderFixer.Init(); } catch (Exception e) { Debug.LogWarning("[Unidroid] shader list: " + e.Message); }
            // patches (patch.lua next to runner.json) register their hooks before any game code runs
            // (a version runner loads them once the game's code is loaded: the hooks come with it)
#if !UNIDROID_HYBRIDCLR
            try { UnidroidPatches.LoadAll(); } catch (Exception e) { Debug.LogError("[Unidroid] patches: " + e); }
#endif
        }

        /// <summary>Everything Unity logs goes to runner.log next to runner.json, which Unidroid's Log screen shows.</summary>
        static void OpenLog(string dir)
        {
            if (dir == logDir) return;
            try
            {
                lock (logLock)
                {
                    logFile?.Dispose();
                    Directory.CreateDirectory(dir);
                    UnidroidDiagnostics.Begin(dir);
                    logFile = new StreamWriter(Path.Combine(dir, "runner.log"), false) { AutoFlush = true };
                    logDir = dir;
                    logFile.WriteLine($"Unidroid runner — {DateTime.Now:yyyy-MM-dd HH:mm:ss}, Unity {Application.unityVersion}, {SystemInfo.deviceModel}, {SystemInfo.graphicsDeviceName} ({SystemInfo.graphicsDeviceVersion})");
                }
            }
            catch (Exception e) { Debug.LogWarning("[Unidroid] can't write runner.log: " + e.Message); }
        }

        static void OnLog(string msg, string stack, LogType type)
        {
            if (!UnidroidDiagnostics.Log(msg, stack, type)) return;
            lock (logLock)
            {
                if (logFile == null) return;
                logFile.WriteLine($"{clock.Elapsed.TotalSeconds,7:0.00}s [{type}] {msg}");
                if ((type == LogType.Exception || type == LogType.Error) && !string.IsNullOrEmpty(stack)) logFile.WriteLine(stack.TrimEnd());
            }
        }

        IEnumerator Start()
        {
            DontDestroyOnLoad(gameObject);
            // Reading the game folder needs file access (Android 11+: "All files access").
            while (!HasFileAccess())
            {
                Fail("Allow \"All files access\" for the Unidroid runner, then come back to this screen.");
                RequestFileAccess();
                yield return new WaitForSeconds(2f);
                while (!HasFileAccess() && !Application.isFocused) yield return new WaitForSeconds(0.5f);
                yield return new WaitForSeconds(1f);
                var e = GameObject.Find("UnidroidError"); if (e != null) Destroy(e);
            }
            if (!UnidroidEnv.Ensure()) { Fail($"runner.json not found ({UnidroidEnv.ManifestPath()})"); yield break; }
            OpenLog(Path.GetDirectoryName(UnidroidEnv.FilePath));   // shared folder: Unidroid can read it
            var m = UnidroidEnv.M;
            Debug.Log($"[Unidroid] runner.json: {m.scenes.Count} scenes, data {m.gameData}");
            UnidroidDiagnostics.Phase("manifest_ready");

#if UNIDROID_HYBRIDCLR
            // version runner: the game's code comes from its own Managed folder, before any of its data loads
            bool loaded = false;
            try { loaded = UnidroidGameLoader.Load(); } catch (Exception e) { Debug.LogError("[Unidroid] loading the game's code failed: " + e); }
            if (!loaded) { Fail("Couldn't load the game's code (see runner.log)"); yield break; }
            if (!UnidroidGameLoader.RunInitMethods(early: true))
            { Fail("Game startup initialization failed (see runner.log)"); yield break; }
            UnidroidDiagnostics.Phase("initializers_ready");
#endif
            LogGameAssemblies();
            UnidroidEnv.EnsureBundles();
            // Ours first: the scene is filled before any game handler sees it.
            SceneManager.sceneLoaded -= UnidroidScenes.OnSceneLoaded;
            SceneManager.sceneLoaded += UnidroidScenes.OnSceneLoaded;
            if (m.levels.Count == 0) { Fail("no converted scenes; prepare the game again in Unidroid"); yield break; }
            UnidroidDiagnostics.Phase("scene_loading");
            yield return UnidroidScenes.LoadSceneAsync(0);
            UnidroidDiagnostics.Phase("scene_started");
            Debug.Log($"[Unidroid] started scene 0 ({m.scenes.FirstOrDefault()})");
#if UNIDROID_HYBRIDCLR
            if (!UnidroidGameLoader.RunInitMethods(early: false))
            { Fail("Game scene initialization failed (see runner.log)"); yield break; }
#endif
        }

        /// <summary>Which of the game's assemblies made it into the build, with how many classes (stripping check).</summary>
        static void LogGameAssemblies()
        {
            try
            {
                var asms = AppDomain.CurrentDomain.GetAssemblies()
                    .Select(a => a.GetName().Name)
                    .Where(n => !n.StartsWith("System") && !n.StartsWith("UnityEngine.") && n != "mscorlib" && n != "UnityEngine" && !n.StartsWith("Mono."))
                    .OrderBy(n => n).ToArray();
                Debug.Log("[Unidroid] assemblies: " + string.Join(", ", AppDomain.CurrentDomain.GetAssemblies()
                    .Where(a => asms.Contains(a.GetName().Name)).Select(a => { int t; try { t = a.GetTypes().Length; } catch { t = -1; } return $"{a.GetName().Name} ({t})"; })));
                foreach (var probe in new[] { "UnityEngine.Rendering.PostProcessing.PostProcessVolume", "TMPro.TMP_FontAsset", "UnityEngine.UI.Image" })
                    Debug.Log($"[Unidroid] class {probe}: {(UnidroidEnv.FindType(probe) != null ? "present" : "MISSING")}");
            }
            catch (Exception e) { Debug.LogWarning("[Unidroid] assembly check: " + e.Message); }
        }

        // A small corner label: if it shows, the runner can draw and a black screen means the game drew nothing;
        // if even this is black, drawing itself fails. It also says which scene is up and how fast it runs.

        [UnityEngine.Scripting.Preserve] float fpsAt;
        float fps;
        GUIStyle overlayStyle;
        void OnGUI()
        {
            if (!UnidroidSettings.Overlay) return;
            if (overlayStyle == null) overlayStyle = new GUIStyle(GUI.skin.label) { fontSize = Mathf.Max(14, Screen.height / 45) };
            var sc = SceneManager.GetActiveScene();
            var label = $"Unidroid · {UnidroidScenes.get_name(ref sc)} · {fps:0} fps · {Camera.allCamerasCount} cameras";
            GUI.color = Color.black; GUI.Label(new Rect(11, Screen.height - overlayStyle.fontSize * 2 + 1, Screen.width, overlayStyle.fontSize * 2), label, overlayStyle);
            GUI.color = Color.green; GUI.Label(new Rect(10, Screen.height - overlayStyle.fontSize * 2, Screen.width, overlayStyle.fontSize * 2), label, overlayStyle);
        }

        int tapLogs;
        /// <summary>Each tap (first 40): what the UI raycast hits there, top first, and DDLC's input mode.</summary>
        void LogTap()
        {
            if (!UnidroidSettings.TapLog || tapLogs >= 40 || !Input.GetMouseButtonDown(0)) return;
            tapLogs++;
            try
            {
                var es = UnityEngine.EventSystems.EventSystem.current;
                var pos = (Vector2)Input.mousePosition;
                string hits = "no EventSystem";
                if (es != null)
                {
                    var data = new UnityEngine.EventSystems.PointerEventData(es) { position = pos };
                    var res = new System.Collections.Generic.List<UnityEngine.EventSystems.RaycastResult>();
                    es.RaycastAll(data, res);
                    hits = res.Count == 0 ? "nothing" : string.Join("; ", res.Take(6).Select(r =>
                        $"{NodePath(r.gameObject.transform)} [{r.module?.GetType().Name} {(r.module as Component)?.GetComponentInParent<Canvas>()?.rootCanvas.name}]"));
                    hits += $" | selected {(es.currentSelectedGameObject != null ? es.currentSelectedGameObject.name : "none")}, module {(es.currentInputModule != null ? es.currentInputModule.GetType().Name : "none")}";
                }
                string mode = "?";
                try
                {
                    var t = UnidroidEnv.FindType("RenpyInputManager");
                    var inst = t?.GetProperty("Instance")?.GetValue(null, null);
                    mode = (t?.GetProperty("CurrentInputModality")?.GetValue(inst, null) ?? "?").ToString();
                }
                catch { }
                Debug.Log($"[Unidroid] tap at {pos.x:0},{pos.y:0} (touches {Input.touchCount}, mouse present {Input.mousePresent}, input mode {mode}): {hits}");
            }
            catch (Exception e) { Debug.LogWarning("[Unidroid] tap log: " + e.Message); }
        }

        float nextFix, nextReport;
        int reports;
        void Update()
        {
            Controls.Runtime.Tick();
            LogTap();
            // once every 10 s: what is on screen (cameras, canvases, renderers), so a black screen can be explained from the log
            if (UnidroidSettings.Reports && Time.unscaledTime >= nextReport)
            {
                nextReport = Time.unscaledTime + 10f;
                try
                {
                    var cams = Camera.allCameras;
                    Debug.Log("[Unidroid] screen: " + cams.Length + " cameras [" + string.Join("; ", cams.Select(c =>
                        $"{c.name} depth {c.depth} mask {c.cullingMask:X} clear {c.clearFlags} target {(c.targetTexture != null ? c.targetTexture.name : "screen")}")) +
                        "], canvases " + FindObjectsOfType<Canvas>().Count(c => c.isActiveAndEnabled) +
                        ", renderers " + FindObjectsOfType<Renderer>().Count(r => r.isVisible) + " visible");
                    if (reports++ < 4)   // what the UI draws with: type, shader, texture (text that doesn't show is explained here)
                        Debug.Log("[Unidroid] graphics: " + string.Join("; ", FindObjectsOfType<UnityEngine.UI.Graphic>().Where(g => g.isActiveAndEnabled)
                            .GroupBy(g => { var m = g.materialForRendering; var t = g.mainTexture;
                                return $"{g.GetType().Name} {(m != null && m.shader != null ? m.shader.name + (ShaderFixer.IsOurs(m.shader) ? "" : " (game's)") : "no material")} {(t != null ? t.name + " " + t.width + "x" + t.height : "no texture")}"; })
                            .OrderByDescending(x => x.Count()).Take(12).Select(x => $"{x.Count()}x {x.Key}")));
                    LogTexts();
                    LogRenderers();
                }
                catch (Exception e) { Debug.LogWarning("[Unidroid] screen report: " + e.Message); }
            }
            // the game loads more bundles (with PC shaders) as it goes
            if (Time.unscaledTime < nextFix) return;
            nextFix = Time.unscaledTime + 0.5f;   // reloaded map bundles bring PC shaders back; fix them before they show
            try { ShaderFixer.FixAll(); } catch (Exception e) { Debug.LogWarning("[Unidroid] shader fix: " + e.Message); }
        }

        /// <summary>Each visible TMP text: what it says, font, size, colour, atlas, shader (why text doesn't show).</summary>
        static string lastRenderers; static int rendererLogs;
        /// <summary>Visible renderers by type, shader and material (a magenta object shows up here as a game shader).</summary>
        static void LogRenderers()
        {
            if (rendererLogs >= 12) return;
            var groups = FindObjectsOfType<Renderer>().Where(r => r.isVisible)
                .SelectMany(r => r.sharedMaterials.Select(m => (r, m)))
                .GroupBy(x => { var m = x.m; var sh = m != null ? m.shader : null;
                    return $"{x.r.GetType().Name} {(sh != null ? sh.name + (ShaderFixer.IsOurs(sh) ? "" : " (GAME's, supported " + sh.isSupported + ")") : "no shader")} mat '{(m != null ? m.name : "none")}'"; })
                .OrderByDescending(g => g.Count()).Take(15).Select(g => $"{g.Count()}x {g.Key}");
            var all = string.Join("; ", groups);
            if (all == lastRenderers) return;
            lastRenderers = all; rendererLogs++;
            Debug.Log("[Unidroid] renderers: " + all);
        }

        static string lastTexts; static int textLogs;
        static void LogTexts()
        {
            if (textLogs >= 12) return;
            var lines = new System.Collections.Generic.List<string>();
            foreach (var g in FindObjectsOfType<UnityEngine.UI.Graphic>())
            {
                if (!g.isActiveAndEnabled || !g.GetType().Name.StartsWith("TextMeshPro")) continue;
                var t = g.GetType();
                object P(string n) { try { return t.GetProperty(n)?.GetValue(g, null); } catch { return null; } }
                var text = (P("text") as string ?? "").Replace("\n", " ");
                if (text.Length > 30) text = text.Substring(0, 30) + "…";
                var font = P("font") as UnityEngine.Object;
                var m = g.materialForRendering; var tex = m != null && m.HasProperty("_MainTex") ? m.mainTexture : null;
                var rt = g.rectTransform; var c = g.color;
                lines.Add($"'{text}' font {(font != null ? font.name : "none")} size {P("fontSize")} colour {c.r:0.##},{c.g:0.##},{c.b:0.##},{c.a:0.##} alpha {(g.canvasRenderer != null ? g.canvasRenderer.GetInheritedAlpha() : -1):0.##} " +
                          $"rect {rt.rect.width:0}x{rt.rect.height:0} atlas {(tex != null ? tex.name + " " + tex.width + "x" + tex.height : "none")} shader {(m != null ? m.shader.name : "none")} at {NodePath(g.transform)}" +
                          $" | atlas {AtlasInfo(tex)} canvas {CanvasInfo(g)} cull {g.canvasRenderer.cull}" + (m != null ? $" | mat {m.name} outline {F(m, "_OutlineWidth")} {C(m, "_OutlineColor")} face {C(m, "_FaceColor")} dilate {F(m, "_FaceDilate")} persp {F(m, "_PerspectiveFilter")} sharp {F(m, "_Sharpness")} cullmode {F(m, "_CullMode")} scale {F(m, "_ScaleX")}/{F(m, "_ScaleY")} stencil {F(m, "_StencilComp")}/{F(m, "_Stencil")} ztest {F(m, "unity_GUIZTestMode")} queue {m.renderQueue} ratioA {F(m, "_ScaleRatioA")} grad {F(m, "_GradientScale")} underlay {C(m, "_UnderlayColor")} kw [{string.Join(",", m.shaderKeywords)}]" : ""));
                if (lines.Count >= 30) break;
            }
            var all = string.Join("\n  ", lines);
            if (all == lastTexts) return;   // only when what's on screen changed
            lastTexts = all; textLogs++;
            Debug.Log("[Unidroid] texts (" + lines.Count + "):\n  " + all);
        }

        static readonly System.Collections.Generic.Dictionary<int, string> atlasInfo = new System.Collections.Generic.Dictionary<int, string>();
        /// <summary>Format, and whether the texture holds any pixels at all (drawn small and read back).</summary>
        static string AtlasInfo(Texture t)
        {
            if (t == null) return "none";
            if (atlasInfo.TryGetValue(t.GetInstanceID(), out var s)) return s;
            var fmt = t is Texture2D t2 ? t2.format.ToString() + (SystemInfo.SupportsTextureFormat(t2.format) ? "" : " (unsupported here)") : t.GetType().Name;
            string px;
            try
            {
                var rt = RenderTexture.GetTemporary(64, 64, 0, RenderTextureFormat.ARGB32);
                Graphics.Blit(t, rt);
                var prev = RenderTexture.active; RenderTexture.active = rt;
                var rb = new Texture2D(64, 64, TextureFormat.RGBA32, false);
                rb.ReadPixels(new Rect(0, 0, 64, 64), 0, 0); rb.Apply();
                RenderTexture.active = prev; RenderTexture.ReleaseTemporary(rt);
                float ma = 0, mr = 0; foreach (var c in rb.GetPixels()) { ma = Mathf.Max(ma, c.a); mr = Mathf.Max(mr, c.r); }
                Destroy(rb);
                px = $"max a {ma:0.##} r {mr:0.##}";
            }
            catch (Exception e) { px = "read failed: " + e.Message; }
            return atlasInfo[t.GetInstanceID()] = $"{fmt} {px}";
        }

        static string CanvasInfo(UnityEngine.UI.Graphic g)
        {
            var c = g.canvas; if (c == null) return "none";
            var root = c.rootCanvas;
            var cam = root.worldCamera;
            return $"{root.name} {root.renderMode} order {root.sortingOrder} channels {root.additionalShaderChannels} camera {(cam != null ? cam.name + (cam.orthographic ? " ortho" : " persp") : "none")}";
        }

        static string F(Material m, string p) => m.HasProperty(p) ? m.GetFloat(p).ToString("0.###") : "-";
        static string C(Material m, string p) { if (!m.HasProperty(p)) return "-"; var c = m.GetColor(p); return $"{c.r:0.##},{c.g:0.##},{c.b:0.##},{c.a:0.##}"; }
        static string NodePath(Transform t) { var s = t.name; for (int i = 0; i < 3 && t.parent != null; i++) { t = t.parent; s = t.name + "/" + s; } return s; }

        // ---------- file access ----------

        static bool HasFileAccess()
        {
#if UNITY_ANDROID && !UNITY_EDITOR
            try
            {
                using (var v = new AndroidJavaClass("android.os.Build$VERSION"))
                {
                    if (v.GetStatic<int>("SDK_INT") >= 30)
                        using (var env = new AndroidJavaClass("android.os.Environment"))
                            return env.CallStatic<bool>("isExternalStorageManager");
                }
                return UnityEngine.Android.Permission.HasUserAuthorizedPermission(UnityEngine.Android.Permission.ExternalStorageRead);
            }
            catch (Exception e) { Debug.LogWarning("[Unidroid] file access check: " + e.Message); return true; }
#else
            return true;
#endif
        }

        static bool asked;
        static void RequestFileAccess()
        {
#if UNITY_ANDROID && !UNITY_EDITOR
            if (asked) return; asked = true;
            try
            {
                using (var v = new AndroidJavaClass("android.os.Build$VERSION"))
                {
                    if (v.GetStatic<int>("SDK_INT") < 30) { UnityEngine.Android.Permission.RequestUserPermission(UnityEngine.Android.Permission.ExternalStorageRead); return; }
                }
                using (var up = new AndroidJavaClass("com.unity3d.player.UnityPlayer"))
                using (var act = up.GetStatic<AndroidJavaObject>("currentActivity"))
                using (var uriClass = new AndroidJavaClass("android.net.Uri"))
                using (var uri = uriClass.CallStatic<AndroidJavaObject>("parse", "package:" + Application.identifier))
                using (var intent = new AndroidJavaObject("android.content.Intent", "android.settings.MANAGE_APP_ALL_FILES_ACCESS_PERMISSION", uri))
                    act.Call("startActivity", intent);
            }
            catch (Exception e) { Debug.LogError("[Unidroid] can't open the file access setting: " + e.Message); }
#endif
        }

        void OnApplicationPause(bool paused) { if (paused) UnidroidDiagnostics.FlushCounts(); }
        void OnApplicationQuit() { UnidroidDiagnostics.FlushCounts(); }

        void Fail(string msg)
        {
            UnidroidDiagnostics.Phase("failed", msg);
            Debug.LogError("[Unidroid] " + msg);
            var go = new GameObject("UnidroidError");
            go.AddComponent<ErrorView>().message = msg;
        }

        class ErrorView : MonoBehaviour
        {
            public string message;
            void OnGUI() { GUI.Label(new Rect(20, 20, Screen.width - 40, Screen.height - 40), "Unidroid runner:\n" + message); }
        }
    }
}
