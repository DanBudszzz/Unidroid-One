using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Reflection;
using UnityEditor;
using UnityEngine;

/// <summary>
/// Builds a version runner: one APK per Unity version (HybridCLR), no game code inside. The runner loads
/// each game's DLLs from the game's own Managed folder at start (UnidroidGameLoader), patching them on
/// the phone the same way a per-game runner's builder does.
///
/// Batch mode (the workflow adds HybridCLR and uGUI to Packages first):
///   Unity -batchmode -quit -projectPath tools/hybrid-runner -buildTarget Android
///         -executeMethod UnidroidVersionBuilder.Build
///         -gameManaged "/path/to/Sample_Data/Managed"   (sample game: its calls shape the interpreter's bridges)
///         -out build/unidroid-runner.apk
///
/// What a version runner needs that a per-game one doesn't:
///  - HybridCLR's il2cpp, and "Generate/All" run on sample game DLLs (patched, so the calls the patcher
///    adds are covered too): bridges between interpreted and native code, AOT generic references
///  - the stripped AOT DLLs as Resources (supplementary metadata for generics in game code)
///  - assembly names reserved for game code: Unity binds a script in data only to an assembly name the
///    player was built with. Common names are reserved as they are; any other game assembly is renamed by
///    Unidroid onto a spare name of the same length ("U0__..", "U1__..", two per length 4-64), so the
///    rename can be done in place in the game's data; the loader renames the DLL to match.
///    StreamingAssets/unidroid/runner-kind.txt lists them for Unidroid's Prepare.
/// </summary>
public static class UnidroidVersionBuilder
{
    const string BootScene = "Assets/Unidroid/Boot.unity";
    const string EmptyScene = "Assets/Unidroid/Empty.unity";
    const string Define = "UNIDROID_HYBRIDCLR";
    const string AotDir = "Assets/Resources/unidroid-aot";
    const string KindFile = "Assets/StreamingAssets/unidroid/runner-kind.txt";
    const string SampleDir = "HybridCLRData/unidroid-samples";   // outside Assets: never imported
    /// <summary>Spare assembly names: two of each length, so any game assembly name has one of the same length.</summary>
    public static IEnumerable<string> SpareNames() =>
        Enumerable.Range(4, 61).SelectMany(len => new[] { "U0_", "U1_" }.Select(p => p.PadRight(len, '_')));

    /// <summary>Assembly names games commonly keep scripts in; reserved so they load under their own names.</summary>
    static readonly string[] CommonNames =
    {
        "Assembly-CSharp", "Assembly-CSharp-firstpass", "Assembly-UnityScript", "Assembly-UnityScript-firstpass",
        "Unity.TextMeshPro", "Unity.Timeline", "Unity.Postprocessing.Runtime", "Unity.InputSystem", "Unity.Addressables",
        "Unity.ResourceManager", "Unity.Recorder", "Unity.VisualScripting.Core", "Unity.VisualScripting.Flow",
        "Cinemachine", "Unity.Cinemachine", "DOTween", "DOTween43", "DOTween46", "DOTween50", "DOTweenPro", "DOTween.Modules",
        "spine-unity", "spine-csharp", "Live2D.Cubism", "Naninovel", "Naninovel.Runtime", "Fungus", "Ink-Libraries", "ink-unity",
        "PlayMaker", "Rewired_Core", "Rewired_Windows", "UniTask", "Utage", "AVProVideo", "Coffee.UIParticle", "LeTai.TranslucentImage",
    };

    public static void Build()
    {
        var a = Environment.GetCommandLineArgs();
        string Arg(string name) { var i = Array.IndexOf(a, name); return i >= 0 && i + 1 < a.Length ? a[i + 1] : null; }
        Run(Arg("-gameManaged") ?? throw new ArgumentException("-gameManaged (a sample game's Managed folder) is required"),
            Arg("-out") ?? "build/unidroid-runner.apk");
    }

