using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Reflection;
using Mono.Cecil;
using Mono.Cecil.Cil;
using UnityEngine;
using UnityEngine.SceneManagement;

namespace Unidroid.Compat.EngineBridge
{
    /// <summary>
    /// Files as a PC game asks for them. Windows takes "Data\Maps/one.TXT" for Data/maps/One.txt; Android doesn't.
    /// Every path the game hands to .NET or Unity comes through here first (see PcCalls).
    /// </summary>
    public static class PcFiles
    {
        /// <summary>What Prepare or a PC build names its folder, where the game now asks for the phone's.</summary>
        static readonly string[] builtFor = { "StandaloneWindows64", "StandaloneWindows", "Windows", "Win64", "Win", "PC", "x64" };
        static readonly Dictionary<string, KeyValuePair<DateTime, Dictionary<string, string>>> folders = new Dictionary<string, KeyValuePair<DateTime, Dictionary<string, string>>>();
        static readonly HashSet<string> told = new HashSet<string>();
        internal static string Root = "", Saves = "", Cache = "";

        internal static void Start()
        {
            Root = Path.GetDirectoryName(UnidroidEnv.M.gameData.TrimEnd('/')); Saves = Application.persistentDataPath; Cache = Application.temporaryCachePath;
        }

        public static string Slashes(string path) => path == null || path.IndexOf('\\') < 0 ? path : path.Replace('\\', '/');

        /// <summary>The file or folder that Windows would find under this name; where there is none, the name with the right slashes.</summary>
        public static string Local(string path)
        {
            if (string.IsNullOrEmpty(path) || path.Contains("://")) return path;
            var p = Slashes(path);
            try
            {
                if (There(p)) return p;
                // Addressables cuts the data folder off a path longer than Windows allows
                if (p.StartsWith("StreamingAssets/", StringComparison.OrdinalIgnoreCase)) p = Path.Combine(UnidroidEnv.M.gameData, p);
                if (There(p)) return p;
                var full = Path.GetFullPath(p);
                if (!Inside(full, Root) && !Inside(full, Saves) && !Inside(full, Cache)) return p;
                var found = Nearest(full);
                if (found == full) return p;
                lock (told) if (told.Count < 40 && told.Add(full)) Debug.Log("[Unidroid] engine bridge: '" + path + "' is " + found);
                return found;
            }
            catch (Exception e) when (e is ArgumentException || e is IOException || e is UnauthorizedAccessException || e is NotSupportedException) { return p; }
        }
        static bool There(string p) => File.Exists(p) || Directory.Exists(p) || UnidroidFiles.ReadPath(p) != p;
        static bool Inside(string p, string folder) => !string.IsNullOrEmpty(folder) && p.StartsWith(folder, StringComparison.Ordinal) && (p.Length == folder.Length || p[folder.Length] == '/');

        static string Nearest(string full)
        {
            var rest = new Stack<string>(); var at = full;
            while (!Directory.Exists(at)) { rest.Push(Path.GetFileName(at)); at = Path.GetDirectoryName(at); if (string.IsNullOrEmpty(at)) return full; }
            while (rest.Count > 0)
            {
                var name = rest.Pop(); var names = Names(at);
                string real = null;
                if (name.Length > 0 && !names.TryGetValue(name, out real) && name.Equals("Android", StringComparison.OrdinalIgnoreCase))
                    foreach (var other in builtFor) if (names.TryGetValue(other, out real)) break;
                at = Path.Combine(at, real ?? name);
                if (real != null) continue;
                while (rest.Count > 0) at = Path.Combine(at, rest.Pop());   // new to this folder: as the game writes it
            }
            return at;
        }
        static Dictionary<string, string> Names(string folder)
        {
            lock (folders)
            {
                var changed = Directory.GetLastWriteTimeUtc(folder);
                if (folders.TryGetValue(folder, out var known) && known.Key == changed) return known.Value;
                var names = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
                foreach (var e in Directory.GetFileSystemEntries(folder)) names[Path.GetFileName(e)] = Path.GetFileName(e);
                // a folder that is being written to can change again without its time showing it
                if (DateTime.UtcNow - changed > TimeSpan.FromSeconds(3)) folders[folder] = new KeyValuePair<DateTime, Dictionary<string, string>>(changed, names);
                return names;
            }
        }

        /// <summary>
        /// The address of a local file. On Windows "C:\Game\a b.png", "file://C:/..." and "file:///C:/..." all work, so games
        /// put any of them before a path; with Android's paths, which begin with a slash, only one of them is right.
        /// </summary>
        public static string Url(string url)
        {
            var file = FileIn(url);
            return file == null ? url : new Uri(UnidroidFiles.ReadPath(file)).AbsoluteUri;
        }
        /// <summary>For Unity's video player, which wants the plain path.</summary>
        public static string Video(string url)
        {
            var file = FileIn(url);
            return file == null ? url : UnidroidFiles.ReadPath(file);
        }
        static string FileIn(string url)
        {
            if (string.IsNullOrEmpty(url)) return null;
            var p = Slashes(url);
            if (p.StartsWith("file:", StringComparison.OrdinalIgnoreCase)) p = "/" + p.Substring(5).TrimStart('/');
            else if (p[0] != '/' || p.StartsWith("//")) return null;   // the web, or a file inside an APK
            var found = Path.GetFullPath(Local(p));
            if (There(found) || p.IndexOf('%') < 0) return found;
            var plain = Path.GetFullPath(Local(Uri.UnescapeDataString(p)));
            return There(plain) ? plain : found;
        }
    }

