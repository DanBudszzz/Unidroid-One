using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Reflection;
using System.Text;
using Mono.Cecil;
using Mono.Cecil.Cil;
using Unidroid;

// Unity's native JSON entry points are unavailable in a host test. Only this
// serialization boundary is substituted; pack/rule/module code is production.
namespace UnityEngine
{
    public static class JsonUtility
    {
        public static T FromJson<T>(string text) => new System.Web.Script.Serialization.JavaScriptSerializer().Deserialize<T>(text);
        public static void FromJsonOverwrite(string text, object value)
        {
            var serializer = new System.Web.Script.Serialization.JavaScriptSerializer();
            var fields = serializer.Deserialize<Dictionary<string, object>>(text);
            var parsed = serializer.Deserialize(text, value.GetType());
            foreach (var field in value.GetType().GetFields())
                if (fields.ContainsKey(field.Name)) field.SetValue(value, field.GetValue(parsed));
        }
        public static string ToJson(object value) => new System.Web.Script.Serialization.JavaScriptSerializer().Serialize(value);
    }
    public static class Application { public static string unityVersion = "2021.3.29f1"; }
    public static class Debug { public static void Log(string message) { } }
}
namespace Unidroid
{
    public static class UnidroidEnv
    {
        public class Manifest { public string gameData; }
        public static Manifest M; public static string FilePath;
    }
    public static class UnidroidPatches { public static string Dir => Path.Combine(Path.GetDirectoryName(UnidroidEnv.FilePath), "patches"); }
}

