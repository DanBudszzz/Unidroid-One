using System.IO;
using UnityEditor.Android;

/// <summary>
/// The runner reads the PC game folder and the files Unidroid converted (shared storage), so it needs
/// file access. Adds the storage permissions to the generated Android manifest.
/// </summary>
public class UnidroidManifestPatch : IPostGenerateGradleAndroidProject
{
    public int callbackOrder => 1;

    public void OnPostGenerateGradleAndroidProject(string path)
    {
        // Older Unity (2018) writes no settings.gradle; Gradle then searches the folders above and finds an
        // unrelated one (here: the Unidroid app's settings.gradle.kts at the repository root). Give the project its own.
        // (2019.3+ passes the unityLibrary sub-project, whose parent has settings.gradle: nothing to do there)
        bool HasSettings(string d) => d != null && (File.Exists(Path.Combine(d, "settings.gradle")) || File.Exists(Path.Combine(d, "settings.gradle.kts")));
        if (File.Exists(Path.Combine(path, "build.gradle")) && !HasSettings(path) && !HasSettings(Path.GetDirectoryName(path)))
        {
            File.WriteAllText(Path.Combine(path, "settings.gradle"), "// Unidroid runner\n");
            UnityEngine.Debug.Log("[Unidroid] wrote " + Path.Combine(path, "settings.gradle"));
        }
        var manifest = Path.Combine(path, "src/main/AndroidManifest.xml");
        if (!File.Exists(manifest)) return;
        var xml = File.ReadAllText(manifest);
        if (xml.Contains("MANAGE_EXTERNAL_STORAGE")) return;
        const string perms =
            "  <uses-permission android:name=\"android.permission.READ_EXTERNAL_STORAGE\" />\n" +
            "  <uses-permission android:name=\"android.permission.WRITE_EXTERNAL_STORAGE\" />\n" +
            "  <uses-permission android:name=\"android.permission.MANAGE_EXTERNAL_STORAGE\" />\n";
        var i = xml.IndexOf("<application");
        if (i < 0) return;
        xml = xml.Insert(i, perms);
        // the attribute exists from API 29; older SDKs reject it (apps targeting < 29 get legacy storage anyway)
        if (CompileSdk(path) >= 29) xml = xml.Replace("<application", "<application android:requestLegacyExternalStorage=\"true\"");
        File.WriteAllText(manifest, xml);
        UnityEngine.Debug.Log($"[Unidroid] storage permissions added to {manifest} (compile SDK {CompileSdk(path)})");
    }

    static int CompileSdk(string path)
    {
        foreach (var f in new[] { Path.Combine(path, "build.gradle"), Path.Combine(Path.GetDirectoryName(path) ?? path, "build.gradle") })
        {
            if (!File.Exists(f)) continue;
            var m = System.Text.RegularExpressions.Regex.Match(File.ReadAllText(f), @"compileSdkVersion\s+(?:'android-)?(\d+)");
            if (m.Success) return int.Parse(m.Groups[1].Value);
        }
        return 99;   // unknown: assume new
    }
}
