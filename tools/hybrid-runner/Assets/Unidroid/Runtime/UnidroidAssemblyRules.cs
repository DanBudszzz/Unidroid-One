#if UNITY_EDITOR || UNIDROID_HYBRIDCLR
using System;
using System.Collections.Generic;
using System.Globalization;
using System.IO;
using System.Linq;
using System.Reflection;
using Mono.Cecil;
using Mono.Cecil.Cil;
using UnityEngine;

namespace Unidroid
{
    /// <summary>Small, deterministic pre-load transformations; never byte-offset guesses.</summary>
    public static class UnidroidAssemblyRules
    {
        [Serializable] public class Recipe { public int schemaVersion; public List<Rule> rules = new List<Rule>(); }
        [Serializable] public class Rule
        {
            public string assembly = "", sha256 = "", op = "", type = "", fromAssembly = "", toAssembly = "";
            public string method = "", fromMethod = "", toMethod = "", library = "", value = "", valueType = "";
            public int expectedMatches;
        }
        static IEnumerable<Rule> Rules(IEnumerable<UnidroidCompatibility.Pack> packs)
        {
            foreach (var pack in packs)
            {
                var path = Path.Combine(pack.dir, "prepare.json");
                if (!pack.meta.files.Any(f => f.path == "prepare.json")) continue;
                var recipe = JsonUtility.FromJson<Recipe>(System.Text.Encoding.UTF8.GetString(UnidroidCompatibility.ReadPayload(pack, "prepare.json")));
                if (recipe == null || recipe.schemaVersion != 1 || recipe.rules == null || recipe.rules.Count > 1000) throw new InvalidDataException("Unsupported preparation recipe: " + pack.meta.id);
                foreach (var rule in recipe.rules) yield return rule;
            }
        }
        public static void Validate(IEnumerable<UnidroidCompatibility.Pack> packs, Dictionary<string, byte[]> originals)
        {
            var byName = originals.ToDictionary(p => Path.GetFileNameWithoutExtension(p.Key), p => p.Value, StringComparer.Ordinal);
            foreach (var rule in Rules(packs))
            {
                if (rule.expectedMatches < 1 || rule.expectedMatches > 100000) throw new InvalidDataException("Preparation rule needs an expected match count");
                if (!byName.TryGetValue(rule.assembly, out var bytes) || UnidroidCompatibility.Hash(bytes) != rule.sha256)
                    throw new InvalidDataException("Preparation rule does not match the original game assembly: " + rule.assembly);
                if (!new[] { "retargetType", "replaceCall", "stubNativeLibrary", "returnConstant" }.Contains(rule.op))
                    throw new NotSupportedException("Unsupported preparation operation: " + rule.op);
            }
        }
        public static byte[] Apply(IEnumerable<UnidroidCompatibility.Pack> packs, string assemblyName, byte[] bytes)
        {
            var rules = Rules(packs).Where(r => r.assembly == assemblyName).ToList();
            if (rules.Count == 0) return bytes;
            if (rules.Any(r => r.sha256 != UnidroidCompatibility.Hash(bytes))) throw new InvalidDataException("Assembly changed before preparation rules");
            using (var module = ModuleDefinition.ReadModule(new MemoryStream(bytes)))
            {
                foreach (var rule in rules)
                {
                    int matches = ApplyRule(module, rule);
                    if (matches != rule.expectedMatches) throw new InvalidDataException($"Preparation {rule.op} for {assemblyName}: expected {rule.expectedMatches} matches, got {matches}");
                }
                using (var output = new MemoryStream()) { module.Write(output); return output.ToArray(); }
            }
        }
        static int ApplyRule(ModuleDefinition module, Rule rule)
        {
            int count = 0;
            if (rule.op == "retargetType")
            {
                var destination = module.AssemblyReferences.FirstOrDefault(a => a.Name == rule.toAssembly);
                if (destination == null) throw new InvalidDataException("Retarget destination must already be an assembly reference: " + rule.toAssembly);
                foreach (var type in module.GetTypeReferences().Where(t => t.FullName == rule.type && t.Scope.Name == rule.fromAssembly))
                { type.Scope = destination; count++; }
                return count;
            }
            MethodReference replacement = null;
            if (rule.op == "replaceCall")
            {
                var assembly = AppDomain.CurrentDomain.GetAssemblies().SingleOrDefault(a => a.GetName().Name == rule.toAssembly)
                    ?? throw new InvalidDataException("Replacement assembly is not available before game load: " + rule.toAssembly);
                foreach (var type in assembly.GetTypes())
                foreach (var method in type.GetMethods(BindingFlags.Public | BindingFlags.Static | BindingFlags.DeclaredOnly))
                {
                    if (method.IsGenericMethodDefinition) continue;
                    var imported = module.ImportReference(method);
                    if (imported.FullName == rule.toMethod) replacement = imported;
                }
                if (replacement == null) throw new InvalidDataException("Replacement static method not found: " + rule.toMethod);
            }
            foreach (var type in module.GetTypes())
            foreach (var method in type.Methods)
            {
                if (rule.op == "stubNativeLibrary" && method.IsPInvokeImpl && method.PInvokeInfo.Module.Name == rule.library)
                { AssemblyPatcher.StubBody(method); count++; }
                else if (rule.op == "returnConstant" && method.FullName == rule.method)
                { ReturnConstant(method, rule.valueType, rule.value); count++; }
                else if (rule.op == "replaceCall" && method.HasBody)
                foreach (var instruction in method.Body.Instructions)
                {
                    if (instruction.OpCode != OpCodes.Call || !(instruction.Operand is MethodReference original) || original.FullName != rule.fromMethod) continue;
                    if (original.HasThis || original.HasGenericParameters || original is GenericInstanceMethod || original.ReturnType.FullName != replacement.ReturnType.FullName ||
                        !original.Parameters.Select(p => p.ParameterType.FullName).SequenceEqual(replacement.Parameters.Select(p => p.ParameterType.FullName)))
                        throw new InvalidDataException("Replacement calls must have identical static signatures");
                    instruction.Operand = replacement; count++;
                }
            }
            return count;
        }
        static void ReturnConstant(MethodDefinition method, string kind, string value)
        {
            if (method.IsConstructor || method.IsAbstract || method.IsPInvokeImpl || !method.HasBody) throw new InvalidDataException("Unsupported constant-return method");
            var body = new Mono.Cecil.Cil.MethodBody(method); var il = body.GetILProcessor();
            switch (kind)
            {
                case "void": if (method.ReturnType.MetadataType != MetadataType.Void) throw new InvalidDataException("Expected void return"); break;
                case "string": if (method.ReturnType.FullName != "System.String") throw new InvalidDataException("Expected string return"); il.Emit(OpCodes.Ldstr, value); break;
                case "int32": if (method.ReturnType.FullName != "System.Int32") throw new InvalidDataException("Expected Int32 return"); il.Emit(OpCodes.Ldc_I4, int.Parse(value, CultureInfo.InvariantCulture)); break;
                case "boolean": if (method.ReturnType.FullName != "System.Boolean") throw new InvalidDataException("Expected Boolean return"); il.Emit(OpCodes.Ldc_I4, bool.Parse(value) ? 1 : 0); break;
                case "null": if (method.ReturnType.MetadataType == MetadataType.Void || method.ReturnType.IsValueType || method.ReturnType.IsGenericParameter || method.ReturnType.IsByReference || method.ReturnType.IsPointer || method.ReturnType.IsFunctionPointer) throw new InvalidDataException("Expected reference return"); il.Emit(OpCodes.Ldnull); break;
                default: throw new InvalidDataException("Unsupported constant return type");
            }
            il.Emit(OpCodes.Ret); method.Body = body;
        }
    }
}
#endif
