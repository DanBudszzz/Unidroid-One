using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Reflection;
using UnityEditor;
using UnityEditor.SceneManagement;
using UnityEngine;
using UnityEngine.Rendering;

/// <summary>
/// Builds the Unidroid runner (arm64-v8a, IL2CPP) for one game, in the game's own Unity version.
///
/// The game's DLLs are in Assets/Game (copied there by the workflow, never committed), together with
/// the game's own builds of TextMeshPro/UI/Timeline/PostProcessing, so the player is built with exactly
/// the scripts the game's data was serialized with. That's what lets Unity load the game's
/// type-tree-less data files (converted to bundles on the phone): it checks every script against the
/// player's own. Before the build, the DLLs are patched in place (paths, scenes, Resources, Windows
/// P/Invokes; see AssemblyPatcher), then IL2CPP compiles them like any plugin.
///
/// Batch mode:
///   Unity -batchmode -quit -projectPath tools/hybrid-runner -buildTarget Android
///         -executeMethod UnidroidRunnerBuilder.Build
///         -gameManaged "/path/to/Game_Data/Managed"   (resolves references while patching)
///         -out build/unidroid-runner.apk
/// </summary>
public static class UnidroidRunnerBuilder
{
    const string BootScene = "Assets/Unidroid/Boot.unity";
    const string EmptyScene = "Assets/Unidroid/Empty.unity";   // host for the game's converted scenes
    const string GameDir = "Assets/Game";

    /// <summary>Entry point for -executeMethod.</summary>
    public static void Build()
    {
        var a = Environment.GetCommandLineArgs();
        string Arg(string name) { var i = Array.IndexOf(a, name); return i >= 0 && i + 1 < a.Length ? a[i + 1] : null; }
        Run(Arg("-gameManaged"), Arg("-out") ?? "build/unidroid-runner.apk");
    }

    static void Run(string gameManaged, string outApk)
    {
        var dlls = Directory.Exists(GameDir) ? Directory.GetFiles(GameDir, "*.dll") : new string[0];
        if (dlls.Length == 0) throw new Exception($"no game DLLs in {GameDir}");
        Debug.Log($"[Unidroid] game assemblies: {string.Join(", ", dlls.Select(Path.GetFileName))}");

        RemoveVersionRunnerFiles();
        EnsureBootScene();
        ConfigurePlayer();
        CopyGameTags("_tmp/globalgamemanagers");
        ImportTmpEssentials();
        AlwaysIncludeShaders("Sprites/Default", "UI/Default", "TextMeshPro/Distance Field", "TextMeshPro/Mobile/Distance Field", "TextMeshPro/Sprite", "Unlit/Transparent", "Unlit/Transparent Cutout", "Unlit/Texture");

        // before patching: the editor has the DLLs loaded as they are, which is what the hashes describe
        UnidroidScriptHashes.Write(GameDir);
        PatchGameAssemblies(dlls, gameManaged);
        WriteLinkXml(dlls);

        var report = BuildPipeline.BuildPlayer(new BuildPlayerOptions
        {
            scenes = new[] { BootScene, EmptyScene },
            locationPathName = outApk,
            target = BuildTarget.Android,
            options = BuildOptions.None,
        });
        Debug.Log($"[Unidroid] build {report.summary.result}: {outApk} ({report.summary.totalSize / (1024 * 1024)} MB)");
        if (Application.isBatchMode) EditorApplication.Exit(report.summary.result == UnityEditor.Build.Reporting.BuildResult.Succeeded ? 0 : 1);
    }

    /// <summary>A version runner build on the same machine leaves these behind (the project folder is kept between runs).</summary>
    static void RemoveVersionRunnerFiles()
    {
        foreach (var d in new[] { "Assets/Resources/unidroid-aot", "Assets/Unidroid/VersionLink" })
            if (Directory.Exists(d)) AssetDatabase.DeleteAsset(d);
        const string kind = "Assets/StreamingAssets/unidroid/runner-kind.txt";
        if (File.Exists(kind)) AssetDatabase.DeleteAsset(kind);
        PlayerSettings.SetScriptingDefineSymbolsForGroup(BuildTargetGroup.Android, "");
    }