    static void Run(string sampleManaged, string outApk)
    {
        if (Directory.Exists("Assets/Game")) throw new Exception("Assets/Game must not exist in a version runner build (game code stays out of the APK)");
        RemovePerGameFiles();
        UnidroidRunnerBuilder.EnsureBootScene();
        // HybridCLR's preliminary build reads EditorBuildSettings rather than the final APK options.
        // An empty list makes Unity try to build the unsaved startup scene on a cached project.
        EditorBuildSettings.scenes = new[]
        {
            new EditorBuildSettingsScene(BootScene, true),
            new EditorBuildSettingsScene(EmptyScene, true),
        };
        UnidroidRunnerBuilder.ConfigurePlayer(useFullFramework: true);
        var v = Application.unityVersion.Split('.');
        var line = v[0] + "." + v[1];
        PlayerSettings.SetApplicationIdentifier(BuildTargetGroup.Android, "dev.unidroid.runner.u" + v[0] + "_" + v[1]);
        PlayerSettings.productName = "Unidroid Runner " + line;
        PlayerSettings.SetScriptingDefineSymbolsForGroup(BuildTargetGroup.Android, Define);
        UnidroidRunnerBuilder.ImportTmpEssentials();
        UnidroidRunnerBuilder.AlwaysIncludeShaders("Sprites/Default", "UI/Default", "TextMeshPro/Distance Field", "TextMeshPro/Mobile/Distance Field",
            "TextMeshPro/Sprite", "Unlit/Transparent", "Unlit/Transparent Cutout", "Unlit/Texture");

        var samples = PatchSamples(sampleManaged);
        var reserved = CommonNames.Concat(SpareNames()).Where(n => !samples.Contains(n)).Distinct().ToArray();
        Debug.Log($"[Unidroid] sample game assemblies: {string.Join(", ", samples)}; reserved names: {reserved.Length}");

        InstallHybridClr();
        var hybridUtil = Type.GetType("HybridCLR.Editor.SettingsUtil, HybridCLR.Editor");
        var localIl2Cpp = (string)hybridUtil.GetProperty("LocalIl2CppDir", BindingFlags.Static | BindingFlags.Public).GetValue(null);
        UnidroidHybridClrPatches.Apply(localIl2Cpp);
        Debug.Log("[Unidroid] HybridCLR generic argument bounds and dynamic storage verified");
        UnidroidHybridClrForwarders.Apply(localIl2Cpp, "Assets/Unidroid/Editor/Patches/ForwardedTypes.cpp.txt");
        Debug.Log("[Unidroid] HybridCLR exported type forwarding verified");
        var settingsType = Type.GetType("HybridCLR.Editor.Settings.HybridCLRSettings, HybridCLR.Editor");
        var settings = settingsType.GetProperty("Instance", BindingFlags.Static | BindingFlags.Public).GetValue(null);
        SetField(settings, "enable", true);
        SetField(settings, "hotUpdateAssemblies", samples);
        SetField(settings, "preserveHotUpdateAssemblies", reserved);
        if (!SetField(settings, "externalHotUpdateAssembliyDirs", new[] { Path.GetFullPath(SampleDir) }))
            SetField(settings, "externalHotUpdateAssemblyDirs", new[] { Path.GetFullPath(SampleDir) });
        settingsType.GetMethod("Save", BindingFlags.Static | BindingFlags.Public)?.Invoke(null, null);

        WriteLinkXml();   // preservation must apply to the preliminary stripped-AOT build too

        // Generate/All (a trial IL2CPP build) depends only on the samples, packages, runtime code and Unity
        // version: reuse its output when none changed
        var key = GenerationKey(samples);
        const string stamp = "HybridCLRData/unidroid-generate.key";
        var stripDir = "HybridCLRData/AssembliesPostIl2CppStrip/Android";
        bool reuse = File.Exists(stamp) && File.ReadAllText(stamp) == key && Directory.Exists(stripDir)
            && Directory.Exists("Assets/HybridCLRGenerate") && Directory.GetFiles(stripDir, "*.dll").Length > 0;
        if (reuse) Debug.Log("[Unidroid] samples/packages unchanged: reusing HybridCLR's generated files");
        else
        {
            Type.GetType("HybridCLR.Editor.Commands.PrebuildCommand, HybridCLR.Editor")
                .GetMethod("GenerateAll", BindingFlags.Static | BindingFlags.Public).Invoke(null, null);
            File.WriteAllText(stamp, key);
        }
        CopyAotMetadata(samples);
        Directory.CreateDirectory(Path.GetDirectoryName(KindFile));
        File.WriteAllText(KindFile, "version\nassemblies " + string.Join(";", reserved.Concat(samples)) + "\n");
        AssetDatabase.ImportAsset(KindFile);
        const string startupSupport = "Assets/StreamingAssets/unidroid/startup-support.txt";
        File.WriteAllText(startupSupport, "framework-scopes=2\ncp932=aot\n");
        AssetDatabase.ImportAsset(startupSupport);
        const string capabilities = "Assets/StreamingAssets/unidroid/capabilities.json";
        File.WriteAllText(capabilities, JsonUtility.ToJson(new RuntimeCapabilities
        {
            unity = Application.unityVersion,
            aotAssemblies = File.ReadAllLines(AotDir + "/list.txt"),
        }, true));
        AssetDatabase.ImportAsset(capabilities);
        UnidroidScriptHashes.WriteSceneHolderTypes();

        // native symbols, so crash addresses from the phone can be decoded
#if UNITY_2021_1_OR_NEWER
        EditorUserBuildSettings.androidCreateSymbols = AndroidCreateSymbols.Public;
#else
        EditorUserBuildSettings.androidCreateSymbolsZip = true;
#endif
        // HybridCLR exports a temporary Gradle project while generating AOT
        // metadata. Interrupted builds can leave that editor setting enabled.
        // The deliverable here is always an APK, with a fresh output file.
        EditorUserBuildSettings.exportAsGoogleAndroidProject = false;
        EditorUserBuildSettings.buildAppBundle = false;
        if (!string.Equals(Path.GetExtension(outApk), ".apk", StringComparison.OrdinalIgnoreCase))
            throw new ArgumentException("Version runner output must be an APK path");
        Directory.CreateDirectory(Path.GetDirectoryName(Path.GetFullPath(outApk)));
        if (File.Exists(outApk)) File.Delete(outApk);
        var report = BuildPipeline.BuildPlayer(new BuildPlayerOptions
        {
            scenes = new[] { BootScene, EmptyScene },
            locationPathName = outApk,
            target = BuildTarget.Android,
            options = BuildOptions.None,
        });
        Debug.Log($"[Unidroid] build {report.summary.result}: {outApk} ({report.summary.totalSize / (1024 * 1024)} MB), version runner for Unity {line}");
        if (Application.isBatchMode) EditorApplication.Exit(report.summary.result == UnityEditor.Build.Reporting.BuildResult.Succeeded ? 0 : 1);
    }