    /// <summary>The folders and programs every PC has. The functions stand in for the ones of the same name in System.Environment, Path and Process.</summary>
    public static class PcSystem
    {
        static string Home(string sub) { var d = Path.Combine(PcFiles.Saves, "Windows", sub); Directory.CreateDirectory(d); return d.TrimEnd('/'); }
        static string Shared(string phone, string sub) { var d = "/storage/emulated/0/" + phone; return Directory.Exists(d) ? d : Home(sub); }

        public static string GetFolderPath(Environment.SpecialFolder folder)
        {
            switch (folder)
            {
                case Environment.SpecialFolder.Personal: return Home("Documents");
                case Environment.SpecialFolder.Desktop: case Environment.SpecialFolder.DesktopDirectory: return Home("Desktop");
                case Environment.SpecialFolder.MyMusic: case Environment.SpecialFolder.CommonMusic: return Shared("Music", "Music");
                case Environment.SpecialFolder.MyPictures: case Environment.SpecialFolder.CommonPictures: return Shared("Pictures", "Pictures");
                case Environment.SpecialFolder.MyVideos: case Environment.SpecialFolder.CommonVideos: return Shared("Movies", "Videos");
                case Environment.SpecialFolder.ApplicationData: return Home("AppData/Roaming");
                case Environment.SpecialFolder.LocalApplicationData: return Home("AppData/Local");
                case Environment.SpecialFolder.CommonApplicationData: return Home("ProgramData");
                case Environment.SpecialFolder.CommonDocuments: return Home("Public/Documents");
                case Environment.SpecialFolder.UserProfile: return Home("");
                default: return Environment.GetFolderPath(folder);
            }
        }
        public static string GetFolderPath(Environment.SpecialFolder folder, Environment.SpecialFolderOption option) => GetFolderPath(folder);

        public static string GetEnvironmentVariable(string name)
        {
            var known = Environment.GetEnvironmentVariable(name);
            if (known != null && name != "HOME") return known;
            switch (name.ToUpperInvariant())
            {
                case "HOME": case "USERPROFILE": return Home("");
                case "APPDATA": return Home("AppData/Roaming");
                case "LOCALAPPDATA": return Home("AppData/Local");
                case "PROGRAMDATA": case "ALLUSERSPROFILE": return Home("ProgramData");
                case "PUBLIC": return Home("Public");
                case "TEMP": case "TMP": return PcFiles.Cache;
                case "USERNAME": return "Player";
                case "COMPUTERNAME": return "Unidroid";
                default: return known;
            }
        }
        /// <summary>A PC program always finds its own name in first place.</summary>
        public static string[] GetCommandLineArgs()
        {
            string[] a = null;
            try { a = Environment.GetCommandLineArgs(); } catch (NotSupportedException) { }
            return a != null && a.Length > 0 ? a : new[] { Directory.GetFiles(PcFiles.Root, "*.exe").FirstOrDefault(f => !f.Contains("Crash")) ?? Path.Combine(PcFiles.Root, "Game.exe") };
        }

        public static string GetTempPath() => PcFiles.Cache + "/";
        public static string GetTempFileName()
        {
            var f = Path.Combine(PcFiles.Cache, "tmp" + Guid.NewGuid().ToString("N").Substring(0, 8) + ".tmp");
            File.WriteAllBytes(f, new byte[0]);
            return f;
        }

        /// <summary>Games start a program to open a web page or a folder; Android has no programs to start.</summary>
        public static System.Diagnostics.Process Start(string what)
        {
            if (what != null && what.StartsWith("http", StringComparison.OrdinalIgnoreCase)) Application.OpenURL(what);
            else Debug.LogWarning("[Unidroid] engine bridge: the game wanted to start '" + what + "'");
            return null;
        }
        public static System.Diagnostics.Process Start(string program, string arguments) => Start(arguments != null && arguments.StartsWith("http", StringComparison.OrdinalIgnoreCase) ? arguments : program);
        public static System.Diagnostics.Process Start(System.Diagnostics.ProcessStartInfo info) => Start(info?.FileName, info?.Arguments);
        // the same with an object made before; whatever a game then asks about a program that never ran must not throw either
        public static bool Started(System.Diagnostics.Process p) { Start(p.StartInfo); return false; }
        public static void Waited(System.Diagnostics.Process p) { }
        public static bool Exited(System.Diagnostics.Process p) { try { return p == null || p.HasExited; } catch (InvalidOperationException) { return true; } }
        public static int ExitCode(System.Diagnostics.Process p) { try { return p == null ? 1 : p.ExitCode; } catch (InvalidOperationException) { return 1; } }
    }

