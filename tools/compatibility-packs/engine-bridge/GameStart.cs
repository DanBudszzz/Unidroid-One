using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Reflection;
using UnityEngine;
using UnityEngine.Rendering;

namespace Unidroid.Compat.EngineBridge
{
    /// <summary>What Unity sets up from a game's settings between loading its code and running it.</summary>
    static class GameStart
    {
        const BindingFlags Hidden = BindingFlags.NonPublic | BindingFlags.Static;

        internal static Assembly Generated;

        /// <summary>The loader runs the start-up methods of every assembly on its list: on it before the game's, ours runs first.</summary>
        public static void Register() => ((List<Assembly>)typeof(UnidroidGameLoader).GetField("game", Hidden).GetValue(null)).Add(typeof(GameStart).Assembly);

        /// <summary>The game's code is there, none of it has run: what Unity would have set up by itself by now.</summary>
        [RuntimeInitializeOnLoadMethod(RuntimeInitializeLoadType.SubsystemRegistration)]
        static void BeforeGame()
        {
            // The engine still has a rule from the time when every game had a runner of its own and its Assembly-CSharp another
            // name there: it writes that name into every button that hands over one of the game's own objects. Here the game's
            // code keeps its name, and such a button would call nothing (the words of a poem in DDLC could not be chosen).
            UnidroidSettings.EventFix = false;
            try { Links(); } catch (Exception e) { Debug.LogWarning("[Unidroid] engine bridge: the game's bundles are only known by one path: " + e); }
            try { Picture(); } catch (Exception e) { Debug.LogWarning("[Unidroid] engine bridge: the picture keeps the phone's size: " + e); }
            UnidroidEnv.EnsureBundles();
            string pipeline = null;
            if (!PcWays.Off("pipeline")) try { pipeline = StartPipeline(); } catch (Exception e) { Debug.LogError("[Unidroid] engine bridge: the game's render pipeline can't start: " + e); }
            try { KeepShaders(Path.Combine(UnidroidEnv.M.bundles, "shaders.txt"), pipeline != null); } catch (Exception e) { Debug.LogWarning("[Unidroid] engine bridge: the game's shaders get stand-ins: " + e.Message); }
            try { NewAwaitable.Start(Generated); } catch (Exception e) { Debug.LogWarning("[Unidroid] engine bridge: Awaitable won't work: " + e); }
            try { NewElements.Start(((List<Assembly>)typeof(UnidroidGameLoader).GetField("game", Hidden).GetValue(null)).Append(Generated)); } catch (Exception e) { Debug.LogWarning("[Unidroid] engine bridge: the game's own menu elements won't work: " + e); }
            try { PcVideo.Start(); } catch (Exception e) { Debug.LogWarning("[Unidroid] engine bridge: videos aren't watched: " + e); }
            UnityEngine.SceneManagement.SceneManager.sceneLoaded += (_, __) => { try { Ground(); } catch (Exception e) { Debug.LogWarning("[Unidroid] engine bridge: landscapes keep their colour: " + e.Message); } };
            UnityEngine.SceneManagement.SceneManager.sceneLoaded += (_, __) => { try { Fingers(); } catch (Exception e) { Debug.LogWarning("[Unidroid] engine bridge: menus without their own input: " + e.Message); } };
            UnityEngine.SceneManagement.SceneManager.sceneLoaded += (_, __) => { try { PcHeard.Menus(UnityEngine.Object.FindObjectsOfType<UnityEngine.EventSystems.BaseInputModule>(true)); } catch (Exception e) { Debug.LogWarning("[Unidroid] engine bridge: the keys of the game's menus aren't known: " + e.Message); } };
            FirstWords.Start();
            PcMonitor.Start();
            PcWatch.Count();
            try { PcRead.Start(); } catch (Exception e) { Debug.LogWarning("[Unidroid] engine bridge: no help with reading: " + e); }
            try { PcRun.Start(); } catch (Exception e) { Debug.LogWarning("[Unidroid] engine bridge: no log of the run: " + e.Message); }
            try { PcLow.Start(); } catch (Exception e) { Debug.LogWarning("[Unidroid] engine bridge: nothing is noticed: " + e); }
            // loading ahead makes scenes open faster and takes memory a small phone doesn't have
            if (!PcWays.Off("preload") && !PcLow.IsOn) PcResources.Preload();
        }