    /// <summary>A per-game runner build on the same machine leaves these behind.</summary>
    static void RemovePerGameFiles()
    {
        foreach (var f in new[] { "Assets/Resources/unidroid-hooks.txt", "Assets/StreamingAssets/unidroid/script-hashes.txt" })
            if (File.Exists(f)) AssetDatabase.DeleteAsset(f);
        if (Directory.Exists("Assets/Unidroid/Generated")) AssetDatabase.DeleteAsset("Assets/Unidroid/Generated");
    }

    /// <summary>The sample game's own assemblies, patched as the phone will patch them (so the bridges cover the added calls).</summary>
    static string[] PatchSamples(string managed)
    {
        if (Directory.Exists(SampleDir)) Directory.Delete(SampleDir, true);
        Directory.CreateDirectory(SampleDir);
        var names = new List<string>();
        Unidroid.AssemblyPatcher.NextHookId = 0;
        Unidroid.AssemblyPatcher.HookMap.Clear();
        foreach (var f in Directory.GetFiles(managed, "*.dll"))
        {
            var n = Path.GetFileNameWithoutExtension(f);
            if (Unidroid.UnidroidGameLoaderNames.IsEngineOrBcl(n)) continue;
            var rep = new Unidroid.AssemblyPatcher.Report();
            bool hooks = !n.StartsWith("Unity.") && !n.StartsWith("UnityEngine") && !n.StartsWith("Mono.") && !n.StartsWith("System");
            byte[] bytes;
            try { bytes = Unidroid.AssemblyPatcher.Patch(File.ReadAllBytes(f), new string[0], rep, managed, hooks); }
            catch (Exception e) { throw new InvalidOperationException("Sample patching failed: " + n, e); }
            File.WriteAllBytes(Path.Combine(SampleDir, n + ".dll"), bytes);
            names.Add(n);
        }
        // their references (engine modules of the sample's Unity version) for HybridCLR's analysis
        foreach (var f in Directory.GetFiles(managed, "*.dll"))
        {
            var dst = Path.Combine(SampleDir, Path.GetFileName(f));
            if (!File.Exists(dst)) File.Copy(f, dst);
        }
        return names.ToArray();
    }