    /// <summary>
    /// The game finds things by tag/layer name and sorts sprites by sorting layer ("Tag: Layer is not
    /// defined" otherwise). Those live in the game's TagManager (globalgamemanagers), which a build can't
    /// change later: copy them into this project's TagManager before building.
    /// </summary>
    static void CopyGameTags(string ggmPath)
    {
        if (!File.Exists(ggmPath)) { Debug.LogWarning($"[Unidroid] {ggmPath} missing: the game's tags/layers aren't copied"); return; }
        try
        {
            var d = File.ReadAllBytes(ggmPath);
            int BE(int at) => (d[at] << 24) | (d[at + 1] << 16) | (d[at + 2] << 8) | d[at + 3];
            int format = BE(8); long dataOffset = (uint)BE(12);
            int p = 20;
            int I32() { int v = BitConverter.ToInt32(d, p); p += 4; return v; }
            string CStr() { int e = Array.IndexOf(d, (byte)0, p); var r = System.Text.Encoding.UTF8.GetString(d, p, e - p); p = e + 1; return r; }
            CStr(); I32(); bool tree = d[p++] != 0;
            var classes = new List<int>();
            int nt = I32();
            for (int i = 0; i < nt; i++)
            {
                int cid = I32(); p += 1 + 2; if (cid == 114) p += 16; p += 16;
                if (tree) { int n = I32(), sl = I32(); p += n * (format >= 19 ? 32 : 24) + sl; if (format >= 21) { int k = I32(); p += 4 * k; } }
                classes.Add(cid);
            }
            long start = -1;
            int no = I32();
            for (int i = 0; i < no; i++)
            {
                p = (p + 3) & ~3; p += 8; uint st = (uint)I32(); I32(); int ti = I32();
                if (classes[ti] == 78) start = dataOffset + st;
            }
            if (start < 0) { Debug.LogWarning("[Unidroid] no TagManager in " + ggmPath); return; }
            p = (int)start;
            string Str() { int n = I32(); var r = System.Text.Encoding.UTF8.GetString(d, p, n); p += n; p = (p + 3) & ~3; return r; }
            var tags = new List<string>(); for (int i = I32(); i > 0; i--) tags.Add(Str());
            var layers = new List<string>(); for (int i = I32(); i > 0; i--) layers.Add(Str());
            var sorting = new List<(string, uint)>(); for (int i = I32(); i > 0; i--) { var n = Str(); sorting.Add((n, (uint)I32())); }

            var tm = new SerializedObject(AssetDatabase.LoadAllAssetsAtPath("ProjectSettings/TagManager.asset")[0]);
            var tp = tm.FindProperty("tags"); tp.arraySize = tags.Count;
            for (int i = 0; i < tags.Count; i++) tp.GetArrayElementAtIndex(i).stringValue = tags[i];
            var lp = tm.FindProperty("layers");
            for (int i = 0; i < Math.Min(lp.arraySize, layers.Count); i++) if (i >= 8 || lp.GetArrayElementAtIndex(i).stringValue == "") lp.GetArrayElementAtIndex(i).stringValue = layers[i];
            var sp = tm.FindProperty("m_SortingLayers"); sp.arraySize = sorting.Count;
            for (int i = 0; i < sorting.Count; i++)
            {
                var e = sp.GetArrayElementAtIndex(i);
                e.FindPropertyRelative("name").stringValue = sorting[i].Item1;
                e.FindPropertyRelative("uniqueID").longValue = sorting[i].Item2;
                var locked = e.FindPropertyRelative("locked"); if (locked != null) locked.boolValue = false;
            }
            tm.ApplyModifiedProperties();
            AssetDatabase.SaveAssets();
            Debug.Log($"[Unidroid] game tags/layers copied: {tags.Count} tags, {layers.Count(l => l.Length > 0)} named layers, {sorting.Count} sorting layers");
        }
        catch (Exception e) { Debug.LogError("[Unidroid] copying the game's tags failed: " + e); }
    }

