using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using Mono.Cecil;
using Mono.Cecil.Cil;

namespace Unidroid.Compat.EngineBridge
{
    /// <summary>
    /// What is done differently for a game that stopped by itself before. The app works that out from what the engine was doing
    /// at that moment (player/Rescue.kt in the app) and writes it down as "ways.txt" beside the game's prepared files:
    ///   off=loops|twins|shaders|pipeline|preload      a helper of ours that is left out for this game
    ///   slow=Class::Function                          a loop that is read by the engine again instead of being machine code
    ///   left=DLL|Class|Function|kinds                 a function of the game that took the app with it: it does nothing now
    /// </summary>
    public static class PcWays
    {
        static readonly HashSet<string> off = new HashSet<string>(); static readonly List<string[]> left = new List<string[]>();
        public static readonly HashSet<string> Slow = new HashSet<string>();
        public static bool Off(string what) => off.Contains(what);
        public static int Left => left.Count;

        public static void Read(IEnumerable<string> lines)
        {
            off.Clear(); left.Clear(); Slow.Clear();
            foreach (var l in lines)
            {
                int k = l.IndexOf('='); if (k < 0) continue; var v = l.Substring(k + 1).Trim();
                switch (l.Substring(0, k)) { case "off": off.Add(v); break; case "slow": Slow.Add(v); break; case "left": { var p = v.Split('|'); if (p.Length == 4) left.Add(p); break; } }
            }
        }

        /// <summary>Takes the work out of the functions of one DLL that are to be left out; how many. [renamed]: what the engine calls the DLL.</summary>
        public static int Apply(ModuleDefinition m, string name, string renamed, Action<string> log)
        {
            int n = 0;
            foreach (var l in left)
            {
                var dll = l[0].EndsWith(".dll", StringComparison.OrdinalIgnoreCase) ? l[0].Substring(0, l[0].Length - 4) : l[0]; if (dll != name && dll != renamed) continue;
                var t = m.GetTypes().FirstOrDefault(x => x.FullName == l[1]); if (t == null) continue;
                foreach (var f in t.Methods) if (f.Name == l[2] && f.HasBody && Same(f, l[3])) { Empty(m, f); n++; log(name + ": left out because the game stopped there: " + f.FullName); }
            }
            return n;
        }

        /// <summary>The engine's numbers for kinds of values are those of .NET files, only without the mark for "by reference" and one of its own for lists.</summary>
        static bool Same(MethodDefinition f, string kinds)
        {
            var k = kinds.Length == 0 ? new string[0] : kinds.Split(','); if (k.Length != f.Parameters.Count) return false;
            for (int i = 0; i < k.Length; i++)
            {
                var p = f.Parameters[i].ParameterType; while (p is IModifierType x) p = x.ElementType;
                if (p is ByReferenceType || p is GenericParameter) continue;
                int is_ = int.Parse(k[i]), here = p is ArrayType a ? a.IsVector ? 0x1d : 0x14 : p is GenericInstanceType ? 0x15 : (int)p.MetadataType; if (is_ != here) return false;
            }
            return true;
        }

        static void Empty(ModuleDefinition m, MethodDefinition f)
        {
            f.Body = new MethodBody(f) { InitLocals = true }; var il = f.Body.GetILProcessor();
            var self = Self(f.DeclaringType);
            if (f.IsConstructor && !f.IsStatic && f.DeclaringType.IsValueType) { il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Initobj, self); }
            // "async": whoever waits for it would wait for ever, so it is said to be done
            var builder = f.Name == "MoveNext" && f.ReturnType.MetadataType == MetadataType.Void ? f.DeclaringType.Fields.FirstOrDefault(x => x.Name.EndsWith("__builder", StringComparison.Ordinal)) : null;
            if (builder != null)
            {
                var kind = builder.FieldType; var g = kind as GenericInstanceType; bool value = g != null && kind.Name.Contains("MethodBuilder`");
                var done = new MethodReference("SetResult", m.TypeSystem.Void, kind) { HasThis = true }; if (value) done.Parameters.Add(new ParameterDefinition(g.ElementType.GenericParameters[g.GenericArguments.Count - 1]));
                il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Ldflda, At(builder, self));
                if (value) Nothing(f, il, g.GenericArguments[g.GenericArguments.Count - 1]);
                il.Emit(kind.IsValueType ? OpCodes.Call : OpCodes.Callvirt, done);
            }
            foreach (var p in f.Parameters) if (p.ParameterType is ByReferenceType r && p.IsOut) { il.Emit(OpCodes.Ldarg, p); il.Emit(OpCodes.Initobj, r.ElementType); }
            if (f.ReturnType.MetadataType != MetadataType.Void) Nothing(f, il, f.ReturnType);
            il.Emit(OpCodes.Ret);
        }
        static void Nothing(MethodDefinition f, ILProcessor il, TypeReference t)
        {
            while (t is IModifierType x) t = x.ElementType;
            if (t is ByReferenceType) { il.Emit(OpCodes.Ldc_I4_0); il.Emit(OpCodes.Conv_U); return; }
            var v = new VariableDefinition(t); f.Body.Variables.Add(v); il.Emit(OpCodes.Ldloca, v); il.Emit(OpCodes.Initobj, t); il.Emit(OpCodes.Ldloc, v);
        }
        static TypeReference Self(TypeDefinition t) { if (!t.HasGenericParameters) return t; var g = new GenericInstanceType(t); foreach (var p in t.GenericParameters) g.GenericArguments.Add(p); return g; }
        static FieldReference At(FieldDefinition f, TypeReference self) => self is GenericInstanceType ? new FieldReference(f.Name, f.FieldType, self) : f;
    }
}
