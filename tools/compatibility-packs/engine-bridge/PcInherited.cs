using System;
using System.Collections.Generic;
using System.Linq;
using System.Reflection;
using Mono.Cecil;

namespace Unidroid.Compat.EngineBridge
{
    /// <summary>
    /// A DLL may call a function "of TypeInfo" that TypeInfo only inherits from Type (libraries made for .NET Core do, such as
    /// protobuf-net). .NET looks for it in the classes above; the interpreter only in the class that is named, and the game
    /// stops with "MethodNotFind". So such a call names the class the function is really in.
    /// </summary>
    public static class PcInherited
    {
        const BindingFlags Own = BindingFlags.Public | BindingFlags.NonPublic | BindingFlags.Instance | BindingFlags.Static | BindingFlags.DeclaredOnly;
        static readonly Dictionary<string, Type> types = new Dictionary<string, Type>();
        static readonly Dictionary<Type, HashSet<string>> functions = new Dictionary<Type, HashSet<string>>();

        static Type Find(string name)
        {
            if (types.TryGetValue(name, out var t)) return t;
            foreach (var a in new[] { typeof(object).Assembly, typeof(Uri).Assembly, typeof(Enumerable).Assembly }) { t = a.GetType(name, false); if (t != null) break; }
            return types[name] = t;
        }
        static bool Declares(Type t, string function)
        {
            if (!functions.TryGetValue(t, out var f))
                try { functions[t] = f = new HashSet<string>(t.GetMethods(Own).Select(m => m.Name + "/" + m.GetParameters().Length + "/" + m.IsGenericMethodDefinition)); }
                catch (Exception) { functions[t] = f = null; }   // a class that can't be looked into is left alone
            return f == null || f.Contains(function);
        }

        /// <summary>How many calls now name another class.</summary>
        public static int Apply(ModuleDefinition m)
        {
            int n = 0;
            foreach (var r in m.GetMemberReferences().OfType<MethodReference>().ToList())
            {
                var d = r.DeclaringType;
                if (d is TypeSpecification || d is GenericParameter || d.IsNested || r.Name[0] == '.' || !d.Namespace.StartsWith("System", StringComparison.Ordinal)) continue;
                var t = Find(d.FullName);
                if (t == null || t.IsInterface) continue;
                var function = r.Name + "/" + r.Parameters.Count + "/" + r.HasGenericParameters;
                if (Declares(t, function)) continue;
                for (var b = t.BaseType; b != null && !b.IsGenericType; b = b.BaseType)
                {
                    if (!Declares(b, function)) continue;
                    r.DeclaringType = new TypeReference(b.Namespace, b.Name, m, Home(m, b)); n++; break;
                }
            }
            return n;
        }
        static IMetadataScope Home(ModuleDefinition m, Type t)
        {
            // by the library it is really in: the one the DLL calls its core may only pass on some of the classes
            var name = t.Assembly.GetName(); var there = m.AssemblyReferences.FirstOrDefault(a => a.Name == name.Name);
            if (there == null) m.AssemblyReferences.Add(there = new AssemblyNameReference(name.Name, name.Version) { PublicKeyToken = name.GetPublicKeyToken() });
            return there;
        }
    }
}
