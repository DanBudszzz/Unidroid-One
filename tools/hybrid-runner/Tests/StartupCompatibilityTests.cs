using System;
using System.IO;
using System.Linq;
using System.Reflection;
using System.Text;
using Mono.Cecil;
using Mono.Cecil.Cil;
using Unidroid;

// Compile against the real patcher; these stand-ins are only its runtime hooks
// and redirects, so the test can execute emitted IL without starting Unity.
namespace Unidroid
{
    public static class UnidroidHooks
    {
        public const int Capacity = 1000000;
        public static bool[] Active = new bool[Capacity];
        public static bool Run(int id, object self, object[] args, out object result) { result = null; return false; }
    }
    public class UnidroidBundles { }
    public class UnidroidInput { }
    public class UnidroidInterop { }
    public class UnidroidMaterials { }
    public class UnidroidPaths { public static string get_dataPath() => "game-data"; }
    public class UnidroidResources { }
    public class UnidroidScenes { }
    public class UnidroidScreen { }
    public class UnidroidFiles { }
    public class UnidroidDirectories { }
    public class UnidroidWebRequests { }
}

class StartupCompatibilityTests
{
    static void Check(bool ok, string message) { if (!ok) throw new Exception(message); }
    static byte[] Bytes(ModuleDefinition m) { using (var s = new MemoryStream()) { m.Write(s); return s.ToArray(); } }

    static byte[] Fixture()
    {
        using (var m = ModuleDefinition.CreateModule("HookFixture", ModuleKind.Dll))
        {
            var core = (AssemblyNameReference)m.TypeSystem.CoreLibrary;
            core.Name = "netstandard"; core.Version = new Version(2, 1, 0, 0);
            core.PublicKeyToken = new byte[] { 0xcc, 0x7b, 0x13, 0xff, 0xcd, 0x2d, 0xdd, 0x51 };
            m.AssemblyReferences.Add(new AssemblyNameReference("UnityEngine.CoreModule", new Version(0, 0, 0, 0)));
            var t = new TypeDefinition("Probe", "Hooks", Mono.Cecil.TypeAttributes.Public | Mono.Cecil.TypeAttributes.Class, m.TypeSystem.Object);
            m.Types.Add(t);
            var method = new MethodDefinition("AddOne", Mono.Cecil.MethodAttributes.Public | Mono.Cecil.MethodAttributes.Static, m.TypeSystem.Int32);
            method.Parameters.Add(new ParameterDefinition(m.TypeSystem.Int32)); t.Methods.Add(method);
            var il = method.Body.GetILProcessor(); il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Ldc_I4_1); il.Emit(OpCodes.Add); il.Emit(OpCodes.Ret);
            return Bytes(m);
        }
    }

    static int WrongScopes(byte[] bytes)
    {
        using (var m = ModuleDefinition.ReadModule(new MemoryStream(bytes)))
            return m.GetTypeReferences().Count(t => t.Namespace == "System" && t.Scope.Name.StartsWith("UnityEngine"));
    }

    static void Main(string[] args)
    {
        string managed = args[0]; bool original = args.Contains("--original");
        AssemblyPatcher.EngineTypeHome = name => null;
        // IL2CPP and Mono decode lazy metadata at different times. Force the
        // primitive cache to exist before facade removal, as in the phone DLLs.
        using (var m = ModuleDefinition.ReadModule(new MemoryStream(Fixture())))
        {
            var cachedObject = m.TypeSystem.Object;
            AssemblyPatcher.RetargetNetstandard(m, managed);
            var method = m.GetType("Probe.Hooks").Methods.Single();
            typeof(AssemblyPatcher).GetMethod("InjectHook", BindingFlags.Static | BindingFlags.NonPublic).Invoke(null,
                new object[] { m, method, 0,
                    m.ImportReference(typeof(UnidroidHooks).GetField("Active")),
                    m.ImportReference(typeof(UnidroidHooks).GetMethod("Run")) });
            int wrong = WrongScopes(Bytes(m));
            if (original) { Check(wrong > 0, "Detached primitive scope was not reproduced"); Console.WriteLine("PASS: detached primitive scope reproduces the phone's System.Object/UnityEngine.CoreModule corruption"); return; }
            Check(wrong == 0, "Cached primitive scope remained detached");
        }
        var samples = new[] { "UniTask.dll", "MessagePack.dll", "Assembly-CSharp.dll", "protobuf-net.dll", "System.Runtime.CompilerServices.Unsafe.dll" };
        int corrupt = 0;
        foreach (var name in samples)
        {
            AssemblyPatcher.NextHookId = 0; AssemblyPatcher.HookMap.Clear();
            var report = new AssemblyPatcher.Report();
            var patched = AssemblyPatcher.Patch(File.ReadAllBytes(Path.Combine(managed, name)), new string[0], report, managed, true);
            int wrong = WrongScopes(patched); corrupt += wrong;
            if (!original)
            {
                Check(wrong == 0, name + " contains corrupt framework scopes");
                using (var m = ModuleDefinition.ReadModule(new MemoryStream(patched)))
                {
                    Check(!m.AssemblyReferences.Any(r => r.Name == "netstandard" || r.Name == "System.Runtime"), name + " retains unused facades");
                    foreach (var tr in m.GetTypeReferences().Where(t => t.Scope is AssemblyNameReference))
                        Check(m.AssemblyReferences.Contains((AssemblyNameReference)tr.Scope), name + " has a detached assembly reference");
                }
            }
            Console.WriteLine(name + ": " + report.Hooked + " hooks; invalid framework scopes=" + wrong);
        }

        AssemblyPatcher.NextHookId = 0;
        var fixture = AssemblyPatcher.Patch(Fixture(), new string[0], new AssemblyPatcher.Report(), managed, true);
        Check(WrongScopes(fixture) == 0, "Fixture scope corruption");
        var methodInfo = Assembly.Load(fixture).GetType("Probe.Hooks").GetMethod("AddOne");
        Check((int)methodInfo.Invoke(null, new object[] { 41 }) == 42, "Injected method failed with inactive hooks");
        UnidroidHooks.Active[0] = true;
        Check((int)methodInfo.Invoke(null, new object[] { 41 }) == 42, "Injected method failed with active hook and boxed arguments");
        Console.WriteLine("PASS: emitted hooked IL executes with hooks inactive and active");

        UnidroidEncoding.Initialize(); UnidroidEncoding.Initialize();
        byte[] japanese = { 0x93, 0xfa, 0x96, 0x7b, 0x8c, 0xea };
        foreach (var name in new[] { "shift_jis", "SHIFT-JIS", "sjis", "ms_kanji", "windows-31j", "cp932", "ms932", "932" })
        {
            var e = Encoding.GetEncoding(name); Check(e.GetString(japanese) == "日本語", name + " decode");
            Check(e.GetBytes("日本語").SequenceEqual(japanese), name + " encode");
        }
        var decoder = Encoding.GetEncoding(932).GetDecoder(); var chars = new char[1];
        Check(decoder.GetChars(new byte[] { 0x93 }, 0, 1, chars, 0, false) == 0, "Split multibyte prefix");
        Check(decoder.GetChars(new byte[] { 0xfa }, 0, 1, chars, 0, true) == 1 && chars[0] == '日', "Split multibyte suffix");
        Check(Encoding.GetEncoding("utf-8").CodePage == 65001, "Provider interfered with UTF-8");
        Console.WriteLine("PASS: CP932 Japanese round trip, aliases, split characters, UTF-8 and idempotent registration");
    }
}
