using System;
using System.Diagnostics;
using System.IO;
using UnityEditor.Android;

// Shared by the per-game and version-runner builders. Use the same original
// Java kit/native source as local retrofits; never copy compiled game/SDK files.
public sealed class UnidroidControlsBuild : IPostGenerateGradleAndroidProject
{
    public int callbackOrder => 2;
    public void OnPostGenerateGradleAndroidProject(string path)
    {
        string root = Path.GetFullPath(Path.Combine(UnityEngine.Application.dataPath, "../../.."));
        foreach (string source in new[] { "src/main/java", "runner" })
        {
            string directory = Path.Combine(root, "tools/android-controls", source);
            foreach (string file in Directory.GetFiles(directory, "*.java", SearchOption.AllDirectories))
            {
                string destination = Path.Combine(path, "src/main/java", file.Substring(directory.Length + 1));
                Directory.CreateDirectory(Path.GetDirectoryName(destination)); File.Copy(file, destination, true);
            }
        }
        string manifest = Path.Combine(path, "src/main/AndroidManifest.xml");
        string xml = File.ReadAllText(manifest);
        const string original = "com.unity3d.player.UnityPlayerActivity", replacement = "dev.unidroid.controls.ControlsPlayerActivity";
        if (!xml.Contains(original) && !xml.Contains(replacement))
            throw new InvalidOperationException("Controls host needs the UnityPlayerActivity backend; this runner's activity requires an adapter");
        File.WriteAllText(manifest, xml.Replace(original, replacement));
        string proguard = Path.Combine(path, "proguard-unity.txt");
        string rules = File.Exists(proguard) ? File.ReadAllText(proguard) : "";
        const string keep = "-keep class dev.unidroid.controls.** { *; }";
        if (!rules.Contains(keep)) File.AppendAllText(proguard, "\n" + keep + "\n");
        string host = UnityEngine.Application.platform == UnityEngine.RuntimePlatform.WindowsEditor ? "windows-x86_64" :
            UnityEngine.Application.platform == UnityEngine.RuntimePlatform.OSXEditor ? "darwin-x86_64" : "linux-x86_64";
        string compiler = Path.Combine(AndroidExternalToolsSettings.ndkRootPath, "toolchains/llvm/prebuilt", host,
            "bin/aarch64-linux-android24-clang++" + (host.StartsWith("windows") ? ".cmd" : ""));
        string output = Path.Combine(path, "src/main/jniLibs/arm64-v8a/libUnidroidLoading.so");
        Directory.CreateDirectory(Path.GetDirectoryName(output));
        var start = new ProcessStartInfo(compiler,
            "-std=c++17 -O2 -fPIC -fvisibility=hidden -fno-exceptions -fno-rtti -nostdlib++ -shared -Wl,--no-undefined -Wl,-z,max-page-size=16384 -Wl,--build-id=sha1 \"" +
            Path.Combine(root, "tools/loading-native/Loading.cpp") + "\" -o \"" + output + "\"")
            { UseShellExecute = false, RedirectStandardError = true, CreateNoWindow = true };
        using (var process = Process.Start(start))
        {
            string error = process.StandardError.ReadToEnd(); process.WaitForExit();
            if (process.ExitCode != 0) throw new InvalidOperationException("Controls loading helper build failed: " + error);
        }
        UnityEngine.Debug.Log("[Unidroid] staged shared controls host and ARM64 ZIP helper; engine payloads unchanged");
    }
}