        /// <summary>
        /// The bundles made fit for the phone are listed by the real path of the game's own. A game whose folder was reached
        /// over a link asks with the path it was started from, and would get the PC's, which Unity refuses here.
        /// </summary>
        static void Links()
        {
            const string part = "/StreamingAssets/AssetBundles/"; if (string.IsNullOrEmpty(UnidroidEnv.M.gameData)) return;
            var known = (Dictionary<string, string>)typeof(UnidroidFiles).GetMethod("Mappings", Hidden).Invoke(null, null); string own = Path.GetFullPath(UnidroidEnv.M.gameData).TrimEnd('/') + part;
            foreach (var k in known.Keys.ToList()) { int at = k.LastIndexOf(part, StringComparison.Ordinal); if (at > 0 && !k.StartsWith(own, StringComparison.Ordinal) && !known.ContainsKey(own + k.Substring(at + part.Length))) known[own + k.Substring(at + part.Length)] = known[k]; }
        }

        /// <summary>
        /// The picture has the size it has on a PC: menus placed in fixed numbers of pixels are where they belong then. The
        /// app shows it in the same shape; if it uses the whole screen instead, only the height is the PC's.
        /// </summary>
        static void Picture()
        {
            string folder = Path.GetDirectoryName(UnidroidEnv.FilePath), options = Path.Combine(folder, "play.txt");
            var chosen = File.Exists(options) ? File.ReadAllLines(options) : new string[0];
            PcKeys.Off = chosen.Contains("tapkeys=0"); UnidroidSettings.Overlay = chosen.Contains("overlay=1");
            PcLow.Read(chosen, folder); PcRead.Read(chosen, folder); PcRun.Read(chosen);
            var size = System.Text.RegularExpressions.Regex.Match(File.ReadAllText(UnidroidEnv.FilePath), "\"screen\"\\s*:\\s*\"(\\d+)x(\\d+)\"");
            int w = size.Success ? int.Parse(size.Groups[1].Value) : 1920, h = size.Success ? int.Parse(size.Groups[2].Value) : 1080;
            if (PcLow.Height > 0 && h > PcLow.Height) { w = Mathf.RoundToInt(w * (float)PcLow.Height / h / 2) * 2; h = PcLow.Height; }   // low-end mode: the same picture in fewer pixels
            float phone = (float)Screen.width / Screen.height, pc = (float)w / h;
            if (phone > pc * 1.02f) w = Mathf.RoundToInt(h * phone); else if (phone < pc / 1.02f) h = Mathf.RoundToInt(w / phone);
            Debug.Log("[Unidroid] engine bridge: picture " + w + "x" + h + " on " + Screen.width + "x" + Screen.height);
            // The app starts the engine in the right size. In the separate engine app it changes here; menus of the newer kind
            // (UI Toolkit) aren't drawn any more after that, so those games keep the phone's.
            if ((w != Screen.width || h != Screen.height) && !File.Exists(Path.Combine(UnidroidEnv.M.bundles, "elements.txt"))) Screen.SetResolution(w, h, true);
        }

        /// <summary>Also before any of the game's own functions of this kind.</summary>
        [RuntimeInitializeOnLoadMethod(RuntimeInitializeLoadType.BeforeSceneLoad)]
        static void BeforeScene()
        {
            var code = AppDomain.CurrentDomain.GetAssemblies();
            if (!code.Any(a => a.GetName().Name == "Unity.InputSystem")) return;
            try
            {
                Assembly.Load(Convert.FromBase64String(PcInputDll.Text)).GetType("Unidroid.Compat.PcInput").GetMethod("Start").Invoke(null, new object[] { code.Any(a => a.GetType(PcCalls.ReadsTouch) != null) && !code.Any(a => a.GetType(PcCalls.ReadsMouse) != null), Array.ConvertAll(PcInputKeys.Codes, k => (int)k), new Func<int>(PcKeys.Held), new Action<string>(PcHeard.Path) });
            }
            catch (Exception e) { Debug.LogWarning("[Unidroid] engine bridge: no mouse for the game's Input System: " + e); }
        }

        /// <summary>
        /// Nothing can be tapped without an input module next to the EventSystem. When the game's own can't be loaded, because
        /// it belongs to an add-on for VR glasses or gamepads that only a PC has, Unity's standard one does its work.
        /// </summary>
        static void Fingers()
        {
            foreach (var system in UnityEngine.Object.FindObjectsOfType<UnityEngine.EventSystems.EventSystem>())
            {
                if (system.GetComponent<UnityEngine.EventSystems.BaseInputModule>() != null || !system.GetComponents<Component>().Any(c => c == null)) continue;
                system.gameObject.AddComponent<UnityEngine.EventSystems.StandaloneInputModule>();
                Debug.Log("[Unidroid] engine bridge: the input module of '" + system.name + "' can't be loaded; Unity's standard one takes its place");
            }
        }

