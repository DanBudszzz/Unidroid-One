using System;
using System.Collections.Generic;
using System.Linq;
using UnityEngine;

namespace Unidroid.Compat.EngineBridge
{
    /// <summary>
    /// GameObject.AddComponent for the game's code. A script marked [RequireComponent(typeof(Other))] gets the other one
    /// added first, by the engine itself; but the engine only knows scripts it has met before, in a scene or by an earlier
    /// AddComponent. The game's scripts come as loaded DLLs, so one that is nowhere in the scene is left out, silently,
    /// and the first script finds nothing where it counts on something.
    /// </summary>
    public static class PcScripts
    {
        static readonly Dictionary<Type, Type[]> needs = new Dictionary<Type, Type[]>();
        static readonly Type[] none = new Type[0];

        public static T AddComponent<T>(GameObject to) where T : Component { Complete(to, typeof(T)); return to.AddComponent<T>(); }
        public static Component AddComponent(GameObject to, Type script) { Complete(to, script); return to.AddComponent(script); }

        static readonly HashSet<Type> met = new HashSet<Type>();
        /// <summary>
        /// An animation made by the game's code that changes a value of one of its scripts (Utage fades and colours its characters
        /// so). For a script the engine hasn't met it only says "The script class couldn't be found". One on an object that
        /// is never switched on is enough of a meeting.
        /// </summary>
        public static void SetCurve(AnimationClip clip, string path, Type type, string property, AnimationCurve curve)
        {
            if (type != null && !type.IsAbstract && typeof(MonoBehaviour).IsAssignableFrom(type) && met.Add(type))
                try { var o = new GameObject("[Unidroid] " + type.Name) { hideFlags = HideFlags.HideAndDontSave }; o.SetActive(false); o.AddComponent(type); UnityEngine.Object.Destroy(o); }
                catch (Exception e) { Debug.LogWarning("[Unidroid] " + type.FullName + " can't be animated: " + e.Message); }
            clip.SetCurve(path, type, property, curve);
        }

        static void Complete(GameObject to, Type script)
        {
            if (to == null || script == null) return;
            foreach (var other in Needs(script)) if (to.GetComponent(other) == null) AddComponent(to, other);
        }

        static Type[] Needs(Type script)
        {
            if (needs.TryGetValue(script, out var known)) return known;
            needs[script] = none;   // two scripts that need each other
            var found = new List<Type>();
            for (var t = script; t != null && t != typeof(MonoBehaviour) && t != typeof(Component); t = t.BaseType)
                foreach (RequireComponent mark in t.GetCustomAttributes(typeof(RequireComponent), false))
                    foreach (var other in new[] { mark.m_Type0, mark.m_Type1, mark.m_Type2 })
                        if (other != null && other != script && !other.IsAbstract && typeof(MonoBehaviour).IsAssignableFrom(other) && !found.Contains(other)) found.Add(other);
            return needs[script] = found.Count == 0 ? none : found.ToArray();
        }
    }
}
