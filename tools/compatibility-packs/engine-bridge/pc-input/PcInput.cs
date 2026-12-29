using System;
using System.Collections.Generic;
using UnityEngine;
using UnityEngine.InputSystem;
using UnityEngine.InputSystem.LowLevel;
using UnityEngine.InputSystem.Utilities;
using UnityEngine.SceneManagement;

namespace Unidroid.Compat
{
    /// <summary>
    /// Keyboard and mouse for games on Unity's Input System package. They are simply there on a PC and games use them without
    /// asking; on Android this engine reports no mouse at all to that package, only to the old Input class. So the game gets
    /// a mouse that repeats what the old class says, where a finger is a mouse too, as in games on the old one.
    /// It is a library of its own because it can only be loaded where that package is.
    /// </summary>
    public static class PcInput
    {
        static bool touch;          // the game deals with fingers itself
        static Vector3 last; static int buttons, frame = -1; static bool finger, looked;
        static int[] codes; static Func<int> tapped; static Action<string> heard; static bool[] down;   // by the package's numbers for keys: the old class' numbers

        /// <summary>Called by the bridge before the first scene. [keys]: the old class' number of each key of the package; [tap]: the key a tap stands for right now, 0 for none. [hears]: is told what the game waits for.</summary>
        public static void Start(bool readsTouch, int[] keys, Func<int> tap, Action<string> hears)
        {
            touch = readsTouch; codes = keys; tapped = tap; heard = hears; down = new bool[keys.Length];
            Devices();
            if (Keyboard.current == null) InputSystem.AddDevice("Keyboard", "Keyboard");
            last = Input.mousePosition;
            InputSystem.onBeforeUpdate += Repeat;
            SceneManager.sceneLoaded += Look;
            Debug.Log("[Unidroid] engine bridge: the Input System has a keyboard and a mouse; " + (touch ? "the game handles touches itself" : "touches move the mouse"));
        }

        /// <summary>Without a touchscreen in the list the game sees one pointer, as on a PC, and each tap counts once.</summary>
        static void Devices()
        {
            var settings = InputSystem.settings;
            if (!touch && settings.supportedDevices.Count == 0) settings.supportedDevices = new ReadOnlyArray<string>(new[] { "Keyboard", "Mouse", "Gamepad", "Joystick" });
            else if (touch && settings.supportedDevices.Count == 4) settings.supportedDevices = new ReadOnlyArray<string>(new string[0]);
            if (Mouse.current == null) InputSystem.AddDevice("Mouse", "Mouse");
        }

        static void Look(Scene scene, LoadSceneMode mode) { looked = false; Look(); }

        /// <summary>
        /// Sticks and buttons drawn on the screen need several fingers. Unity's own have a common class; for all others there is only
        /// what people call them: Joystick, FixedJoystick, VirtualJoystick, TouchPad, ... on something that can be pressed or dragged.
        /// </summary>
        static void Look()
        {
            if (touch) return;
            foreach (MonoBehaviour b in UnityEngine.Object.FindObjectsOfType(typeof(MonoBehaviour)))
            {
                if (b == null || !b.isActiveAndEnabled) continue;
                var type = b.GetType();
                if (!Unitys(type) && !(Named(type) && Handles(type))) continue;
                touch = true; Devices();
                Debug.Log("[Unidroid] engine bridge: this game has touch controls of its own: " + type.Name);
                return;
            }
        }
        // by name: Unity's build cuts the class out of games that don't use it
        static bool Unitys(Type t) { for (; t != null; t = t.BaseType) if (t.FullName == "UnityEngine.InputSystem.OnScreen.OnScreenControl") return true; return false; }
        static bool Named(Type t)
        {
            for (; t != null && t != typeof(MonoBehaviour); t = t.BaseType)
                foreach (var w in new[] { "joystick", "touch", "dpad", "analogstick", "onscreen", "virtualbutton" }) if (t.Name.IndexOf(w, StringComparison.OrdinalIgnoreCase) >= 0) return true;
            return false;
        }
        static bool Handles(Type t)
        {
            foreach (var i in t.GetInterfaces()) if (i.Name == "IDragHandler" || i.Name == "IPointerDownHandler") return true;
            return false;
        }

        static readonly List<Key> held = new List<Key>();
        /// <summary>Keys of a keyboard, a gamepad app or Unidroid's own on the screen: the engine tells the old class only.</summary>
        static void Keys()
        {
            int tap = tapped(); bool any = Input.anyKey || tap != 0;
            if (!any && held.Count == 0) return;
            bool changed = false; held.Clear();
            for (int k = 1; k < codes.Length; k++)
            {
                bool now = any && codes[k] != 0 && (codes[k] == tap || Input.GetKey((KeyCode)codes[k]));
                changed |= now != down[k]; down[k] = now;
                if (now) held.Add((Key)k);
            }
            var keyboard = Keyboard.current;
            if (changed && keyboard != null) InputSystem.QueueStateEvent(keyboard, State());
        }

        /// <summary>One bit for each key, set by hand: a build without unused code often lacks the package's own ways to do it.</summary>
        static unsafe KeyboardState State()
        {
            var state = new KeyboardState(); var bits = (byte*)&state;
            foreach (var key in held) if ((int)key >> 3 < sizeof(KeyboardState)) bits[(int)key >> 3] |= (byte)(1 << ((int)key & 7));
            return state;
        }

        /// <summary>
        /// Games of the newer kind don't ask about keys, they have a list of actions with keys to them. Unity's own list for menus
        /// is in nearly every game whether it is used or not, so only its two keys that do something everywhere count.
        /// </summary>
        static void Actions()
        {
            foreach (var action in InputSystem.ListEnabledActions())
            {
                var list = action.actionMap; bool menus = list != null && list.name == "UI";
                foreach (var key in action.bindings.ToArray()) { var path = key.effectivePath; if (!menus || path == "*/{Cancel}" || path == "*/{Submit}") heard(path); }
            }
        }

        static void Repeat()
        {
            if (frame == Time.frameCount) return;
            frame = Time.frameCount;
            Keys();
            if (heard != null && frame % 300 == 60) try { Actions(); } catch (Exception e) { heard = null; Debug.Log("[Unidroid] engine bridge: this Input System doesn't say what the game waits for: " + e.Message); }
            bool fingers = Input.touchCount > 0;
            if (!looked && Input.touchCount > 1) { looked = true; Look(); }   // a mouse has only one: maybe the controls came after the scene
            if (touch && (fingers || finger)) { finger = fingers; last = Input.mousePosition; return; }
            var at = Input.mousePosition; int now = 0;
            for (int b = 0; b < 5; b++) if (Input.GetMouseButton(b) || Input.GetMouseButtonDown(b)) now |= 1 << b;
            var wheel = Input.mouseScrollDelta;
            var moved = fingers && !finger ? Vector3.zero : at - last;   // a finger comes down somewhere else, a mouse never does
            bool same = at == last && now == buttons && wheel == Vector2.zero;
            finger = fingers; last = at; buttons = now;
            var mouse = Mouse.current;
            if (same || mouse == null) return;
            InputSystem.QueueStateEvent(mouse, new MouseState { position = at, delta = moved, scroll = wheel * 120, buttons = (ushort)now });
        }
    }
}