    static void InstallHybridClr()
    {
        var installer = Type.GetType("HybridCLR.Editor.Installer.InstallerController, HybridCLR.Editor")
            ?? throw new Exception("HybridCLR isn't in this project (the workflow adds it to Packages/manifest.json)");
        var ic = Activator.CreateInstance(installer);
        const string installStamp = "HybridCLRData/unidroid-install.key";
        var installKey = Application.unityVersion + "|" + installer.GetProperty("PackageVersion").GetValue(ic);
        if (File.Exists(installStamp) && File.ReadAllText(installStamp) == installKey
            && (bool)installer.GetMethod("HasInstalledHybridCLR").Invoke(ic, null)) return;
        if (File.Exists(installStamp)) File.Delete(installStamp);
        const string generationStamp = "HybridCLRData/unidroid-generate.key";
        if (File.Exists(generationStamp)) File.Delete(generationStamp);
        var args = Environment.GetCommandLineArgs();
        var sourceIndex = Array.IndexOf(args, "-hybridclrSources");
        var previousGitConfig = Environment.GetEnvironmentVariable("GIT_CONFIG_GLOBAL");
        string mirrorGitConfig = null;
        try
        {
            if (sourceIndex >= 0)
            {
                if (sourceIndex + 1 >= args.Length) throw new ArgumentException("-hybridclrSources requires a mirror directory");
                var sourceRoot = Path.GetFullPath(args[sourceIndex + 1]);
                var settingsType = Type.GetType("HybridCLR.Editor.Settings.HybridCLRSettings, HybridCLR.Editor");
                var settings = settingsType.GetProperty("Instance", BindingFlags.Static | BindingFlags.Public).GetValue(null);
                var gitConfig = "[safe]\n";
                foreach (var pair in new[] { new[] { "hybridclr", "hybridclrRepoURL" }, new[] { "il2cpp_plus", "il2cppPlusRepoURL" } })
                {
                    var path = Path.Combine(sourceRoot, pair[0]);
                    var gitDir = Path.Combine(path, ".git");
                    if (!Directory.Exists(gitDir)) throw new DirectoryNotFoundException("Verified source mirror missing: " + path);
                    if (!SetField(settings, pair[1], new Uri(path).AbsoluteUri)) throw new Exception("HybridCLR source setting missing: " + pair[1]);
                    gitConfig += "\tdirectory = \"" + gitDir.Replace("\\", "\\\\").Replace("\"", "\\\"").Replace("\n", "\\n").Replace("\t", "\\t") + "\"\n";
                }
                // Container Git refuses host-owned mirrors. A temporary global config is honored
                // by local upload-pack (unlike GIT_CONFIG_COUNT) and trusts only these two mirrors.
                mirrorGitConfig = Path.GetTempFileName();
                File.WriteAllText(mirrorGitConfig, gitConfig);
                Environment.SetEnvironmentVariable("GIT_CONFIG_GLOBAL", mirrorGitConfig);
                Debug.Log("[Unidroid] installing HybridCLR from verified local source mirrors");
            }
            try { installer.GetMethod("InstallDefaultHybridCLR").Invoke(ic, null); }
            catch (TargetInvocationException e) when (Application.unityVersion.StartsWith("2019.")
                && e.InnerException is DirectoryNotFoundException)
            {
                // HybridCLR's 2019 installer only knows the Windows/Mac il2cpp layouts; finish it for Linux
                Debug.Log("[Unidroid] finishing HybridCLR install for the Linux editor: " + e.InnerException.Message);
                InstallModifiedIl2CppForLinux();
                installer.GetMethod("WriteLocalVersion").Invoke(ic, null);
            }
            if (!(bool)installer.GetMethod("HasInstalledHybridCLR").Invoke(ic, null)) throw new Exception("HybridCLR installation failed");
            File.WriteAllText(installStamp, installKey);
        }
        finally
        {
            if (mirrorGitConfig != null)
            {
                Environment.SetEnvironmentVariable("GIT_CONFIG_GLOBAL", previousGitConfig);
                File.Delete(mirrorGitConfig);
            }
        }
    }

