// The few engine and runner names the module needs, so its real code runs on a PC.
using System; using System.IO; using System.Security.Cryptography;
namespace UnityEngine {
  public class TextAsset { public string text; public byte[] bytes; }
  public static class Resources { public static T Load<T>(string p) where T : class => null; public static void UnloadAsset(object o) { } }
  public static class Application { public static string unityVersion = "", buildGUID = ""; }
  public static class Debug { public static void Log(object o) { } public static void LogWarning(object o) { } }
}
namespace Unidroid.Compat.EngineBridge {
  static class GameStart { public static System.Reflection.Assembly Generated; public static void Register() { } }
  static class PcWatch { public static void Start(string folder) { } }
  static class PcFiles { public static void Start() { } }
  static class PcEncodings { public static void Register() { } }
  // what fits a DLL to the phone needs the engine; probe/ tests it there
  static class PcCalls { public static int Apply(Mono.Cecil.ModuleDefinition m, Func<string, Mono.Cecil.TypeReference> own) => 0; }
  // looks functions up in the phone's own .NET, so it can only be tried there
  static class PcInherited { public static int Apply(Mono.Cecil.ModuleDefinition m) => 0; }
  // machine code for loops goes through a call only the engine's own .NET has; checked on the phone instead
  static class PcLoop { public static void Start(string where) { } }
  static class PcLibraries { public static Mono.Cecil.TypeReference Kind(Mono.Cecil.ModuleDefinition m, out Mono.Cecil.MethodReference call) => throw new NotSupportedException(); public static int Apply(Mono.Cecil.ModuleDefinition m, Func<string, Mono.Cecil.TypeReference> own, out System.Collections.Generic.List<string> libraries) { libraries = new System.Collections.Generic.List<string>(); return 0; } }
}
namespace Unidroid {
  public interface ICompatibilityModule { void Initialize(); byte[] RewriteAssembly(string assemblyName, byte[] original); }
  public static class UnidroidEnv { public class Manifest { public string gameData, bundles = ""; public System.Collections.Generic.List<string> assemblyRenames; } public static Manifest M; public static string FilePath; }
  public static class UnidroidCompatibility { public class Pack { public string dir; } public static Pack[] Packs = new Pack[0]; public static string Fingerprint = "test"; public static string Hash(byte[] b) { using (var s = SHA256.Create()) return BitConverter.ToString(s.ComputeHash(b)).Replace("-", "").ToLowerInvariant(); } }
}
