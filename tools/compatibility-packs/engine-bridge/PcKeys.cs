using System;
using System.Collections.Generic;
using UnityEngine;
using UnityEngine.EventSystems;

namespace Unidroid.Compat.EngineBridge
{
    /// <summary>
    /// Many visual novels go on with Space or Enter only. A phone has neither, so a tap presses the key the game is waiting
    /// for: one it has just asked about. Not if the game reads clicks or touches itself (it would go on twice), and not if
    /// the finger is on something that can be clicked. The game's calls to UnityEngine.Input come here.
    /// </summary>
    public static class PcKeys
    {
        const int Recent = 30;           // frames
        /// <summary>What "go on" is on a keyboard, the likeliest first; letters often are something else, so only without one of the others.</summary>
        static readonly KeyCode[] onward = { KeyCode.Space, KeyCode.Return, KeyCode.KeypadEnter, KeyCode.RightArrow, KeyCode.DownArrow }, letters = { KeyCode.Z, KeyCode.E, KeyCode.F, KeyCode.X };
        const float Wait = 0.35f;
        static readonly List<KeyCode> tries = new List<KeyCode>(); static int turn; static long before; static float check; static KeyCode works;
        static readonly string[] onwardButtons = { "Submit", "Continue", "Next", "Interact", "Action", "Use", "Jump" };
        static readonly Dictionary<KeyCode, int> asked = new Dictionary<KeyCode, int>();
        static readonly Dictionary<string, int> askedButtons = new Dictionary<string, int>();
        static readonly List<RaycastResult> hits = new List<RaycastResult>();
        static int frame = -1, clicksRead = -1000, pressed = -1000; static KeyCode key; static string button;
        static bool started; static Vector3 from; static float since; static bool told;
        internal static bool Off;

        public static bool GetKeyDown(KeyCode k) { Asks(k); return Input.GetKeyDown(k) || Now(k, 0); }
        public static bool GetKey(KeyCode k) { Asks(k); return Input.GetKey(k) || Now(k, 0); }
        public static bool GetKeyUp(KeyCode k) { Asks(k); return Input.GetKeyUp(k) || Now(k, 1); }
        public static bool GetKeyDown(string n) { var k = Named(n); Asks(k); return Input.GetKeyDown(n) || Now(k, 0); }
        public static bool GetKey(string n) { var k = Named(n); Asks(k); return Input.GetKey(n) || Now(k, 0); }
        public static bool GetKeyUp(string n) { var k = Named(n); Asks(k); return Input.GetKeyUp(n) || Now(k, 1); }
        public static bool GetButtonDown(string n) { Asks(n); return Input.GetButtonDown(n) || Now(n, 0); }
        public static bool GetButton(string n) { Asks(n); return Input.GetButton(n) || Now(n, 0); }
        public static bool GetButtonUp(string n) { Asks(n); return Input.GetButtonUp(n) || Now(n, 1); }

        public static bool GetMouseButtonDown(int b) { if (b == 0) clicksRead = Time.frameCount; else PcHeard.Mouse(b); return Input.GetMouseButtonDown(b); }
        public static bool GetMouseButtonUp(int b) { if (b == 0) clicksRead = Time.frameCount; else PcHeard.Mouse(b); return Input.GetMouseButtonUp(b); }
        public static bool GetMouseButton(int b) { if (b != 0) PcHeard.Mouse(b); return Input.GetMouseButton(b); }
        public static Vector2 get_mouseScrollDelta() { PcHeard.Wheel(); return Input.mouseScrollDelta; }
        public static float GetAxis(string n) { PcHeard.Axis(n); return Input.GetAxis(n); }
        public static float GetAxisRaw(string n) { PcHeard.Axis(n); return Input.GetAxisRaw(n); }
        public static int get_touchCount() { clicksRead = Time.frameCount; return Input.touchCount; }
        public static Touch[] get_touches() { clicksRead = Time.frameCount; return Input.touches; }