    /// <summary>
    /// The game's scenes by number and by name. They come from bundles, which Unity's own functions don't number, and the
    /// engine's patcher covers only the usual ways to load them. The functions stand in for the ones of the same name in
    /// SceneManager, SceneUtility and (Unity 4 and early 5) Application.
    /// </summary>
    public static class PcScenes
    {
        static readonly MethodInfo queue = typeof(UnidroidScenes).GetMethod("Queue", BindingFlags.NonPublic | BindingFlags.Static), byName = typeof(UnidroidScenes).GetMethod("ByName", BindingFlags.NonPublic | BindingFlags.Static);
        static string At(int i) => (string)queue.Invoke(null, new object[] { i });
        static string At(string name) => (string)byName.Invoke(null, new object[] { name });
        static List<string> Paths => UnidroidScenes.ScenePaths;
        static bool Known(int i)
        {
            if (i >= 0 && i < Paths.Count) return true;
            Debug.LogError("Scene with build index: " + i + " couldn't be loaded because it has not been added to the build settings.");
            return false;
        }

        public static void LoadScene(int i) { if (Known(i)) UnidroidScenes.LoadScene(i); }
        public static void LoadScene(int i, LoadSceneMode m) { if (Known(i)) UnidroidScenes.LoadScene(i, m); }
        public static AsyncOperation LoadSceneAsync(int i) => Known(i) ? UnidroidScenes.LoadSceneAsync(i) : null;
        public static AsyncOperation LoadSceneAsync(int i, LoadSceneMode m) => Known(i) ? UnidroidScenes.LoadSceneAsync(i, m) : null;
        public static Scene LoadScene(int i, LoadSceneParameters p) => Known(i) ? SceneManager.LoadScene(At(i), p) : default;
        public static Scene LoadScene(string n, LoadSceneParameters p) => SceneManager.LoadScene(At(n), p);
        public static AsyncOperation LoadSceneAsync(int i, LoadSceneParameters p) => Known(i) ? SceneManager.LoadSceneAsync(At(i), p) : null;
        public static AsyncOperation LoadSceneAsync(string n, LoadSceneParameters p) => SceneManager.LoadSceneAsync(At(n), p);

        public static Scene GetSceneByBuildIndex(int i) => !UnidroidScenes.Native ? UnidroidScenes.GetSceneByBuildIndex(i) : i >= 0 && i < Paths.Count ? SceneManager.GetSceneByPath(Paths[i]) : default;
        public static AsyncOperation UnloadSceneAsync(int i) => UnidroidScenes.Native ? SceneManager.UnloadSceneAsync(GetSceneByBuildIndex(i)) : UnidroidScenes.UnloadSceneAsync(i);
        public static AsyncOperation UnloadSceneAsync(int i, UnloadSceneOptions o) => SceneManager.UnloadSceneAsync(GetSceneByBuildIndex(i), o);
        public static AsyncOperation UnloadSceneAsync(string n, UnloadSceneOptions o) => SceneManager.UnloadSceneAsync(UnidroidScenes.GetSceneByName(n), o);
        public static AsyncOperation UnloadSceneAsync(Scene s, UnloadSceneOptions o) => SceneManager.UnloadSceneAsync(s, o);
#pragma warning disable CS0618
        public static bool UnloadScene(int i) => SceneManager.UnloadScene(GetSceneByBuildIndex(i));
#pragma warning restore CS0618

        public static int get_sceneCountInBuildSettings() => Paths.Count;
        public static string GetScenePathByBuildIndex(int i) => i >= 0 && i < Paths.Count ? Paths[i] : "";
        public static int GetBuildIndexByScenePath(string path)
        {
            var p = PcFiles.Slashes(path ?? "");
            for (int i = 0; i < Paths.Count; i++)
                if (Paths[i].Equals(p, StringComparison.OrdinalIgnoreCase) || Paths[i].Equals("Assets/" + p + ".unity", StringComparison.OrdinalIgnoreCase)) return i;
            return p.IndexOf('/') < 0 && p.Length > 0 ? UnidroidScenes.IndexOf(p) : -1;
        }
        public static bool CanStreamedLevelBeLoaded(int i) => i >= 0 && i < Paths.Count;
        public static bool CanStreamedLevelBeLoaded(string n) => UnidroidScenes.IndexOf(n ?? "") >= 0 || Application.CanStreamedLevelBeLoaded(n);