class CompatibilityPackTests
{
    static void Check(bool result, string message) { if (!result) throw new Exception(message); }
    static void Reject(Action action)
    {
        try { action(); } catch (InvalidDataException) { return; } catch (NotSupportedException) { return; }
        throw new Exception("Invalid pack or rule was accepted");
    }
    static byte[] Fixture()
    {
        using (var m = ModuleDefinition.CreateModule("ProbeLib", ModuleKind.Dll))
        {
            var type = new TypeDefinition("Probe", "Value", Mono.Cecil.TypeAttributes.Public, m.TypeSystem.Object); m.Types.Add(type);
            var method = new MethodDefinition("Read", Mono.Cecil.MethodAttributes.Public | Mono.Cecil.MethodAttributes.Static, m.TypeSystem.Int32); type.Methods.Add(method);
            var il = method.Body.GetILProcessor(); il.Emit(OpCodes.Ldc_I4_5); il.Emit(OpCodes.Ret);
            using (var stream = new MemoryStream()) { m.Write(stream); return stream.ToArray(); }
        }
    }
    static void Main(string[] args)
    {
        var root = Path.GetFullPath(args[0]); Directory.CreateDirectory(root);
        int value = int.Parse(args[2]); string alias = args[3];
        var game = Path.Combine(root, "game_Data"); Directory.CreateDirectory(game); File.WriteAllText(Path.Combine(game, "globalgamemanagers"), "game fingerprint");
        UnidroidEnv.M = new UnidroidEnv.Manifest { gameData = game };
        UnidroidEnv.FilePath = Path.Combine(root, "Unidroid/native/probe/runner.json"); Directory.CreateDirectory(Path.GetDirectoryName(UnidroidEnv.FilePath));
        var packDir = Path.Combine(UnidroidCompatibility.GlobalDirectory, "probe"); Directory.CreateDirectory(packDir);
        var originalPath = Path.Combine(root, "ProbeLib.dll"); if (!File.Exists(originalPath)) File.WriteAllBytes(originalPath, Fixture());
        var original = File.ReadAllBytes(originalPath);
        var recipe = new UnidroidAssemblyRules.Recipe { schemaVersion = 1 };
        var rule = new UnidroidAssemblyRules.Rule { assembly = "ProbeLib", sha256 = UnidroidCompatibility.Hash(original), op = "returnConstant", method = "System.Int32 Probe.Value::Read()", valueType = "int32", value = value.ToString(), expectedMatches = 1 };
        recipe.rules.Add(rule);
        File.WriteAllText(Path.Combine(packDir, "prepare.json"), UnityEngine.JsonUtility.ToJson(recipe));
        File.Copy(args[1], Path.Combine(packDir, "Unidroid.Compat.Japanese.dll"), true);
        var meta = new UnidroidCompatibility.Meta { schemaVersion = 2, patchApi = 2, enabled = true, id = "probe", version = value.ToString(), target = new UnidroidCompatibility.Target { unity = "2021.3.29f1" } };
        meta.requires.AddRange(new[] { "patch.api/2", "preload.rules/1", "modules.managed/1" });
        foreach (var name in new[] { "prepare.json", "Unidroid.Compat.Japanese.dll" }) meta.files.Add(new UnidroidCompatibility.Payload { path = name, sha256 = UnidroidCompatibility.HashFile(Path.Combine(packDir, name)) });
        meta.modules.Add(new UnidroidCompatibility.Module { file = "Unidroid.Compat.Japanese.dll", assembly = "Unidroid.Compat.Japanese", type = "Unidroid.Compat.Japanese.Aliases" });
        Action save = () => File.WriteAllText(Path.Combine(packDir, "patch.json"), UnityEngine.JsonUtility.ToJson(meta)); save();
        var originals = new Dictionary<string, byte[]> { { originalPath, original } };
        UnidroidEncoding.Initialize(); // forces the same I18N AOT dependencies used by the foundation
        UnidroidCompatibility.Prepare(originals);
        var output = UnidroidCompatibility.Rewrite("ProbeLib", original);
        var result = Assembly.Load(output).GetType("Probe.Value").GetMethod("Read").Invoke(null, null);
        Check((int)result == value, "Independent preparation rule did not change the game method");
        Check(Encoding.GetEncoding(alias).GetString(new byte[] { 0x93, 0xfa }) == "日", "Independent module did not register its encoding alias");
        Check(File.ReadAllBytes(originalPath).SequenceEqual(original), "Original game assembly changed");
        var selected = UnidroidCompatibility.Packs.ToList();
        Reject(() => UnidroidAssemblyRules.Validate(selected, new Dictionary<string, byte[]> { { originalPath, new byte[] { 0 } } }));
        rule.expectedMatches = 2; File.WriteAllText(Path.Combine(packDir, "prepare.json"), UnityEngine.JsonUtility.ToJson(recipe));
        Reject(() => UnidroidAssemblyRules.Apply(selected, "ProbeLib", original)); // changed payload
        selected[0].meta.files.Single(f => f.path == "prepare.json").sha256 = UnidroidCompatibility.HashFile(Path.Combine(packDir, "prepare.json"));
        Reject(() => UnidroidAssemblyRules.Apply(selected, "ProbeLib", original)); // valid payload, wrong count
        Reject(() => UnidroidCompatibility.Resolve(new[] { packDir }, "2021.3.29f1", "")); // changed payload
        Reject(() => UnidroidCompatibility.PayloadPath(packDir, "../outside"));
        rule.expectedMatches = 1; File.WriteAllText(Path.Combine(packDir, "prepare.json"), UnityEngine.JsonUtility.ToJson(recipe));
        meta.requires.Add("unsupported/999"); save(); Reject(() => UnidroidCompatibility.Resolve(new[] { packDir }, "2021.3.29f1", ""));
        meta.requires.Remove("unsupported/999"); meta.dependencies.Add(new UnidroidCompatibility.Dependency { id = "probe", version = meta.version }); save();
        Reject(() => UnidroidCompatibility.Resolve(new[] { packDir }, "2021.3.29f1", ""));
        meta.dependencies.Clear(); save();
        Check(UnidroidCompatibility.Resolve(new[] { packDir }, "2022.3.62f1", "").Count == 0, "Pack applied to wrong Unity version");
        // Mirror Unity's absent-field defaults, independent of the host JSON
        // substitute's constructor behavior. No code/dependencies is valid.
        meta.modules = null; meta.requires = null; meta.conflicts = null; meta.dependencies = null; save();
        Check(UnidroidCompatibility.Resolve(new[] { packDir }, "2021.3.29f1", "").Single().meta.modules.Count == 0, "Optional null lists rejected");
        File.WriteAllText(Path.Combine(packDir, "patch.json"), "{\"name\":\"Legacy Lua\",\"enabled\":true}");
        Check(UnidroidCompatibility.Resolve(new[] { packDir }, "2021.3.29f1", "").Count == 0, "Legacy Lua metadata treated as API 2");
        Console.WriteLine("PASS: module + pre-load recipe " + value + "; original preserved; fingerprint, checksum, match count, traversal, capability, cycle and target validation");
    }
}