    /// <summary>
    /// Puts HybridCLR's patched Unity.IL2CPP.dll (shipped for 2019.4.40) wherever this editor's il2cpp keeps
    /// its own copy. Linux editors don't have the Mac "il2cppcore" folder HybridCLR expects.
    /// </summary>
    static void InstallModifiedIl2CppForLinux()
    {
        var deploy = "HybridCLRData/LocalIl2CppData-LinuxEditor/il2cpp/build/deploy";
        if (!Directory.Exists(deploy)) throw new DirectoryNotFoundException(deploy);
        var modified = Directory.GetFiles("Library/PackageCache", "Unity.IL2CPP-*.dll", SearchOption.AllDirectories)
            .Where(f => f.Replace('\\', '/').Contains("/2019.4.40/")).ToArray();
        var win = modified.FirstOrDefault(f => f.EndsWith("-Win.dll"));   // .NET Framework build
        var mac = modified.FirstOrDefault(f => f.EndsWith("-Mac.dll"));   // .NET Core build
        var targets = Directory.GetFiles(deploy, "Unity.IL2CPP.dll", SearchOption.AllDirectories);
        if (targets.Length == 0) throw new FileNotFoundException("no Unity.IL2CPP.dll under " + deploy);
        foreach (var t in targets)
        {
            bool framework = t.Replace('\\', '/').Contains("/net4");
            var src = framework ? (win ?? mac) : (mac ?? win);
            if (src == null) throw new FileNotFoundException("HybridCLR's modified Unity.IL2CPP.dll for 2019.4.40 not found");
            File.Copy(src, t, true);
            Debug.Log($"[Unidroid] {Path.GetFileName(src)} => {t}");
        }
    }

    static string GenerationKey(string[] samples)
    {
        using (var sha = System.Security.Cryptography.SHA1.Create())
        {
            var parts = new List<byte[]>();
            foreach (var n in samples.OrderBy(x => x)) parts.Add(File.ReadAllBytes(Path.Combine(SampleDir, n + ".dll")));
            foreach (var f in new[] { "Packages/manifest.json", "Assets/link.xml" }.Concat(Directory.GetFiles("Assets/Unidroid/Runtime", "*.cs"))
                .Concat(Directory.GetFiles("Assets/Unidroid/Editor", "*.cs"))
                .Concat(Directory.GetFiles("Assets/Unidroid/Editor", "*.txt", SearchOption.AllDirectories)))
                if (File.Exists(f)) parts.Add(File.ReadAllBytes(f));
            parts.Add(System.Text.Encoding.UTF8.GetBytes(Application.unityVersion + "|" + string.Join(";", samples)));
            foreach (var p in parts) sha.TransformBlock(p, 0, p.Length, null, 0);
            sha.TransformFinalBlock(new byte[0], 0, 0);
            return BitConverter.ToString(sha.Hash).Replace("-", "");
        }
    }