        static Scene Now { get { return SceneManager.GetActiveScene(); } }
        public static int get_levelCount() => Paths.Count;
        public static int get_loadedLevel() { var s = Now; return UnidroidScenes.get_buildIndex(ref s); }
        public static string get_loadedLevelName() { var s = Now; return UnidroidScenes.get_name(ref s); }
        public static void LoadLevel(int i) => LoadScene(i);
        /// <summary>The game's own version number (Android would answer with this app's).</summary>
        public static string version => known ?? (known = File.Exists(Path.Combine(UnidroidEnv.M.bundles, "game.txt")) ? File.ReadAllText(Path.Combine(UnidroidEnv.M.bundles, "game.txt")) : Application.version);
        static string known;

        public static void LoadLevel(string n) => UnidroidScenes.LoadScene(n);
        public static void LoadLevelAdditive(int i) => LoadScene(i, LoadSceneMode.Additive);
        public static void LoadLevelAdditive(string n) => UnidroidScenes.LoadScene(n, LoadSceneMode.Additive);
        public static AsyncOperation LoadLevelAsync(int i) => LoadSceneAsync(i);
        public static AsyncOperation LoadLevelAsync(string n) => UnidroidScenes.LoadSceneAsync(n);
        public static AsyncOperation LoadLevelAdditiveAsync(int i) => LoadSceneAsync(i, LoadSceneMode.Additive);
        public static AsyncOperation LoadLevelAdditiveAsync(string n) => UnidroidScenes.LoadSceneAsync(n, LoadSceneMode.Additive);
        public static bool UnloadLevel(int i) => UnloadScene(i);
    }

    /// <summary>
    /// What the phone can do with this game. Its compute programs were made for Direct3D and aren't translated, so the
    /// answer has to be no: Unity's packages and careful games have another way then, and fail in the middle of it otherwise.
    /// </summary>
    public static class PcDevice
    {
        public static bool supportsComputeShaders => false;
        public static bool supportsAsyncCompute => false;
    }

    /// <summary>
    /// The machine a game's own code runs on: the Windows PC it was built for. Its button names, key pictures, folders and
    /// layouts are the ones for Windows; asked for Android's, a PC copy has nothing. Unity's packages for text fields, input
    /// and drawing keep the true answer, because they deal with the phone itself.
    /// </summary>
    public static class PcMachine
    {
        public static RuntimePlatform get_platform() => RuntimePlatform.WindowsPlayer;
        public static bool get_isMobilePlatform() => false;
        public static bool get_isConsolePlatform() => false;
        public static DeviceType get_deviceType() => DeviceType.Desktop;
        public static OperatingSystemFamily get_operatingSystemFamily() => OperatingSystemFamily.Windows;
        public static string get_operatingSystem() => "Windows 10  (10.0.19045) 64bit";

        /// <summary>Whether this DLL gets that answer: everything of the game's, and Unity's packages that only look for the game's files.</summary>
        internal static bool Tells(string dll) => dll == "Unity.Addressables" || dll == "Unity.ResourceManager" || dll == "Unity.Localization" ||
            !dll.StartsWith("Unity.") && !dll.StartsWith("UnityEngine.") && !dll.StartsWith("TextMeshPro");
    }

    /// <summary>Points a game DLL's calls at the classes above.</summary>
    public static class PcCalls
    {
        static readonly Dictionary<string, Type> standIns = new Dictionary<string, Type>
        {
            ["UnityEngine.SceneManagement.SceneManager"] = typeof(PcScenes), ["UnityEngine.SceneManagement.SceneUtility"] = typeof(PcScenes), ["UnityEngine.Application"] = typeof(PcScenes),
            ["System.Environment"] = typeof(PcSystem), ["System.IO.Path"] = typeof(PcSystem), ["System.Diagnostics.Process"] = typeof(PcSystem),
            ["UnityEngine.Resources"] = typeof(PcResources), ["UnityEngine.SystemInfo"] = typeof(PcDevice), ["UnityEngine.Input"] = typeof(PcKeys), ["UnityEngine.Font"] = typeof(PcFonts), ["System.Text.Encoding"] = typeof(PcEncodings), ["System.Runtime.InteropServices.Marshal"] = typeof(PcMemory),
        };
        static readonly HashSet<string> mine = new HashSet<string>(standIns.Values.Distinct().SelectMany(t => t.GetMethods(BindingFlags.Public | BindingFlags.Static | BindingFlags.DeclaredOnly).Select(f =>
            t.Name + "." + f.Name + "(" + string.Join(",", f.GetParameters().Select(p => p.ParameterType.FullName.Replace('+', '/'))) + ")")));