        // The Input System's keyboard is an object of the package, so its answers can't be changed here: the game only says which
        // key it is asking about, and the key is pressed on that keyboard a frame later (see PcInput).
        static readonly Dictionary<string, KeyCode> names = new Dictionary<string, KeyCode>();
        /// <summary>The property of a key without "Key" at the end: space, enter, a, digit1, leftArrow, ...</summary>
        public static void Asked(string n)
        {
            if (!names.TryGetValue(n, out var k)) names[n] = k = Property(n);
            Asks(k);
        }
        public static void Asked(int key) => Asks(key > 0 && key < PcInputKeys.Codes.Length ? PcInputKeys.Codes[key] : KeyCode.None);
        public static void Right() => PcHeard.Mouse(1);
        public static void Turned() => PcHeard.Wheel();
        public static void Clicks() { clicksRead = Time.frameCount; Watch(); }
        internal static KeyCode Property(string n)
        {
            if (n == "any") return KeyCode.Space;
            var i = Array.FindIndex(PcInputKeys.Names, x => string.Equals(x, n, StringComparison.OrdinalIgnoreCase));
            return i > 0 ? PcInputKeys.Codes[i] : KeyCode.None;
        }
        /// <summary>The key a tap presses now, for the Input System's keyboard.</summary>
        internal static int Held() { Typed(); return Time.frameCount - typed <= 1 ? (int)KeyCode.Return : button == null && key != KeyCode.None && Time.frameCount - pressed <= 1 ? (int)key : 0; }

        // "Done" on the phone's keyboard is the Enter key: on a PC the same press ends the typing and is seen by the game, which often
        // waits for just that ("type your name and press Enter").
        static int typed = -1000, lookedAt = -1; static TouchScreenKeyboard typing; static GameObject field; static Func<TouchScreenKeyboard> open;
        static void Typed()
        {
            int now = Time.frameCount; if (lookedAt == now) return; lookedAt = now;
            var system = EventSystem.current; var chosen = system == null ? null : system.currentSelectedGameObject;
            if (!ReferenceEquals(chosen, field)) { field = chosen; open = chosen == null ? null : Keyboard(chosen); }
            var k = field == null || open == null ? null : open();
            if (k != null) typing = k;   // the text field forgets it as soon as it is done
            if (typing == null || typing.status == TouchScreenKeyboard.Status.Visible) return;
            if (typing.status == TouchScreenKeyboard.Status.Done) typed = now;
            typing = null; finished = k;
        }
        static TouchScreenKeyboard finished;
        /// <summary>The keyboard a text field has open: Unity's own field or TextMeshPro's, which is part of the game.</summary>
        static Func<TouchScreenKeyboard> Keyboard(GameObject g)
        {
            foreach (var c in g.GetComponents<MonoBehaviour>())
                for (var t = c == null ? null : c.GetType(); t != null; t = t.BaseType)
                {
                    if (t.FullName != "UnityEngine.UI.InputField" && t.FullName != "TMPro.TMP_InputField") continue;
                    foreach (var name in new[] { "m_Keyboard", "m_SoftKeyboard" })
                    {
                        var f = t.GetField(name, System.Reflection.BindingFlags.Instance | System.Reflection.BindingFlags.NonPublic | System.Reflection.BindingFlags.Public);
                        if (f != null) return () => { var k = f.GetValue(c) as TouchScreenKeyboard; return ReferenceEquals(k, finished) ? null : k; };
                    }
                }
            return null;
        }