    /// <summary>
    /// Rewrites the DLLs on disk. The editor keeps the copies it already loaded (same types and
    /// fields, so serialization is unchanged); the player build takes the patched files.
    /// Patching twice changes nothing.
    /// </summary>
    static void PatchGameAssemblies(string[] dlls, string gameManaged)
    {
        var resolveDir = !string.IsNullOrEmpty(gameManaged) && Directory.Exists(gameManaged) ? gameManaged : GameDir;
        Unidroid.AssemblyPatcher.NextHookId = 0;
        Unidroid.AssemblyPatcher.HookMap.Clear();
        foreach (var f in dlls)
        {
            var rep = new Unidroid.AssemblyPatcher.Report();
            // patch hooks in the game's own code; Unity's packages (TMP, UI, Timeline, PostProcessing) stay as they are
            var name = Path.GetFileNameWithoutExtension(f);
            bool hooks = !name.StartsWith("Unity.") && !name.StartsWith("UnityEngine") && !name.StartsWith("Mono.") && !name.StartsWith("System");
            var bytes = Unidroid.AssemblyPatcher.Patch(File.ReadAllBytes(f), new string[0], rep, resolveDir, hooks);
            File.WriteAllBytes(f, bytes);
            Debug.Log($"[Unidroid] patched {Path.GetFileName(f)}: {rep.Redirected} calls redirected, {rep.Stubbed} native calls stubbed, {rep.Hooked} patch hooks {string.Join("; ", rep.Notes.Take(20))}");
        }
        // method list for patches (Resources: readable at run time from inside the APK)
        Directory.CreateDirectory("Assets/Resources");
        File.WriteAllText("Assets/Resources/unidroid-hooks.txt", string.Join("\n", Unidroid.AssemblyPatcher.HookMap));
        AssetDatabase.ImportAsset("Assets/Resources/unidroid-hooks.txt", ImportAssetOptions.ForceSynchronousImport);
        Debug.Log($"[Unidroid] patch hooks: {Unidroid.AssemblyPatcher.HookMap.Count} methods");
    }

    /// <summary>
    /// The game may reach anything by reflection, and its data uses classes nothing in the runner
    /// references: keep its assemblies whole. (Low stripping still strips "Unity.*" package DLLs, so
    /// without this PostProcessing/TMP classes vanish and their objects load as "missing script".)
    /// Written next to the DLLs and imported, so the linker is sure to see it.
    /// </summary>
    static void WriteLinkXml(string[] dlls)
    {
        if (Directory.Exists("Assets/Unidroid/Generated")) Directory.Delete("Assets/Unidroid/Generated", true);
        var path = Path.Combine(GameDir, "link.xml");
        var lines = dlls.Select(f => $"  <assembly fullname=\"{Path.GetFileNameWithoutExtension(f)}\" preserve=\"all\"/>")
            .Concat(new[] { "  <assembly fullname=\"MoonSharp.Interpreter\" preserve=\"all\"/>", "  <assembly fullname=\"Unidroid.Runtime\" preserve=\"all\"/>" })   // patch scripts (Lua) reach these by reflection
            // before 2019 UI is part of the editor, not a game DLL: keep it whole too
            .Concat(dlls.Any(f => Path.GetFileNameWithoutExtension(f) == "UnityEngine.UI") ? new string[0] : new[] { "  <assembly fullname=\"UnityEngine.UI\" preserve=\"all\"/>" });
        File.WriteAllText(path, "<linker>\n" + string.Join("\n", lines) + "\n</linker>\n");
        AssetDatabase.ImportAsset(path, ImportAssetOptions.ForceSynchronousImport);
        Debug.Log($"[Unidroid] {path}: {dlls.Length} assemblies preserved");
    }

