// The few names PcInput.cs uses from Unity's Input System package, so that it can be compiled without a copy of it.
// Nothing here ends up on the phone: there the game's own Unity.InputSystem.dll answers to these names.
using System;
using UnityEngine;
namespace UnityEngine.InputSystem
{
    public class InputDevice { public bool native => throw null; }
    public class Mouse : InputDevice { public static Mouse current => throw null; }
    public enum Key { None }
    public class Keyboard : InputDevice { public static Keyboard current => throw null; }
    public struct InputBinding { public string effectivePath => throw null; }
    public class InputActionMap { public string name => throw null; }
    public class InputAction { public InputActionMap actionMap => throw null; public Utilities.ReadOnlyArray<InputBinding> bindings => throw null; }
    public class InputSettings : ScriptableObject { public Utilities.ReadOnlyArray<string> supportedDevices { get => throw null; set => throw null; } }
    public static class InputSystem
    {
        public static InputSettings settings { get => throw null; set => throw null; }
        public static event Action onBeforeUpdate { add => throw null; remove => throw null; }
        public static System.Collections.Generic.List<InputAction> ListEnabledActions() => throw null;
        public static InputDevice AddDevice(string layout, string name = null, string variants = null) => throw null;
        public static void QueueStateEvent<TState>(InputDevice device, TState state, double time = -1) where TState : struct, LowLevel.IInputStateTypeInfo => throw null;
    }
}
namespace UnityEngine.InputSystem.Utilities
{
    public struct ReadOnlyArray<TValue> { public ReadOnlyArray(TValue[] array) => throw null; public int Count => throw null; public TValue[] ToArray() => throw null; }
    public struct FourCC { }
}
namespace UnityEngine.InputSystem.LowLevel
{
    public interface IInputStateTypeInfo { Utilities.FourCC format { get; } }
    public struct KeyboardState : IInputStateTypeInfo { public Utilities.FourCC format => throw null; }
    public struct MouseState : IInputStateTypeInfo { public Vector2 position, delta, scroll; public ushort buttons; public Utilities.FourCC format => throw null; }
}
namespace UnityEngine.InputSystem.OnScreen { public abstract class OnScreenControl : MonoBehaviour { } }
