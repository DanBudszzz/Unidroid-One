using System;
using System.Collections.Generic;
using System.Linq;
using Mono.Cecil;

namespace Unidroid
{
    /// <summary>Compatibility repairs for known CatSystem metadata layouts, before Assembly.Load.</summary>
    public static class CatSystemCompatibility
    {
        public static bool RepairMultiValue(ModuleDefinition module)
        {
            if (module.Assembly.Name.Name != "CatSystem.UnityUtility") return false;
            var type = module.GetType("MultiValue");
            if (type == null || !type.IsExplicitLayout) return false;
            var fields = type.Fields.Where(f => !f.IsStatic).ToDictionary(f => f.Name);
            var numeric = new Dictionary<string, string>
            {
                { "type", "MultiValue/ValueType" }, { "boolValue", "System.Boolean" },
                { "intValue", "System.Int32" }, { "floatValue", "System.Single" },
            };
            var referenceNames = new[] { "stringValue", "intArray", "floatArray", "stringArray", "stringDictionary", "multiDictionary" };
            if (fields.Count != numeric.Count + referenceNames.Length
                || numeric.Any(p => !fields.ContainsKey(p.Key) || fields[p.Key].FieldType.FullName != p.Value
                    || fields[p.Key].Offset != (p.Key == "type" ? 0 : 4))
                || referenceNames.Any(n => !fields.ContainsKey(n) || fields[n].FieldType.IsValueType
                    || (fields[n].Offset != 4 && fields[n].Offset != 8))
                || (type.ClassSize > 0 && type.ClassSize < 16))
                throw new NotSupportedException("Unrecognized CatSystem MultiValue layout; refusing an unsafe automatic repair");
            if (referenceNames.All(n => fields[n].Offset == 8)) return false;
            // The PC class overlaps primitive values and object references at byte 4. Keep the
            // numeric union intact and give the reference union its own aligned 64-bit slot.
            // CatSystem's setters and Copy choose fields by the existing type discriminator.
            foreach (var name in referenceNames) fields[name].Offset = 8;
            return true;
        }
    }
}