        static KeyCode Named(string n)
        {
            if (n == null) return KeyCode.None;
            switch (n) { case "space": return KeyCode.Space; case "return": return KeyCode.Return; case "enter": return KeyCode.KeypadEnter; case "right": return KeyCode.RightArrow; case "left": return KeyCode.LeftArrow; case "up": return KeyCode.UpArrow; case "down": return KeyCode.DownArrow; default: return Enum.TryParse<KeyCode>(n.Replace(" ", ""), true, out var k) ? k : KeyCode.None; }
        }
        static bool Now(KeyCode k, int later) => k == KeyCode.Return && Time.frameCount == typed + later || k == key && k != KeyCode.None && button == null && Time.frameCount == pressed + later;
        static bool Now(string n, int later) => n == "Submit" && Time.frameCount == typed + later || n == button && n != null && Time.frameCount == pressed + later;
        static void Asks(KeyCode k)
        {
            Typed(); PcHeard.Key(k);
            if (Off) return;
            if (k == KeyCode.Mouse0) clicksRead = Time.frameCount; else if (k != KeyCode.None && k < KeyCode.Mouse0) asked[k] = Time.frameCount;
            Watch();
        }
        /// <summary>Keys that never mean "go on", however alone they are.</summary>
        static bool Aside(KeyCode k) => k == KeyCode.Escape || k == KeyCode.Tab || k == KeyCode.Backspace || k == KeyCode.Delete || k >= KeyCode.F1 && k <= KeyCode.F15 || k >= KeyCode.Numlock && k <= KeyCode.Menu;
        static void Asks(string n)
        {
            Typed(); PcHeard.Axis(n);
            if (Off || n == null) return;
            if (n == "Fire1") clicksRead = Time.frameCount;   // the left mouse button by default
            if (Array.IndexOf(onwardButtons, n) >= 0) askedButtons[n] = Time.frameCount;
            Watch();
        }

        /// <summary>Once per frame, when the game asks for the first key.</summary>
        static void Watch()
        {
            int now = Time.frameCount; if (frame == now) return; frame = now;
            Check(now);
            if (Input.GetMouseButtonDown(0)) { from = Input.mousePosition; since = Time.unscaledTime; started = Input.touchCount < 2 && !Taken(from); }
            if (Input.touchCount > 1) started = false;
            if (!started || !Input.GetMouseButtonUp(0)) return;
            started = false;
            if (Time.unscaledTime - since > 0.6f || (Input.mousePosition - from).magnitude > Mathf.Max(Screen.width, Screen.height) * 0.03f) return;
            if (now - clicksRead < Recent) return;
            check = 0; tries.Clear(); turn = 0; button = null;
            bool Lately(KeyCode k) => asked.TryGetValue(k, out var at) && now - at < Recent;
            int arrows = 0; for (var k = KeyCode.UpArrow; k <= KeyCode.LeftArrow; k++) if (Lately(k)) arrows++;
            foreach (var k in onward) if (Lately(k) && (arrows < 2 || k < KeyCode.UpArrow || k > KeyCode.LeftArrow)) tries.Add(k);   // several arrows are for walking
            if (tries.Remove(works)) tries.Insert(0, works);
            if (tries.Count == 0)
            {
                foreach (var n in onwardButtons) if (askedButtons.TryGetValue(n, out var at) && now - at < Recent) { button = n; break; }
                if (button == null) foreach (var k in letters) if (Lately(k)) { tries.Add(k); break; }
                if (button == null && tries.Count == 0)   // some wait for another one: the only one they ask about
                {
                    foreach (var a in asked) if (now - a.Value < Recent && !Aside(a.Key)) tries.Add(a.Key);
                    if (tries.Count != 1) return;
                }
            }
            if (tries.Count > 1) { before = Shown(); check = Time.unscaledTime + Wait; }
            Press(now);
        }

        static void Press(int now)
        {
            pressed = now; key = button == null ? tries[turn] : KeyCode.None;
            if (!told) { told = true; Debug.Log("[Unidroid] engine bridge: this game goes on with a key; a tap presses " + (button ?? string.Join(" or ", tries))); }
        }

