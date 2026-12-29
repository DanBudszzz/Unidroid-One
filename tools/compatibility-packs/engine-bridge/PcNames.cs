using System;
using System.Collections.Concurrent;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Reflection;
using System.Text;

namespace Unidroid.Compat.EngineBridge
{
    /// <summary>
    /// The engine only binds scripts in DLLs whose names it knew when it was built, so many of a game's DLLs have another name
    /// here. Code that looks a class up by its written name, or asks a DLL for its name, still deals in the PC's names.
    /// </summary>
    public static class PcNames
    {
        static Dictionary<string, string> here, there;
        static readonly ConcurrentDictionary<string, string> types = new ConcurrentDictionary<string, string>(), back = new ConcurrentDictionary<string, string>();

        static Dictionary<string, string> Here { get { if (here == null) Read(); return here; } }
        static Dictionary<string, string> There { get { if (there == null) Read(); return there; } }
        static void Read()
        {
            var a = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase); var b = new Dictionary<string, string>(StringComparer.Ordinal);
            foreach (var r in UnidroidEnv.M?.assemblyRenames ?? new List<string>()) { var p = r.Split('='); if (p.Length == 2) { a[p[0]] = p[1]; b[p[1]] = p[0]; } }
            there = b; here = a;
        }

        /// <summary>Exchanges the DLL names in "Class, DLL, Version=..." and in the class names between its brackets.</summary>
        static string Exchange(string s, Dictionary<string, string> names, bool first)
        {
            if (string.IsNullOrEmpty(s) || names.Count == 0 || !first && s.IndexOf(',') < 0) return s;
            StringBuilder made = null; int copied = 0;
            for (int i = first ? 0 : s.IndexOf(','); i >= 0 && i < s.Length;)
            {
                int from = first ? 0 : i + 1; first = false;
                while (from < s.Length && s[from] == ' ') from++;
                int to = from; while (to < s.Length && s[to] != ',' && s[to] != ']' && s[to] != '[') to++;
                int end = to; while (end > from && s[end - 1] == ' ') end--;
                if (end > from && names.TryGetValue(s.Substring(from, end - from), out var name))
                {
                    if (made == null) made = new StringBuilder(s.Length + 32);
                    made.Append(s, copied, from - copied).Append(name); copied = end;
                }
                i = s.IndexOf(',', Math.Min(to, s.Length));
            }
            return made == null ? s : made.Append(s, copied, s.Length - copied).ToString();
        }

        /// <summary>A class name as code or data of the game has it, for this engine.</summary>
        public static string TypeName(string s) => s == null ? null : types.GetOrAdd(s, x => Exchange(x, Here, false));
        /// <summary>A DLL's name, with or without its version.</summary>
        public static string AssemblyName(string s) => Exchange(s, Here, true);

        public static string FullName(Assembly a) => Exchange(a.FullName, There, true);
        public static string FullName(AssemblyName a) => Exchange(a.FullName, There, true);
        public static string Name(AssemblyName a) => Exchange(a.Name, There, true);
        /// <summary>
        /// Which DLLs a DLL uses. The engine loads each of them to answer and throws an error when one isn't on the phone;
        /// then its file tells. The Input System asks this of every DLL when a game starts.
        /// </summary>
        public static AssemblyName[] GetReferencedAssemblies(Assembly a)
        {
            try { return a.GetReferencedAssemblies(); }
            catch (Exception e) when (e is DllNotFoundException || e is IOException || e is TypeLoadException || e is BadImageFormatException) { return used.GetOrAdd(a.GetName().Name, Used); }
        }
        static readonly ConcurrentDictionary<string, AssemblyName[]> used = new ConcurrentDictionary<string, AssemblyName[]>();
        static AssemblyName[] Used(string name)
        {
            var f = Path.Combine(UnidroidEnv.M.gameData, "Managed", (There.TryGetValue(name, out var before) ? before : name) + ".dll");
            try
            {
                if (!File.Exists(f)) return new AssemblyName[0];
                using (var m = Mono.Cecil.ModuleDefinition.ReadModule(f)) return m.AssemblyReferences.Select(r => new AssemblyName(AssemblyName(r.Name)) { Version = r.Version }).ToArray();
            }
            catch (Exception e) when (e is IOException || e is BadImageFormatException || e is UnauthorizedAccessException) { return new AssemblyName[0]; }
        }
        public static string AssemblyQualifiedName(Type t) { var s = t.AssemblyQualifiedName; return s == null ? null : back.GetOrAdd(s, x => Exchange(x, There, false)); }
    }
}
