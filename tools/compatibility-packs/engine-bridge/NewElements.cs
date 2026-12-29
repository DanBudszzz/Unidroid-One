using System;
using System.Collections.Generic;
using System.Globalization;
using System.Linq;
using System.Reflection;
using System.Text;
using UnityEngine;
using UnityEngine.UIElements;

namespace Unidroid.Compat.EngineBridge
{
    /// <summary>
    /// The elements of a UI Toolkit menu are made by name. The engine finds its own; this adds a game's: those with a
    /// "factory" class (until Unity 2023, looked for only in DLLs the engine was built with), those marked [UxmlElement]
    /// (since then), and Unity's newer ones the bridge has copied because a menu asks for them.
    /// </summary>
    static class NewElements
    {
        const BindingFlags Any = BindingFlags.Public | BindingFlags.NonPublic | BindingFlags.Static | BindingFlags.Instance;

        internal static void Start(IEnumerable<Assembly> code)
        {
            var registry = typeof(VisualElement).Assembly.GetType("UnityEngine.UIElements.VisualElementFactoryRegistry");
            var add = registry?.GetMethod("RegisterFactory", Any); if (add == null) return;
            var known = (Dictionary<string, List<IUxmlFactory>>)registry.GetProperty("factories", Any).GetValue(null);
            var made = new List<string>();
            void Add(string name, Func<IUxmlFactory> make)
            {
                try { if (known.ContainsKey(name)) return; add.Invoke(null, new object[] { make() }); made.Add(name.Substring(name.LastIndexOf('.') + 1)); }
                catch (Exception e) { Debug.LogWarning("[Unidroid] engine bridge: menu element " + name + ": " + (e.InnerException ?? e).Message); }
            }
            foreach (var a in code)
            {
                if (a == null || !PcNames.GetReferencedAssemblies(a).Any(r => r.Name == "UnityEngine.UIElementsModule")) continue;
                Type[] types; try { types = a.GetTypes(); } catch (ReflectionTypeLoadException e) { types = e.Types.Where(t => t != null).ToArray(); }
                foreach (var t in types)
                {
                    if (t.IsAbstract || t.IsInterface || t.ContainsGenericParameters) continue;
                    if (typeof(IUxmlFactory).IsAssignableFrom(t))
                    {
                        IUxmlFactory f = null; try { f = (IUxmlFactory)Activator.CreateInstance(t); } catch { }
                        if (f != null) Add(f.uxmlQualifiedName, () => f);
                    }
                    else if (typeof(VisualElement).IsAssignableFrom(t) && t.GetNestedType("UxmlSerializedData", Any) is Type data) Add(t.FullName.Replace('+', '.'), () => new Maker(t, data));
                }
            }
            if (made.Count > 0) Debug.Log("[Unidroid] engine bridge: " + made.Count + " menu elements added: " + string.Join(", ", made.Take(20)));
        }

        /// <summary>Makes an element of the newer kind: its attributes go through the class Unity generated to carry them.</summary>
        sealed class Maker : IUxmlFactory
        {
            readonly Type type, data; List<(FieldInfo value, FieldInfo set, string name)> fields;
            public Maker(Type type, Type data) { this.type = type; this.data = data; }

            public string uxmlName => type.Name;
            public string uxmlNamespace => type.Namespace ?? "";
            public string uxmlQualifiedName => type.FullName.Replace('+', '.');
            public bool canHaveAnyAttribute => true;
            public IEnumerable<UxmlAttributeDescription> uxmlAttributesDescription => new UxmlAttributeDescription[0];
            public IEnumerable<UxmlChildElementDescription> uxmlChildElementsDescription => new UxmlChildElementDescription[0];
            public string substituteForTypeName => "";
            public string substituteForTypeNamespace => "";
            public string substituteForTypeQualifiedName => "";
            public bool AcceptsAttributeBag(IUxmlAttributes bag, CreationContext cc) => true;

            public VisualElement Create(IUxmlAttributes bag, CreationContext cc)
            {
                var e = (VisualElement)Activator.CreateInstance(type);
                new VisualElement.UxmlTraits().Init(e, bag, cc);   // name, tooltip, picking mode ...: what every element has
                object values = null;
                foreach (var (value, set, name) in fields ?? (fields = Fields()))
                {
                    if (!bag.TryGetAttributeValue(name, out var text) || !Read(text, value.FieldType, out var v)) continue;
                    if (values == null) values = Activator.CreateInstance(data);
                    value.SetValue(values, v); set.SetValue(values, Enum.ToObject(set.FieldType, 1));   // "given in the menu"
                }
                if (values != null)
                    try { data.GetMethod("Deserialize", new[] { typeof(object) }).Invoke(values, new object[] { e }); }
                    catch (TargetInvocationException x) { Debug.LogException(x.InnerException); }
                return e;
            }

            List<(FieldInfo, FieldInfo, string)> Fields()
            {
                const string mark = "_UxmlAttributeFlags"; var all = new List<(FieldInfo, FieldInfo, string)>();
                for (var t = data; t != null && t != typeof(object) && t.GetField("name" + mark, Any | BindingFlags.DeclaredOnly) == null; t = t.BaseType)
                    foreach (var f in t.GetFields(Any | BindingFlags.DeclaredOnly))
                        if (!f.IsStatic && t.GetField(f.Name + mark, Any | BindingFlags.DeclaredOnly) is FieldInfo set) all.Add((f, set, Dashed(f.Name)));
                return all;
            }
        }

        /// <summary>lowValue -> low-value, as Unity writes attributes.</summary>
        static string Dashed(string field)
        {
            var s = new StringBuilder();
            for (int i = 0; i < field.Length; i++)
            {
                char c = field[i];
                if (char.IsUpper(c) && s.Length > 0 && (!char.IsUpper(field[i - 1]) || i + 1 < field.Length && char.IsLower(field[i + 1]))) s.Append('-');
                if (c != '_') s.Append(char.ToLowerInvariant(c));
            }
            return s.ToString();
        }

        static bool Read(string s, Type t, out object v)
        {
            v = null; var plain = CultureInfo.InvariantCulture;
            try
            {
                if (t == typeof(string)) v = s;
                else if (t.IsEnum) v = Enum.Parse(t, s, true);
                else if (t == typeof(bool)) v = bool.Parse(s);
                else if (t.IsPrimitive) v = Convert.ChangeType(s, t, plain);
                else if (t == typeof(Color)) { if (!ColorUtility.TryParseHtmlString(s, out var c)) { var p = s.Substring(s.IndexOf('(') + 1).TrimEnd(')').Split(',').Select(x => float.Parse(x, plain)).ToArray(); c = new Color(p[0], p[1], p[2], p.Length > 3 ? p[3] : 1); } v = c; }
                else if (t == typeof(Vector2)) { var p = s.Split(',').Select(x => float.Parse(x, plain)).ToArray(); v = new Vector2(p[0], p[1]); }
                else if (t == typeof(Vector3)) { var p = s.Split(',').Select(x => float.Parse(x, plain)).ToArray(); v = new Vector3(p[0], p[1], p[2]); }
            }
            catch (Exception) { }
            return v != null;
        }
    }
}