    /// <summary>
    /// TextMeshPro's shaders live in "TMP Essential Resources.unitypackage" inside the TMP package
    /// (downloaded to _tmp by the workflow, since the game's own TMP DLL replaces the package).
    /// AssetDatabase.ImportPackage is deferred in batch mode, so unpack it directly (tar.gz) and import synchronously.
    /// </summary>
    internal static void ImportTmpEssentials()
    {
        if (Directory.Exists("Assets/TextMesh Pro/Shaders")) return;
        var pkg = new[] { "_tmp", "Library/PackageCache" }.Where(Directory.Exists)
            .SelectMany(d => Directory.GetFiles(d, "TMP Essential Resources.unitypackage", SearchOption.AllDirectories)).FirstOrDefault();
        if (pkg == null) { Debug.LogWarning("[Unidroid] TMP Essential Resources not found"); return; }
        var entries = new Dictionary<string, Dictionary<string, byte[]>>();   // guid -> {pathname, asset, asset.meta}
        using (var gz = new System.IO.Compression.GZipStream(File.OpenRead(pkg), System.IO.Compression.CompressionMode.Decompress))
        {
            var header = new byte[512];
            while (true)
            {
                int n = 0; while (n < 512) { int r = gz.Read(header, n, 512 - n); if (r <= 0) break; n += r; }
                if (n < 512 || header.All(b => b == 0)) break;
                var name = System.Text.Encoding.ASCII.GetString(header, 0, 100).TrimEnd('\0');
                var sizeOct = System.Text.Encoding.ASCII.GetString(header, 124, 12).Trim('\0', ' ');
                long size = string.IsNullOrEmpty(sizeOct) ? 0 : Convert.ToInt64(sizeOct, 8);
                var data = new byte[size];
                int read = 0; while (read < size) { int r = gz.Read(data, read, (int)size - read); if (r <= 0) break; read += r; }
                long pad = (512 - size % 512) % 512; var skip = new byte[pad]; int sk = 0; while (sk < pad) { int r = gz.Read(skip, sk, (int)pad - sk); if (r <= 0) break; sk += r; }
                var parts = name.TrimStart('.', '/').Split('/');
                if (parts.Length == 2 && size > 0)
                {
                    if (!entries.TryGetValue(parts[0], out var e)) entries[parts[0]] = e = new Dictionary<string, byte[]>();
                    e[parts[1]] = data;
                }
            }
        }
        int written = 0;
        foreach (var e in entries.Values)
        {
            if (!e.TryGetValue("pathname", out var pn) || !e.TryGetValue("asset", out var asset)) continue;
            var path = System.Text.Encoding.UTF8.GetString(pn).Split('\n')[0].Trim();
            // only the shaders: the rest (settings, fonts) points at the package's script GUIDs, and the
            // game brings its own TMP assets
            if (!path.Contains("/Shaders/")) continue;
            Directory.CreateDirectory(Path.GetDirectoryName(path));
            File.WriteAllBytes(path, asset);
            if (e.TryGetValue("asset.meta", out var meta)) File.WriteAllBytes(path + ".meta", meta);
            written++;
        }
        AssetDatabase.Refresh(ImportAssetOptions.ForceSynchronousImport);
        Debug.Log($"[Unidroid] TMP essentials: {written} files from {pkg}; shader {(Shader.Find("TextMeshPro/Distance Field") != null ? "found" : "still missing")}");
    }

    internal static void EnsureBootScene()
    {
        if (!File.Exists(EmptyScene))
        {
            var empty = EditorSceneManager.NewScene(NewSceneSetup.EmptyScene, NewSceneMode.Single);
            EditorSceneManager.SaveScene(empty, EmptyScene);
        }
        if (File.Exists(BootScene)) return;
        var scene = EditorSceneManager.NewScene(NewSceneSetup.EmptyScene, NewSceneMode.Single);
        var cam = new GameObject("Camera").AddComponent<Camera>();
        cam.clearFlags = CameraClearFlags.SolidColor; cam.backgroundColor = Color.black;
        new GameObject("UnidroidBootstrapper").AddComponent<Unidroid.UnidroidBootstrapper>();
        EditorSceneManager.SaveScene(scene, BootScene);
    }