        /// <summary>The game asks about several such keys, each may do something else. The right one changes what is on the screen.</summary>
        static void Check(int now)
        {
            if (check == 0 || Time.unscaledTime < check) return;
            if (Shown() != before) { check = 0; if (works != tries[turn]) { works = tries[turn]; Debug.Log("[Unidroid] engine bridge: " + works + " is the key that goes on"); } return; }
            if (++turn >= tries.Count) { check = 0; return; }
            check = Time.unscaledTime + Wait; Press(now);
        }

        /// <summary>All texts and pictures shown now, as one number.</summary>
        static long Shown()
        {
            long n = 17; void Add(object o) { n = n * 31 + (o == null ? 0 : o.GetHashCode()); }
            foreach (var c in UnityEngine.Object.FindObjectsOfType<MonoBehaviour>())
            {
                if (c is UnityEngine.UI.Text t) Add(t.text); else if (c is UnityEngine.UI.Image i) { if (i.sprite != null) Add(i.sprite.GetInstanceID()); }
                else foreach (var p in Texts(c.GetType())) try { Add(p.GetValue(c, null)); } catch (Exception) { }
            }
            foreach (var r in UnityEngine.Object.FindObjectsOfType<SpriteRenderer>()) if (r.sprite != null) Add(r.sprite.GetInstanceID());
            return n;
        }
        static readonly Dictionary<Type, System.Reflection.PropertyInfo[]> texts = new Dictionary<Type, System.Reflection.PropertyInfo[]>();
        /// <summary>TextMeshPro is in the game's own code; a line being typed there is whole, with a number of letters shown.</summary>
        static System.Reflection.PropertyInfo[] Texts(Type t)
        {
            if (texts.TryGetValue(t, out var l)) return l;
            bool text = false; for (var b = t; b != null; b = b.BaseType) if (b.FullName == "TMPro.TMP_Text") text = true;
            return texts[t] = text ? new[] { t.GetProperty("text"), t.GetProperty("maxVisibleCharacters") } : new System.Reflection.PropertyInfo[0];
        }

        /// <summary>Something there wants the finger for itself, or a text is being typed.</summary>
        static bool Taken(Vector3 at)
        {
            var system = EventSystem.current; if (system == null) return false;
            var chosen = system.currentSelectedGameObject;
            if (chosen != null) foreach (var c in chosen.GetComponents<MonoBehaviour>()) if (c != null && c.GetType().Name.Contains("InputField")) return true;
            hits.Clear(); system.RaycastAll(new PointerEventData(system) { position = at }, hits);
            if (hits.Count == 0) return false;
            var there = hits[0].gameObject; hits.Clear();
            for (var t = there == null ? null : there.transform; t != null; t = t.parent)
                foreach (var c in t.GetComponents<MonoBehaviour>())
                    if (c != null && c.isActiveAndEnabled && (c is IPointerClickHandler || c is IPointerDownHandler || c is IPointerUpHandler || c is IDragHandler)) return true;
            return false;
        }
    }

    /// <summary>
    /// What the game listens to, one name a line in keys.txt beside its other files: "Escape", "LeftControl", "Mouse1", "Wheel", as Unity's KeyCode
    /// calls them. The app offers these first when someone wants a button on the screen, and says so if a button is for nothing.
    /// </summary>
    public static class PcHeard
    {
        /// <summary>Nobody uses so many keys: a game that asks about all of them in one picture waits for any key, or for a new one in its settings.</summary>
        const int Any = 30;
        static readonly bool[] known = new bool[512]; static readonly List<string> all = new List<string>(), fresh = new List<string>();
        static int frame = -1; static float next; static bool dirty; static string file;

        /// <summary>The game's own names for keys, from its input settings ("Skip" -> left ctrl). The app writes them down, the engine can't be asked.</summary>
        static readonly Dictionary<string, KeyCode[]> names = new Dictionary<string, KeyCode[]>();

