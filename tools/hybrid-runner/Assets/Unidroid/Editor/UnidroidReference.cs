using System;
using System.IO;
using System.Linq;
using UnityEditor;
using UnityEditor.SceneManagement;
using UnityEngine;

/// <summary>
/// Reference bundles built by Unity itself, to check Unidroid's converter against the real format
/// (file names inside archives, archive:/ paths of references, .resS stream paths, scene bundles).
/// Prints each bundle as base64 to the log, between "[ref-begin] name" and "[ref-end]".
///   -executeMethod UnidroidReference.Build
/// </summary>
public static class UnidroidReference
{
#if UNITY_2019_1_OR_NEWER
    static void Log(string s) => Debug.LogFormat(LogType.Log, LogOption.NoStacktrace, null, "{0}", s);
#else
    static void Log(string s) => Debug.Log(s);   // LogOption arrived in 2019.1
#endif

    public static void Build()
    {
        const string root = "Assets/_ref";
        if (Directory.Exists(root)) AssetDatabase.DeleteAsset(root);
        Directory.CreateDirectory(root);
        AssetDatabase.Refresh();

        EditorUserBuildSettings.SwitchActiveBuildTarget(BuildTargetGroup.Android, BuildTarget.Android);
        var tex = new Texture2D(64, 64, TextureFormat.RGBA32, false);
        AssetDatabase.CreateAsset(tex, root + "/tex.asset");
        var mat = new Material(Shader.Find("Sprites/Default")) { mainTexture = tex };
        AssetDatabase.CreateAsset(mat, root + "/mat.mat");

        var go = new GameObject("prefab");
        go.AddComponent<MeshRenderer>().sharedMaterial = mat;
        go.AddComponent<Unidroid.UnidroidBootstrapper>();   // a script, so MonoScript references show up
        PrefabUtility.SaveAsPrefabAsset(go, root + "/prefab.prefab");
        UnityEngine.Object.DestroyImmediate(go);

        for (int i = 1; i <= 2; i++)
        {
            var sc = EditorSceneManager.NewScene(NewSceneSetup.EmptyScene, NewSceneMode.Single);
            var g = new GameObject("root" + i);
            g.AddComponent<MeshRenderer>().sharedMaterial = mat;
            EditorSceneManager.SaveScene(sc, $"{root}/s{i}.unity");
        }
        var scriptAssets = UnidroidScriptHashes.CreateScriptAssets("Assets/Game", root + "/scripts", out _);
        AssetDatabase.SaveAssets();
        AssetDatabase.Refresh(ImportAssetOptions.ForceSynchronousImport);

        var outDir = "build/ref";
        if (Directory.Exists(outDir)) Directory.Delete(outDir, true);
        Directory.CreateDirectory(outDir);
        var builds = new[]
        {
            new AssetBundleBuild { assetBundleName = "mats", assetNames = new[] { root + "/mat.mat", root + "/tex.asset" } },
            new AssetBundleBuild { assetBundleName = "prefab", assetNames = new[] { root + "/prefab.prefab" } },
            new AssetBundleBuild { assetBundleName = "scenes", assetNames = new[] { root + "/s1.unity", root + "/s2.unity" } },
            // one object of every game script: its type entry has the script hash this runner expects
            new AssetBundleBuild { assetBundleName = "scripts", assetNames = scriptAssets },
        };
        var manifest = BuildPipeline.BuildAssetBundles(outDir, builds, BuildAssetBundleOptions.UncompressedAssetBundle, BuildTarget.Android);
        Debug.Log("[ref] built: " + (manifest == null ? "FAILED" : string.Join(", ", manifest.GetAllAssetBundles())));

        foreach (var f in Directory.GetFiles(outDir).Where(f => !f.EndsWith(".manifest")))
        {
            var b64 = Convert.ToBase64String(File.ReadAllBytes(f));
            // one short log line per chunk: long messages get cut off in the log
            Log("[ref-begin] " + Path.GetFileName(f));
            for (int i = 0; i < b64.Length; i += 1500) Log("[ref] " + b64.Substring(i, Math.Min(1500, b64.Length - i)));
            Log("[ref-end]");
        }
        if (Application.isBatchMode) EditorApplication.Exit(manifest == null ? 1 : 0);
    }
}