    internal static void ConfigurePlayer(bool useFullFramework = false)
    {
        EditorUserBuildSettings.SwitchActiveBuildTarget(BuildTargetGroup.Android, BuildTarget.Android);
        PlayerSettings.SetScriptingBackend(BuildTargetGroup.Android, ScriptingImplementation.IL2CPP);
        // Version runners need the full BCL; select it directly so existing facade references
        // never recompile against a temporary .NET Standard profile that lacks Composition.
#if UNITY_2021_2_OR_NEWER
        PlayerSettings.SetApiCompatibilityLevel(BuildTargetGroup.Android,
            useFullFramework ? ApiCompatibilityLevel.NET_Unity_4_8 : ApiCompatibilityLevel.NET_Standard);
#else
        PlayerSettings.SetApiCompatibilityLevel(BuildTargetGroup.Android,
            useFullFramework ? ApiCompatibilityLevel.NET_4_6 : ApiCompatibilityLevel.NET_Standard_2_0);
#endif
        // arm64 only: this runner exists for 64-bit-only phones (32-bit phones use the Mono runtimes),
        // and every extra ABI repeats the whole IL2CPP compile.
        PlayerSettings.Android.targetArchitectures = AndroidArchitecture.ARM64;
        PlayerSettings.SetManagedStrippingLevel(BuildTargetGroup.Android, ManagedStrippingLevel.Low);
        PlayerSettings.stripEngineCode = false;          // the game may use engine code the runner itself doesn't
        PlayerSettings.SetApplicationIdentifier(BuildTargetGroup.Android, "dev.unidroid.runner");
        // PC games are made for landscape screens
        PlayerSettings.defaultInterfaceOrientation = UIOrientation.AutoRotation;
        PlayerSettings.allowedAutorotateToPortrait = false;
        PlayerSettings.allowedAutorotateToPortraitUpsideDown = false;
        PlayerSettings.allowedAutorotateToLandscapeLeft = true;
        PlayerSettings.allowedAutorotateToLandscapeRight = true;
        // Same fixed key as the Unidroid app, so a new runner installs over the old one.
        var ks = Path.GetFullPath("../unidroid-debug.keystore");
        if (File.Exists(ks))
        {
#if UNITY_2019_1_OR_NEWER
            PlayerSettings.Android.useCustomKeystore = true;   // before 2019.1 a keystore name alone selects it
#endif
            PlayerSettings.Android.keystoreName = ks;
            PlayerSettings.Android.keystorePass = "android";
            PlayerSettings.Android.keyaliasName = "androiddebugkey";
            PlayerSettings.Android.keyaliasPass = "android";
        }
        else Debug.LogWarning("[Unidroid] " + ks + " missing: the runner gets a throwaway debug key");
        PlayerSettings.productName = "Unidroid Runner";
        PlayerSettings.SetGraphicsAPIs(BuildTarget.Android, new[] { GraphicsDeviceType.OpenGLES3, GraphicsDeviceType.Vulkan });
#if UNITY_6000_0_OR_NEWER
        PlayerSettings.Android.minSdkVersion = AndroidSdkVersions.AndroidApiLevel23;   // Unity 6's lowest
#elif UNITY_2021_2_OR_NEWER
        PlayerSettings.Android.minSdkVersion = AndroidSdkVersions.AndroidApiLevel22;
#else
        PlayerSettings.Android.minSdkVersion = AndroidSdkVersions.AndroidApiLevel21;
#endif
    }

    internal static void AlwaysIncludeShaders(params string[] names)
    {
        var gs = AssetDatabase.LoadAllAssetsAtPath("ProjectSettings/GraphicsSettings.asset").FirstOrDefault();
        if (gs == null) { Debug.LogWarning("[Unidroid] GraphicsSettings not found"); return; }
        var so = new SerializedObject(gs);
        var arr = so.FindProperty("m_AlwaysIncludedShaders");
        foreach (var n in names)
        {
            var s = Shader.Find(n);
            if (s == null) { Debug.LogWarning($"[Unidroid] shader not found: {n}"); continue; }
            bool present = false;
            for (int i = 0; i < arr.arraySize; i++) if (arr.GetArrayElementAtIndex(i).objectReferenceValue == s) present = true;
            if (present) continue;
            arr.InsertArrayElementAtIndex(arr.arraySize);
            arr.GetArrayElementAtIndex(arr.arraySize - 1).objectReferenceValue = s;
        }
        so.ApplyModifiedProperties();
    }
}