        /// <summary>Until 2019.2 a landscape could say "Unity's own material" instead of having one; the engine paints it pink without.</summary>
        static void Ground()
        {
            Material own = null;
            foreach (var t in UnityEngine.Object.FindObjectsOfType<Terrain>(true))
            {
                if (t.materialTemplate != null) continue;
                if (own == null)
                {
                    var s = new[] { "Nature/Terrain/Standard", "Nature/Terrain/Diffuse", "Nature/Terrain/Specular", "Standard" }.Select(GameShaders.Known).FirstOrDefault(x => x != null);
                    if (s == null) return;
                    own = new Material(s) { name = "Default-Terrain" }; Debug.Log("[Unidroid] engine bridge: a landscape without a material gets " + s.name);
                }
                t.materialTemplate = own;
            }
        }

        /// <summary>Unity's newer renderers (URP) are part of the game and run once their settings asset is set.</summary>
        static string StartPipeline()
        {
            RenderPipelineAsset Find(string name)
            {
                foreach (var b in AssetBundle.GetAllLoadedAssetBundles()) if (b.Contains(name)) return b.LoadAsset<RenderPipelineAsset>(name);
                return null;
            }
            var general = Find("unidroid/pipeline"); var level = Find("unidroid/pipeline/" + QualitySettings.GetQualityLevel());
            if (general == null && level == null) return null;
            TellShaders(level != null ? level : general);
            Shader.SetGlobalColor("_RendererColor", Color.white);   // for everything that isn't a sprite but uses a sprite's shader
            GraphicsSettings.defaultRenderPipeline = general != null ? general : level;
            if (level != null) QualitySettings.renderPipeline = level;
            var used = GraphicsSettings.currentRenderPipeline;
            Debug.Log("[Unidroid] engine bridge: render pipeline " + used.GetType().Name + " '" + used.name + "'");
            foreach (var b in AssetBundle.GetAllLoadedAssetBundles())
                if (b.Contains("unidroid/pipeline/settings") && b.LoadAsset<RenderPipelineGlobalSettings>("unidroid/pipeline/settings") is RenderPipelineGlobalSettings all) { NewSettings.Use(used, all); break; }
            if (Generated?.GetType("UnityEngine.Rendering.RendererList") != null) Rendering.Start();
            Application.logMessageReceived += Watch;
            return used.GetType().Name;
        }

        /// <summary>
        /// Shaders have a part for each renderer and use the one whose name is set, or a loud pink one. A renderer sets its name
        /// itself, except that Unity 6 does it, from the settings asset.
        /// </summary>
        static void TellShaders(RenderPipelineAsset first)
        {
            string Name(RenderPipelineAsset a) => a?.GetType().GetProperty("renderPipelineShaderTag", BindingFlags.Instance | BindingFlags.NonPublic | BindingFlags.Public)?.GetValue(a) as string;
            if (!(Name(first) is string name) || name.Length == 0) return;
            Shader.globalRenderPipeline = name;
            RenderPipelineManager.beginContextRendering += (_, __) => { if (Shader.globalRenderPipeline.Length == 0) Shader.globalRenderPipeline = Name(GraphicsSettings.currentRenderPipeline) ?? ""; };
        }

        /// <summary>The engine's own shaders by name, and those a pack brought for this game.</summary>
        internal static readonly Dictionary<string, Shader> Replacements = (Dictionary<string, Shader>)typeof(ShaderFixer).GetField("ours", Hidden).GetValue(null);
        static readonly List<string> pipelineOnly = new List<string>();
        static int failing, lastFailure = -1;

        /// <summary>A renderer that fails frame after frame shows nothing at all: then the engine's plain one takes over, with its own shaders.</summary>
        static void Watch(string text, string stack, LogType type)
        {
            if (type != LogType.Exception || Time.frameCount == lastFailure || stack == null || !stack.Contains("RenderPipelineManager.")) return;
            failing = Time.frameCount - lastFailure <= 2 ? failing + 1 : 1; lastFailure = Time.frameCount;
            if (failing < 60) return;
            Application.logMessageReceived -= Watch;
            Debug.LogWarning("[Unidroid] engine bridge: the game's render pipeline failed " + failing + " frames in a row and is switched off: " + text);
            QualitySettings.renderPipeline = null; GraphicsSettings.defaultRenderPipeline = null; Shader.globalRenderPipeline = "";
            var swaps = (Dictionary<string, Shader>)typeof(ShaderFixer).GetField("cache", Hidden).GetValue(null);
            foreach (var name in pipelineOnly) { swaps.Remove(name); GameShaders.Forget(name); }
        }