        internal static void Start(string folder)
        {
            var list = System.IO.Path.Combine(folder, "buttons.txt");
            try
            {
                if (System.IO.File.Exists(list)) foreach (var line in System.IO.File.ReadAllLines(list))
                { int t = line.IndexOf('\t'); if (t > 0) { var keys = new List<KeyCode>(); foreach (var n in line.Substring(t + 1).Split(' ')) if (n == "Wheel") keys.Add(KeyCode.None); else if (Enum.TryParse<KeyCode>(n, out var k)) keys.Add(k); names[line.Substring(0, t)] = keys.ToArray(); } }
            }
            catch (Exception e) { Debug.LogWarning("[Unidroid] engine bridge: the names of the game's keys can't be read: " + e.Message); }
            file = System.IO.Path.Combine(folder, "keys.txt");
            try { if (System.IO.File.Exists(file)) foreach (var n in System.IO.File.ReadAllLines(file)) if (Enum.TryParse<KeyCode>(n, out var k) && (int)k < known.Length && !known[(int)k]) { known[(int)k] = true; all.Add(n); } else if (n == "Wheel" && !all.Contains(n)) { wheel = true; all.Add(n); } }
            catch (Exception e) { Debug.LogWarning("[Unidroid] engine bridge: the list of keys can't be read: " + e.Message); }
        }
        static bool wheel;
        internal static void Key(KeyCode k)
        {
            int now = Time.frameCount; if (now != frame) { frame = now; Turn(); }
            int i = (int)k; if (i <= 0 || i >= known.Length || known[i] || k == KeyCode.Mouse0) return;
            known[i] = true; fresh.Add(k.ToString());
        }
        internal static void Mouse(int b) { if (b > 0 && b < 7) Key(KeyCode.Mouse0 + b); }
        internal static void Wheel() { Key(KeyCode.None); if (wheel) return; wheel = true; fresh.Add("Wheel"); }
        /// <summary>A name from the game's input settings; without a list of them, the names a new project starts with.</summary>
        internal static void Axis(string n)
        {
            if (n == null) return;
            if (names.TryGetValue(n, out var own)) { foreach (var k in own) if (k == KeyCode.None) Wheel(); else Key(k); return; }
            if (names.Count > 0) return;
            switch (n)
            {
                case "Mouse ScrollWheel": Wheel(); break; case "Submit": Key(KeyCode.Return); break; case "Cancel": Key(KeyCode.Escape); break; case "Jump": Key(KeyCode.Space); break; case "Fire2": Key(KeyCode.Mouse1); break;
                case "Horizontal": Key(KeyCode.LeftArrow); Key(KeyCode.RightArrow); break; case "Vertical": Key(KeyCode.UpArrow); Key(KeyCode.DownArrow); break;
            }
        }
        /// <summary>From the Input System's own lists of what the game waits for: "&lt;Keyboard&gt;/escape", "&lt;Mouse&gt;/rightButton", "*/{Cancel}".</summary>
        public static void Path(string path)
        {
            if (string.IsNullOrEmpty(path)) return;
            if (path == "*/{Cancel}") { Key(KeyCode.Escape); return; } if (path == "*/{Submit}") { Key(KeyCode.Return); return; }
            var n = path.Substring(path.IndexOf('/') + 1);
            if (path.StartsWith("<Mouse>")) { if (n == "rightButton") Mouse(1); else if (n == "middleButton") Mouse(2); else if (n.StartsWith("scroll")) Wheel(); return; }
            if (!path.StartsWith("<Keyboard>")) return;
            if (n.StartsWith("#(") && n.EndsWith(")")) n = n.Substring(2, n.Length - 3); if (n == "ctrl" || n == "shift" || n == "alt") n = "left" + n; if (n.Length == 1 && char.IsDigit(n[0])) n = "digit" + n;
            Key(PcKeys.Property(n));
        }
        /// <summary>
        /// A game with a menu module of its own, written for keys, asks for them through Unity's BaseInput, where its calls can't be changed. Unity's
        /// standard module is no sign of that: every game has it. Arrows for walking through a menu aren't worth a button.
        /// </summary>
        internal static void Menus(IEnumerable<BaseInputModule> modules)
        {
            foreach (var m in modules)
            {
                if (m == null || m.inputOverride != null || m.GetType() == typeof(StandaloneInputModule)) continue; var home = m.GetType().Assembly.GetName().Name;
                if (home.StartsWith("Unity.") || home.StartsWith("UnityEngine")) continue;
                m.inputOverride = m.gameObject.AddComponent<PcMenuInput>();
            }
        }
        static readonly HashSet<string> menu = new HashSet<string>();
        internal static void Menu(string n)
        {
            if (n == null || !menu.Add(n)) return;
            if (names.TryGetValue(n, out var own) && own.Length > 0 && Array.TrueForAll(own, k => k >= KeyCode.UpArrow && k <= KeyCode.LeftArrow || k == KeyCode.W || k == KeyCode.A || k == KeyCode.S || k == KeyCode.D)) return;
            if (names.Count == 0 && (n == "Horizontal" || n == "Vertical")) return; Axis(n);
        }

