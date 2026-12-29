using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Text;
using UnityEditor;
using UnityEngine;

/// <summary>
/// Records the type hash this runner expects for every script in the game's assemblies, into
/// StreamingAssets/unidroid/script-hashes.txt ("scriptId typeHash assembly class" per line).
///
/// Unity only loads the game's type-tree-less data if each script's stored hash equals the player's.
/// The runner is built from the game's own DLLs, so the layouts are the same, but the hashes can
/// still differ (TMP_FontAsset in DDLC Plus does). Unidroid writes these hashes into the converted
/// files during Prepare. The hashes come from Unity itself: one object of every game script goes into
/// a throwaway bundle, whose type table is then read back.
/// </summary>
public static class UnidroidScriptHashes
{
    const string Root = "Assets/_unidroid_scripts";
    const string Out = "Assets/StreamingAssets/unidroid/script-hashes.txt";

    public static void Write(string gameDir)
    {
        try
        {
            var assets = CreateScriptAssets(gameDir, Root, out var names);
            var outDir = "Temp/unidroid-script-hashes";
            if (Directory.Exists(outDir)) Directory.Delete(outDir, true);
            Directory.CreateDirectory(outDir);
            var build = new AssetBundleBuild { assetBundleName = "scripts", assetNames = assets };
            var manifest = BuildPipeline.BuildAssetBundles(outDir, new[] { build }, BuildAssetBundleOptions.UncompressedAssetBundle, BuildTarget.Android);
            if (manifest == null) throw new Exception("script bundle build failed");

            var lines = new List<string>();
            foreach (var t in UnidroidBundleMetadata.ReadScriptTypes(File.ReadAllBytes(Path.Combine(outDir, "scripts"))))
                lines.Add($"{t.Key} {t.Value.hash} {t.Value.name}");
            Directory.CreateDirectory(Path.GetDirectoryName(Out));
            File.WriteAllText(Out, string.Join("\n", lines) + "\n");
            AssetDatabase.ImportAsset(Out);
            Debug.Log($"[Unidroid] script hashes: {lines.Count} scripts -> {Out}");
        }
        catch (Exception e) { Debug.LogError("[Unidroid] script hashes not recorded: " + e); }
        finally { if (Directory.Exists(Root)) AssetDatabase.DeleteAsset(Root); }
        WriteSceneHolderTypes();
    }

    const string SceneOut = "Assets/StreamingAssets/unidroid/scene-holder.bin";

    /// <summary>
    /// The exact type entries (with type trees) of a scene bundle's PreloadData and AssetBundle objects in this
    /// Unity version, from a scene bundle Unity builds here. Unidroid writes the game's scenes as real scene
    /// bundles with them ("BuildPlayer-X.sharedAssets" + "BuildPlayer-X"), so SceneManager loads them natively
    /// and every reference between the scene's objects stays intact.
    /// File: "USH1", int format, int count, then per entry: int classId, int length, bytes.
    /// </summary>
    internal static void WriteSceneHolderTypes()
    {
        // An old template must never conceal a failed template build for a new editor version.
        if (File.Exists(SceneOut)) AssetDatabase.DeleteAsset(SceneOut);
        var outDir = "Temp/unidroid-scene-holder";
        if (Directory.Exists(outDir)) Directory.Delete(outDir, true);
        Directory.CreateDirectory(outDir);
        var build = new AssetBundleBuild { assetBundleName = "scene", assetNames = new[] { "Assets/Unidroid/Empty.unity" } };
        if (BuildPipeline.BuildAssetBundles(outDir, new[] { build }, BuildAssetBundleOptions.UncompressedAssetBundle, BuildTarget.Android) == null)
            throw new Exception("Required scene bundle template build failed");
        var layout = UnidroidBundleMetadata.ReadSceneHolder(File.ReadAllBytes(Path.Combine(outDir, "scene")), Application.unityVersion);
        Directory.CreateDirectory(Path.GetDirectoryName(SceneOut));
        File.WriteAllBytes(SceneOut, layout);
        AssetDatabase.ImportAsset(SceneOut, ImportAssetOptions.ForceSynchronousImport);
        Debug.Log("[Unidroid] required scene bundle layout recorded: " + SceneOut);
    }

    /// <summary>One prefab per MonoBehaviour (a broken one can't spoil the rest) and one asset of ScriptableObjects.</summary>
    public static string[] CreateScriptAssets(string gameDir, string root, out Dictionary<string, string> names)
    {
        names = new Dictionary<string, string>();
        if (Directory.Exists(root)) AssetDatabase.DeleteAsset(root);
        Directory.CreateDirectory(root);
        AssetDatabase.Refresh();
        var game = new HashSet<string>(Directory.GetFiles(gameDir, "*.dll").Select(Path.GetFileNameWithoutExtension));
        var types = AppDomain.CurrentDomain.GetAssemblies().Where(a => game.Contains(a.GetName().Name))
            .SelectMany(a => { try { return a.GetTypes(); } catch (System.Reflection.ReflectionTypeLoadException e) { return e.Types.Where(t => t != null).ToArray(); } })
            .Where(t => !t.IsAbstract && !t.IsGenericTypeDefinition && !t.ContainsGenericParameters).ToArray();
        var assets = new List<string>();
        var skipped = new List<string>();
        int mb = 0, so = 0, bad = 0, i = 0;
        foreach (var t in types.Where(t => typeof(MonoBehaviour).IsAssignableFrom(t)))
        {
            GameObject go = null;
            try
            {
                go = new GameObject("s");
                Component c = null;
                try { c = go.AddComponent(t); } catch { c = go.GetComponent(t); }   // its own code may throw; the component usually exists anyway
                if (c == null) { bad++; skipped.Add(t.FullName); continue; }
                var path = $"{root}/mb{i++}.prefab";
                if (PrefabUtility.SaveAsPrefabAsset(go, path) != null) { assets.Add(path); mb++; } else { bad++; skipped.Add(t.FullName); }
            }
            catch { bad++; skipped.Add(t.FullName); }
            finally { if (go != null) UnityEngine.Object.DestroyImmediate(go); }
        }
        ScriptableObject main = null;
        foreach (var t in types.Where(t => typeof(ScriptableObject).IsAssignableFrom(t) && !typeof(Editor).IsAssignableFrom(t) && !typeof(EditorWindow).IsAssignableFrom(t)))
        {
            try
            {
                ScriptableObject o = null;
                // OnEnable/Awake of the game's code can throw in the editor; the object is usually created anyway
                try { o = ScriptableObject.CreateInstance(t); }
                catch { o = Resources.FindObjectsOfTypeAll(t).OfType<ScriptableObject>().FirstOrDefault(x => !EditorUtility.IsPersistent(x)); }
                if (o == null) { bad++; skipped.Add(t.FullName); continue; }
                o.name = t.FullName;
                if (main == null) { main = o; AssetDatabase.CreateAsset(o, root + "/so.asset"); assets.Add(root + "/so.asset"); }
                else AssetDatabase.AddObjectToAsset(o, main);
                so++;
            }
            catch { bad++; skipped.Add(t.FullName); }
        }
        AssetDatabase.SaveAssets();
        AssetDatabase.Refresh(ImportAssetOptions.ForceSynchronousImport);
        Debug.Log($"[Unidroid] script objects: {mb} MonoBehaviours, {so} ScriptableObjects, {bad} skipped" + (skipped.Count > 0 ? ": " + string.Join(", ", skipped) : ""));
        return assets.ToArray();
    }

}