        /// <summary>Functions that take a path: how it's written there, and in how many of the first strings.</summary>
        static string Kind(MethodReference f, out int paths)
        {
            paths = 1; var n = f.Name; bool made = n == ".ctor";
            switch (f.DeclaringType.FullName)
            {
                case "System.IO.File": if (n == "Copy" || n == "Move") paths = 2; if (n == "Replace") paths = 3; return "Local";
                case "System.IO.Directory": if (n == "Move") paths = 2; return "Local";
                case "System.IO.FileStream": case "System.IO.StreamReader": case "System.IO.StreamWriter": case "System.Xml.XmlTextReader": case "System.Xml.XmlTextWriter": return made ? "Local" : null;
                case "System.IO.FileInfo": if (n == "Replace") paths = 2; return made || n == "CopyTo" || n == "MoveTo" || n == "Replace" ? "Local" : null;
                case "System.IO.DirectoryInfo": return made || n == "MoveTo" || n == "CreateSubdirectory" ? n == "CreateSubdirectory" ? "Slashes" : "Local" : null;
                case "System.IO.FileSystemWatcher": return made || n == "set_Path" ? "Local" : null;
                case "System.IO.Path": if (n == "GetRelativePath") paths = 2; return n.StartsWith("Get") || n == "ChangeExtension" || n == "HasExtension" || n == "IsPathRooted" ? "Slashes" : null;
                case "System.IO.Compression.ZipFile": if (n == "ExtractToDirectory" || n == "CreateFromDirectory") paths = 2; return "Local";
                case "System.Xml.XmlDocument": case "System.Xml.Linq.XDocument": case "System.Xml.Linq.XElement": return n == "Load" || n == "Save" ? "Local" : null;
                case "System.Xml.XmlReader": case "System.Xml.XmlWriter": return n == "Create" ? "Local" : null;
                case "System.Type": return n == "GetType" || n == "ReflectionOnlyGetType" ? "TypeName" : null;
                case "System.Reflection.Assembly": return n == "GetType" ? "TypeName" : n.StartsWith("Load") && n != "LoadFile" && n != "LoadFrom" && n != "LoadModule" || n == "ReflectionOnlyLoad" ? "AssemblyName" : null;
                case "System.AppDomain": return n == "Load" || n.StartsWith("CreateInstance") && !n.Contains("From") ? "AssemblyName" : null;
                case "System.Activator": return n == "CreateInstance" ? "AssemblyName" : null;
                case "System.Reflection.AssemblyName": return made ? "AssemblyName" : null;
                case "UnityEngine.AssetBundle": return n == "LoadFromFile" || n == "LoadFromFileAsync" || n == "CreateFromFile" ? "Local" : null;
                case "UnityEngine.Networking.UnityWebRequest": return made || n == "Get" || n == "Head" || n == "GetTexture" || n == "GetAssetBundle" || n == "GetAudioClip" || n == "set_url" ? "Url" : null;
                case "UnityEngine.Networking.UnityWebRequestTexture": case "UnityEngine.Networking.UnityWebRequestMultimedia": case "UnityEngine.Networking.UnityWebRequestAssetBundle": return n.StartsWith("Get") ? "Url" : null;
                case "UnityEngine.WWW": return made || n == "LoadFromCacheOrDownload" ? "Url" : null;
                case "UnityEngine.Video.VideoPlayer": return n == "set_url" ? "Video" : null;
                case "UnityEngine.TextCore.LowLevel.FontEngine": return n == "TryGetSystemFontReference" || n == "LoadFontFace" && f.Parameters.Count(p => Text(p.ParameterType)) == 2 ? "Family" : null;
                default: return null;
            }
        }
        /// <summary>
        /// In a DLL of the game that reads the touchscreen through the Input System package, or the mouse. A game that knows both was
        /// played with the mouse on a PC, which has no touchscreen: with one, it takes a path nobody tried there and clicks go nowhere.
        /// The rewritten DLLs are kept for the next start, so the notes are in there.
        /// </summary>
        internal const string ReadsTouch = "Unidroid.Bridged.ReadsTouch", ReadsMouse = "Unidroid.Bridged.ReadsMouse";
        const Mono.Cecil.TypeAttributes Hidden = Mono.Cecil.TypeAttributes.NotPublic | Mono.Cecil.TypeAttributes.Abstract | Mono.Cecil.TypeAttributes.Sealed | Mono.Cecil.TypeAttributes.BeforeFieldInit;
        static Type StandIn(MethodReference f) => !f.HasThis && standIns.TryGetValue(f.DeclaringType.FullName, out var t) &&
            mine.Contains(t.Name + "." + f.Name + "(" + string.Join(",", f.Parameters.Select(p => p.ParameterType.FullName)) + ")") ? t : null;
        /// <summary>Which argument is the checksum of an asset bundle, -1 for none. The bundles are the game's, made fit for the phone, so the sum in the game's catalogue can't be right.</summary>
        static int Checksum(MethodReference f)
        {
            var t = f.DeclaringType.FullName;
            if (!(t == "UnityEngine.AssetBundle" && (f.Name.StartsWith("LoadFrom") || f.Name.StartsWith("CreateFrom")) || t == "UnityEngine.WWW" && f.Name == "LoadFromCacheOrDownload" ||
                (t == "UnityEngine.Networking.UnityWebRequestAssetBundle" || t == "UnityEngine.Networking.UnityWebRequest") && f.Name.StartsWith("GetAssetBundle") || t == "UnityEngine.Networking.DownloadHandlerAssetBundle" && f.Name == ".ctor")) return -1;
            var numbers = f.Parameters.Where(p => p.ParameterType.MetadataType == MetadataType.UInt32).ToList();   // LoadFromStream has the size of its buffer behind it, a download the version in front
            return numbers.Count == 0 ? -1 : (t == "UnityEngine.AssetBundle" ? numbers[0] : numbers[numbers.Count - 1]).Index;
        }
        /// <summary>Functions of an object whose answer is another one here: a function of ours that takes the object.</summary>
        static string Result(MethodReference f)
        {
            if (!f.HasThis || f.Parameters.Count != 0) return null;
            if (f.DeclaringType.FullName == "UnityEngine.Video.VideoPlayer") return PcVideo.StandIn(f.Name);
            switch (f.DeclaringType.FullName + "." + f.Name)
            {
                case "UnityEngine.ResourceRequest.get_asset": return "PcResources.Asset";
                case "System.Diagnostics.Process.Start": return "PcSystem.Started";
                case "System.Diagnostics.Process.WaitForExit": return "PcSystem.Waited";
                case "System.Diagnostics.Process.get_HasExited": return "PcSystem.Exited";
                case "System.Diagnostics.Process.get_ExitCode": return "PcSystem.ExitCode";
                case "System.Reflection.Assembly.get_FullName": case "System.Reflection.AssemblyName.get_FullName": return "PcNames.FullName";
                case "System.Reflection.AssemblyName.get_Name": return "PcNames.Name";
                case "System.Reflection.Assembly.GetReferencedAssemblies": return "PcNames.GetReferencedAssemblies";
                case "System.Type.get_AssemblyQualifiedName": return "PcNames.AssemblyQualifiedName";
                default: return null;
            }
        }
        /// <summary>AddComponent&lt;T&gt;() and AddComponent(type)</summary>
        static bool Adds(MethodReference f) => f.Name == "AddComponent" && f.HasThis && f.DeclaringType.FullName == "UnityEngine.GameObject" &&
            (f.Parameters.Count == 0 && f.HasGenericParameters || f.Parameters.Count == 1 && f.Parameters[0].ParameterType.FullName == "System.Type");
        /// <summary>clip.SetCurve(path, type, property, curve)</summary>
        static bool Curves(MethodReference f) => f.Name == "SetCurve" && f.HasThis && f.Parameters.Count == 4 && f.DeclaringType.FullName == "UnityEngine.AnimationClip";
        static bool Text(TypeReference t) => t.MetadataType == MetadataType.String;