    /// <summary>Stripped AOT DLLs as Resources (read synchronously at start); the samples' own aren't needed.</summary>
    static void CopyAotMetadata(string[] samples)
    {
        var util = Type.GetType("HybridCLR.Editor.SettingsUtil, HybridCLR.Editor");
        var dir = (string)util.GetMethod("GetAssembliesPostIl2CppStripDir", new[] { typeof(BuildTarget) }).Invoke(null, new object[] { BuildTarget.Android });
        if (Directory.Exists(AotDir)) Directory.Delete(AotDir, true);
        Directory.CreateDirectory(AotDir);
        var skip = new HashSet<string>(samples.Select(s => s.ToLowerInvariant()));
        var names = new List<string>();
        foreach (var f in Directory.GetFiles(dir, "*.dll"))
        {
            var n = Path.GetFileNameWithoutExtension(f);
            if (skip.Contains(n.ToLowerInvariant())) continue;
            File.Copy(f, Path.Combine(AotDir, n + ".bytes"), true);
            names.Add(n);
        }
        File.WriteAllText(Path.Combine(AotDir, "list.txt"), string.Join("\n", names));
        AssetDatabase.Refresh(ImportAssetOptions.ForceSynchronousImport);
        Debug.Log($"[Unidroid] AOT metadata: {names.Count} assemblies from {dir}");
    }

    /// <summary>
    /// Game code can call any engine or BCL member, and none of it is known at build time: keep every
    /// engine module, the BCL and uGUI whole.
    /// </summary>
    [Serializable] class RuntimeCapabilities
    {
        public string unity, platform = "Android", architecture = "arm64-v8a";
        public int schemaVersion = 1, patchApi = 2, recipeApi = 1, moduleApi = 1;
        public bool interpretedPackages = true;
        public string[] features = Unidroid.UnidroidCompatibility.Features;
        public string[] aotAssemblies;
    }

    static void WriteLinkXml()
    {
        const string dir = "Assets/Unidroid/VersionLink";
        Directory.CreateDirectory(dir);
        var managed = Path.Combine(EditorApplication.applicationContentsPath, "Managed/UnityEngine");
        var modules = Directory.Exists(managed) ? Directory.GetFiles(managed, "UnityEngine.*Module.dll").Select(Path.GetFileNameWithoutExtension) : new string[0];
        var names = new[] { "mscorlib", "System", "System.Core", "System.Xml", "System.Xml.Linq", "System.Data", "System.Runtime.Serialization",
                "System.Numerics", "System.Net.Http", "System.IO.Compression", "System.Drawing", "netstandard",
                "System.Transactions", "System.ComponentModel.Composition", "I18N", "I18N.CJK",
                "UnityEngine", "UnityEngine.UI", "MoonSharp.Interpreter", "Unidroid.Runtime", "Mono.Cecil", "HybridCLR.Runtime" }
            .Concat(modules).Distinct();
        var path = dir + "/link.xml";
        File.WriteAllText(path, "<linker>\n" + string.Join("\n", names.Select(n => $"  <assembly fullname=\"{n}\" preserve=\"all\"/>")) + "\n</linker>\n");
        AssetDatabase.ImportAsset(path, ImportAssetOptions.ForceSynchronousImport);
        Debug.Log($"[Unidroid] {path}: {names.Count()} assemblies preserved");
    }

    static bool SetField(object o, string name, object value)
    {
        var f = o.GetType().GetField(name, BindingFlags.Instance | BindingFlags.Public | BindingFlags.NonPublic);
        if (f == null) return false;
        f.SetValue(o, value);
        return true;
    }
}