        static void Turn()
        {
            if (fresh.Count > Any) fresh.Clear(); else if (fresh.Count > 0) { all.AddRange(fresh); fresh.Clear(); dirty = true; }
            if (!dirty || file == null || Time.unscaledTime < next) return;
            dirty = false; next = Time.unscaledTime + 3;
            try { System.IO.File.WriteAllLines(file, all); } catch (Exception e) { file = null; Debug.LogWarning("[Unidroid] engine bridge: the list of keys can't be kept: " + e.Message); }
        }
    }

    /// <summary>What a game's own menu module asks: the true answers, and the names written down.</summary>
    sealed class PcMenuInput : BaseInput
    {
        public override bool GetButtonDown(string n) { PcHeard.Menu(n); return base.GetButtonDown(n); }
    }

    /// <summary>The Input System's keys in their order (its enum Key, the same since the first version) and what they are called in the old Input class.</summary>
    static class PcInputKeys
    {
        internal static readonly string[] Names = ("None Space Enter Tab Backquote Quote Semicolon Comma Period Slash Backslash LeftBracket RightBracket Minus Equals A B C D E F G H I J K L M N O P Q R S T U V W X Y Z " +
            "Digit1 Digit2 Digit3 Digit4 Digit5 Digit6 Digit7 Digit8 Digit9 Digit0 LeftShift RightShift LeftAlt RightAlt LeftCtrl RightCtrl LeftMeta RightMeta ContextMenu Escape LeftArrow RightArrow UpArrow DownArrow " +
            "Backspace PageDown PageUp Home End Insert Delete CapsLock NumLock PrintScreen ScrollLock Pause NumpadEnter NumpadDivide NumpadMultiply NumpadPlus NumpadMinus NumpadPeriod NumpadEquals " +
            "Numpad0 Numpad1 Numpad2 Numpad3 Numpad4 Numpad5 Numpad6 Numpad7 Numpad8 Numpad9 F1 F2 F3 F4 F5 F6 F7 F8 F9 F10 F11 F12").Split(' ');
        internal static readonly KeyCode[] Codes = Array.ConvertAll(Names, Code);
        static KeyCode Code(string n)
        {
            switch (n)
            {
                case "Enter": return KeyCode.Return; case "Backquote": return KeyCode.BackQuote; case "LeftCtrl": return KeyCode.LeftControl; case "RightCtrl": return KeyCode.RightControl;
                case "LeftMeta": return KeyCode.LeftMeta; case "RightMeta": return KeyCode.RightMeta; case "ContextMenu": return KeyCode.Menu; case "NumLock": return KeyCode.Numlock; case "PrintScreen": return KeyCode.Print;
            }
            if (n.StartsWith("Digit")) n = "Alpha" + n.Substring(5); else if (n.StartsWith("Numpad")) n = "Keypad" + n.Substring(6);
            return Enum.TryParse<KeyCode>(n, true, out var k) ? k : KeyCode.None;
        }
    }
}