        public static int Apply(ModuleDefinition m, Func<string, TypeReference> own)
        {
            int n = 0; bool walk = false, machine = PcMachine.Tells(m.Assembly.Name.Name);
            if (!m.Assembly.Name.Name.StartsWith("Unity.") && m.GetTypeReferences().Any(t => t.FullName == "UnityEngine.InputSystem.Touchscreen" || t.Namespace == "UnityEngine.InputSystem.EnhancedTouch"))
            { m.Types.Add(new TypeDefinition("Unidroid.Bridged", "ReadsTouch", Hidden, m.TypeSystem.Object)); n++; }
            if (!m.Assembly.Name.Name.StartsWith("Unity.") && m.GetTypeReferences().Any(t => t.FullName == "UnityEngine.InputSystem.Mouse"))
            { m.Types.Add(new TypeDefinition("Unidroid.Bridged", "ReadsMouse", Hidden, m.TypeSystem.Object)); n++; }
            if (!m.Assembly.Name.Name.StartsWith("Unity.")) n += Listens(m, own);
            foreach (var r in m.GetMemberReferences())
            {
                if (!(r is MethodReference f)) continue;
                // (a reference with a type parameter is read anew at every use, so those are changed where they are used)
                if (machine && f.Parameters.Count == 0 && !f.HasThis && (f.DeclaringType.FullName == "UnityEngine.Application" || f.DeclaringType.FullName == "UnityEngine.SystemInfo") && typeof(PcMachine).GetMethod(f.Name) != null) { f.DeclaringType = own("PcMachine"); n++; }
                else if (StandIn(f) is Type stand) { if (f.HasGenericParameters) walk = true; else { f.DeclaringType = own(stand.Name); n++; } }
                else if (!walk) walk = Result(f) != null || Adds(f) || Curves(f) || Checksum(f) >= 0 || f.Parameters.Any(p => Text(p.ParameterType)) && Kind(f, out _) != null;
            }
            if (!walk) return n;
            TypeDefinition holder = null; var made = new Dictionary<string, MethodDefinition>();
            foreach (var t in m.GetTypes().ToList())
                foreach (var body in t.Methods.Where(x => x.HasBody).Select(x => x.Body))
                    foreach (var i in body.Instructions)
                    {
                        if (i.Operand is GenericInstanceMethod add && Adds(add.ElementMethod))
                        {
                            var by = new MethodReference("AddComponent", m.TypeSystem.Void, own("PcScripts")); var kind0 = new GenericParameter("T", by); by.GenericParameters.Add(kind0); by.ReturnType = kind0;
                            by.Parameters.Add(new ParameterDefinition(add.DeclaringType)); var one = new GenericInstanceMethod(by); one.GenericArguments.Add(add.GenericArguments[0]);
                            i.OpCode = OpCodes.Call; i.Operand = one; n++; continue;
                        }
                        if (i.Operand is GenericInstanceMethod g) { if (StandIn(g.ElementMethod) is Type stand) { g.ElementMethod.DeclaringType = own(stand.Name); n++; } continue; }
                        if (i.OpCode != OpCodes.Call && i.OpCode != OpCodes.Callvirt && i.OpCode != OpCodes.Newobj || !(i.Operand is MethodReference f)) continue;
                        if (Result(f) is string answer)
                        {
                            var by = new MethodReference(answer.Split('.')[1], f.ReturnType, own(answer.Split('.')[0])); by.Parameters.Add(new ParameterDefinition(f.DeclaringType));
                            i.OpCode = OpCodes.Call; i.Operand = by; n++; continue;
                        }
                        if (Adds(f))
                        {
                            var by = new MethodReference("AddComponent", f.ReturnType, own("PcScripts")); by.Parameters.Add(new ParameterDefinition(f.DeclaringType)); by.Parameters.Add(new ParameterDefinition(f.Parameters[0].ParameterType));
                            i.OpCode = OpCodes.Call; i.Operand = by; n++; continue;
                        }
                        if (Curves(f))
                        {
                            var by = new MethodReference("SetCurve", f.ReturnType, own("PcScripts")); by.Parameters.Add(new ParameterDefinition(f.DeclaringType)); foreach (var p in f.Parameters) by.Parameters.Add(new ParameterDefinition(p.ParameterType));
                            i.OpCode = OpCodes.Call; i.Operand = by; n++; continue;
                        }
                        if (f.Name == ".ctor" && i.OpCode != OpCodes.Newobj) continue;   // a class of the game built on one of these
                        var kind = Kind(f, out var paths);
                        if ((kind == null || !f.Parameters.Any(p => Text(p.ParameterType))) && Checksum(f) < 0) continue;
                        if (!made.TryGetValue(f.FullName, out var w))
                        {
                            if (holder == null) holder = new TypeDefinition("Unidroid.Bridged", "PcPaths", Hidden, m.TypeSystem.Object);
                            made[f.FullName] = w = Wrapped(m, f, i.OpCode, kind, paths, made.Count, own);
                            holder.Methods.Add(w);
                        }
                        i.OpCode = OpCodes.Call; i.Operand = w; n++;
                    }
            if (holder != null) m.Types.Add(holder);
            return n;
        }