        /// <summary>
        /// The engine swaps every game shader for one of its own, by a list of names. A name with nothing behind it makes
        /// it keep the game's: that's for the ones that were translated. The engine's of the same name are left out too: they
        /// are of its own year (since 2023 the letters of TextMesh Pro carry their size elsewhere, and vanish with an older
        /// shader) and made for plain "gamma" colours only.
        /// </summary>
        static void KeepShaders(string list, bool pipeline)
        {
            var swaps = (Dictionary<string, Shader>)typeof(ShaderFixer).GetField("cache", Hidden).GetValue(null);
            // 3D text: this one is always the engine's own and works. With a sprite's shader in its place all text is black,
            // because the letters' picture has no colour, only transparency.
            swaps["GUI/Text Shader"] = null;
            if (!File.Exists(list) || PcWays.Off("shaders")) return;
            int n = 0; var linear = QualitySettings.activeColorSpace == ColorSpace.Linear;
            foreach (var line in File.ReadAllLines(list))
            {
                var parts = line.Split('\t'); if (parts[0].Length == 0) continue;
                if (parts.Length > 1 && parts[1] == "=") { var own = Shader.Find(parts[0].Substring("Unidroid/".Length)); if (own != null) swaps[parts[0]] = own; continue; }
                if (parts.Length > 1 && !pipeline || swaps.ContainsKey(parts[0])) continue;       // draws nothing without its renderer; or a patch names a better one
                if (PcLow.Plain.Contains(parts[0])) continue;                                   // it came out pink on this phone
                swaps[parts[0]] = null; GameShaders.Add(parts[0]); n++;
                if (parts.Length > 1) pipelineOnly.Add(parts[0]);
            }
            Debug.Log("[Unidroid] engine bridge: " + n + " of the game's own shaders are used" + (linear ? "; linear colours" : ""));
        }
    }

    /// <summary>Where an error in one of the game's start-up functions goes: into the log, as with Unity itself.</summary>
    public static class GameErrors { public static void Failed(Exception e) => Debug.LogException(e); }

    /// <summary>
    /// Shader.Find for the game's code. On a PC every shader of the game answers to its name; the engine only knows
    /// those that something already loaded, so the others are loaded when they're asked for.
    /// </summary>
    public static class GameShaders
    {
        static readonly Dictionary<string, Shader> known = new Dictionary<string, Shader>();
        internal static void Add(string name) => known[name] = null;
        /// <summary>One of the game's own that runs here, or null.</summary>
        internal static Shader Known(string name) => known.ContainsKey(name) ? Find(name) : null;
        internal static void Forget(string name) => known.Remove(name);

        public static Shader Find(string name)
        {
            if (name == null || !known.TryGetValue(name, out var s)) return UnidroidMaterials.Find(name);
            if (s != null) return s;
            var entry = "unidroid/shader/" + name.ToLowerInvariant();
            foreach (var b in AssetBundle.GetAllLoadedAssetBundles()) if (b.Contains(entry) && (s = b.LoadAsset<Shader>(entry)) != null) break;
            Debug.Log("[Unidroid] engine bridge: the game asks for its shader '" + name + "': " + (s != null ? "loaded" : "not there"));
            if (s == null) s = Shader.Find(name);                     // it may come with a bundle the game opens itself, now or later
            return s != null ? known[name] = s : UnidroidMaterials.Find(name);
        }
    }

    /// <summary>
    /// On a PC Unity tells every object of the first scene, right after it is there, that the game runs and that its window is
    /// in front. Here both happened while the engine was still empty, long before the game was loaded, and a game that waits for
    /// it (one kind of visual novel reads the mouse only once it is "in front") waits for ever. So it is said again, once.
    /// </summary>
    sealed class FirstWords : MonoBehaviour
    {
        internal static void Start()
        {
            UnityEngine.Events.UnityAction<UnityEngine.SceneManagement.Scene, UnityEngine.SceneManagement.LoadSceneMode> first = null;
            first = (scene, mode) =>
            {
                UnityEngine.SceneManagement.SceneManager.sceneLoaded -= first;
                var g = new GameObject("Unidroid first words") { hideFlags = HideFlags.HideAndDontSave }; DontDestroyOnLoad(g); g.AddComponent<FirstWords>();
            };
            UnityEngine.SceneManagement.SceneManager.sceneLoaded += first;
        }
        int frames;
        void Update()
        {
            if (++frames < 2) return;   // after the Start of everything in the scene
            enabled = false; bool front = Application.isFocused; var told = new HashSet<GameObject> { gameObject };
            foreach (var b in FindObjectsOfType<MonoBehaviour>())
            {
                if (b == null || !told.Add(b.gameObject)) continue;
                b.gameObject.SendMessage("OnApplicationPause", false, SendMessageOptions.DontRequireReceiver);
                if (b != null && front) b.gameObject.SendMessage("OnApplicationFocus", true, SendMessageOptions.DontRequireReceiver);
            }
            Destroy(gameObject);
        }
    }
}
