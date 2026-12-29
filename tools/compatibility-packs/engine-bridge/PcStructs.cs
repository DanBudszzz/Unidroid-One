using System.Collections.Generic;
using System.Linq;
using Mono.Cecil;
using Mono.Cecil.Cil;

namespace Unidroid.Compat.EngineBridge
{
    /// <summary>
    /// "new S(...)" of a struct starts from zeros in .NET. The interpreter hands the constructor whatever was in that memory
    /// before. Most constructors set every field, so nobody notices; one that doesn't leaves an old number where, say, an
    /// object should be, and the first look at that object takes the whole app with it (Naninovel's AsyncToken). So such a
    /// constructor clears its struct first.
    /// </summary>
    public static class PcStructs
    {
        /// <summary>How many constructors now clear their struct.</summary>
        public static int Apply(ModuleDefinition m)
        {
            int n = 0;
            foreach (var t in m.GetTypes())
            {
                if (!t.IsValueType || t.IsEnum || !t.HasMethods) continue;
                foreach (var f in t.Methods)
                {
                    if (!f.IsConstructor || f.IsStatic || !f.HasBody || Whole(t, f)) continue;
                    var code = f.Body.Instructions; TypeReference self = t;
                    if (t.HasGenericParameters) { var g = new GenericInstanceType(t); foreach (var p in t.GenericParameters) g.GenericArguments.Add(p); self = g; }
                    code.Insert(0, Instruction.Create(OpCodes.Ldarg_0)); code.Insert(1, Instruction.Create(OpCodes.Initobj, self)); n++;
                }
            }
            return n;
        }
        /// <summary>Does every way through the constructor certainly set all fields? Only what comes before the first fork is looked at.</summary>
        static bool Whole(TypeDefinition t, MethodDefinition f)
        {
            var open = new HashSet<string>(t.Fields.Where(x => !x.IsStatic).Select(x => x.Name));
            // (fields that share their place, as in a union, are all set with the widest one: clearing them costs nothing that matters)
            foreach (var i in f.Body.Instructions)
            {
                if (open.Count == 0) return true;
                switch (i.OpCode.Code)
                {
                    case Code.Stfld: { var to = (FieldReference)i.Operand; if (to.DeclaringType.GetElementType() == t && Mine(i)) open.Remove(to.Name); break; }
                    case Code.Initobj: if (i.Previous?.OpCode.Code == Code.Ldarg_0) return true; break;
                    case Code.Stobj: if (((TypeReference)i.Operand).GetElementType() == t) return true; break;
                    case Code.Call: { var to = (MethodReference)i.Operand; if (to.Name == ".ctor" && to.DeclaringType.GetElementType() == t) return true; break; }   // this(...): that one is looked at itself
                }
                if (i.OpCode.FlowControl == FlowControl.Branch || i.OpCode.FlowControl == FlowControl.Cond_Branch || i.OpCode.FlowControl == FlowControl.Return || i.OpCode.FlowControl == FlowControl.Throw) break;
            }
            return open.Count == 0;
        }
        /// <summary>Is it a field of the struct under construction, and not of another one of its kind? Such code loads another address.</summary>
        static bool Mine(Instruction store)
        {
            for (var i = store.Previous; i != null; i = i.Previous)
                if (i.OpCode.Code == Code.Stfld || i.OpCode.Code == Code.Ldloca || i.OpCode.Code == Code.Ldloca_S || i.OpCode.Code == Code.Ldarga || i.OpCode.Code == Code.Ldarga_S) return i.OpCode.Code == Code.Stfld;
            return true;
        }
    }
}