        /// <summary>Where the game looks at a key, the left mouse button or a finger through the Input System, it tells PcKeys first.</summary>
        static int Listens(ModuleDefinition m, Func<string, TypeReference> own)
        {
            const string at = "UnityEngine.InputSystem."; int n = 0;
            if (!m.GetTypeReferences().Any(t => t.FullName == at + "Keyboard")) return 0;
            MethodReference To(string name, params TypeReference[] with) { var f = new MethodReference(name, m.TypeSystem.Void, own("PcKeys")); foreach (var p in with) f.Parameters.Add(new ParameterDefinition(p)); return f; }
            foreach (var t in m.GetTypes())
                foreach (var body in t.Methods.Where(x => x.HasBody).Select(x => x.Body))
                {
                    int before = n; var il = body.GetILProcessor();
                    foreach (var i in body.Instructions.ToList())
                    {
                        if (i.OpCode != OpCodes.Call && i.OpCode != OpCodes.Callvirt || !(i.Operand is MethodReference f) || !f.DeclaringType.FullName.StartsWith(at)) continue;
                        var type = f.DeclaringType.FullName.Substring(at.Length);
                        if (type == "Keyboard" && f.Name.StartsWith("get_") && f.Name.EndsWith("Key") && f.Parameters.Count == 0)
                        { il.InsertBefore(i, il.Create(OpCodes.Ldstr, f.Name.Substring(4, f.Name.Length - 7))); il.InsertBefore(i, il.Create(OpCodes.Call, To("Asked", m.TypeSystem.String))); n++; }
                        else if (type == "Keyboard" && f.Name == "get_Item" && f.Parameters.Count == 1 && f.Parameters[0].ParameterType.FullName == at + "Key")
                        { il.InsertBefore(i, il.Create(OpCodes.Dup)); il.InsertBefore(i, il.Create(OpCodes.Call, To("Asked", m.TypeSystem.Int32))); n++; }
                        else if (type == "Mouse" && f.Name == "get_leftButton" || type == "Pointer" && f.Name == "get_press" || type == "Touchscreen" && (f.Name == "get_primaryTouch" || f.Name == "get_touches"))
                        { il.InsertBefore(i, il.Create(OpCodes.Call, To("Clicks"))); n++; }
                        else if (type == "Mouse" && (f.Name == "get_rightButton" || f.Name == "get_scroll"))
                        { il.InsertBefore(i, il.Create(OpCodes.Call, To(f.Name == "get_scroll" ? "Turned" : "Right"))); n++; }
                    }
                    // the way to a jump's goal may be too long for the short kind now
                    if (n > before) foreach (var i in body.Instructions) if (i.OpCode.OperandType == OperandType.ShortInlineBrTarget) i.OpCode = Far[i.OpCode.Code];
                }
            return n;
        }
        static readonly Dictionary<Code, OpCode> Far = new Dictionary<Code, OpCode>
        {
            [Code.Br_S] = OpCodes.Br, [Code.Brfalse_S] = OpCodes.Brfalse, [Code.Brtrue_S] = OpCodes.Brtrue, [Code.Beq_S] = OpCodes.Beq, [Code.Bge_S] = OpCodes.Bge, [Code.Bgt_S] = OpCodes.Bgt, [Code.Ble_S] = OpCodes.Ble, [Code.Blt_S] = OpCodes.Blt,
            [Code.Bne_Un_S] = OpCodes.Bne_Un, [Code.Bge_Un_S] = OpCodes.Bge_Un, [Code.Bgt_Un_S] = OpCodes.Bgt_Un, [Code.Ble_Un_S] = OpCodes.Ble_Un, [Code.Blt_Un_S] = OpCodes.Blt_Un, [Code.Leave_S] = OpCodes.Leave,
        };

        /// <summary>The same call with its paths put right. It stays a call of the original, so the engine's patcher treats it like any other.</summary>
        static MethodDefinition Wrapped(ModuleDefinition m, MethodReference f, OpCode call, string kind, int paths, int number, Func<string, TypeReference> own)
        {
            bool created = call == OpCodes.Newobj;
            var w = new MethodDefinition((created ? "New" + f.DeclaringType.Name : f.Name) + number, Mono.Cecil.MethodAttributes.Assembly | Mono.Cecil.MethodAttributes.Static | Mono.Cecil.MethodAttributes.HideBySig, created ? f.DeclaringType : f.ReturnType);
            var il = w.Body.GetILProcessor();
            if (f.HasThis && !created) { w.Parameters.Add(new ParameterDefinition("self", Mono.Cecil.ParameterAttributes.None, f.DeclaringType)); il.Emit(OpCodes.Ldarg_0); }
            int sum = Checksum(f);
            foreach (var p in f.Parameters)
            {
                var a = new ParameterDefinition("a" + w.Parameters.Count, Mono.Cecil.ParameterAttributes.None, p.ParameterType); w.Parameters.Add(a);
                if (p.Index == sum) { il.Emit(OpCodes.Ldc_I4_0); continue; }
                il.Emit(OpCodes.Ldarg, a);
                if (kind == null || !Text(p.ParameterType) || paths-- <= 0) continue;
                var fix = new MethodReference(kind, m.TypeSystem.String, own(kind == "Family" ? "PcFonts" : kind.EndsWith("Name") ? "PcNames" : "PcFiles")); fix.Parameters.Add(new ParameterDefinition(m.TypeSystem.String));
                il.Emit(OpCodes.Call, fix);
            }
            // Three functions the engine's patcher gets wrong: it never recognises a FileStream, and after the first use of
            // File.Exists or Directory.Exists in a DLL it takes that one for both.
            var type = f.DeclaringType.FullName;
            if (type == "System.IO.File" && f.Name == "Exists") f = Engine(m, "UnidroidFiles", "Exists", f);
            else if (type == "System.IO.Directory" && f.Name == "Exists") f = Engine(m, "UnidroidDirectories", "Exists", f);
            else if (created && type == "System.IO.FileStream" && openings.Contains(string.Join(",", f.Parameters.Select(p => p.ParameterType.FullName)))) { f = Engine(m, "UnidroidFiles", "Create", f); call = OpCodes.Call; }
            il.Emit(call, f); il.Emit(OpCodes.Ret);
            return w;
        }
        static readonly HashSet<string> openings = new HashSet<string>(typeof(UnidroidFiles).GetMethods().Where(x => x.Name == "Create").Select(x => string.Join(",", x.GetParameters().Select(p => p.ParameterType.FullName))));

        /// <summary>The engine's own stand-in for a function.</summary>
        static MethodReference Engine(ModuleDefinition m, string type, string name, MethodReference like)
        {
            var home = m.AssemblyReferences.FirstOrDefault(a => a.Name == "Unidroid.Runtime");
            if (home == null) m.AssemblyReferences.Add(home = new AssemblyNameReference("Unidroid.Runtime", new Version(0, 0, 0, 0)));
            var f = new MethodReference(name, like.Name == ".ctor" ? like.DeclaringType : like.ReturnType, new TypeReference("Unidroid", type, m, home));
            foreach (var p in like.Parameters) f.Parameters.Add(new ParameterDefinition(p.ParameterType));
            return f;
        }
    }
}
