using System;
using System.Collections;
using System.Collections.Generic;
using System.Reflection;
using System.Runtime.InteropServices;
using System.Runtime.Serialization;
using System.Threading;
using Unity.Collections.LowLevel.Unsafe;
using UnityEngine;
using UnityEngine.Experimental.Rendering;
using UnityEngine.TextCore.LowLevel;

namespace Unidroid.Compat.EngineBridge
{
    /// <summary>
    /// The functions in a class with this mark stand in for those of the same name in an engine class, wherever this
    /// engine doesn't have them (an object's functions take it first). The bridge finds them by reading this DLL.
    /// With a second name they also replace functions the engine has: those that came to do something else in the version that
    /// brought that function ("class::function"). They count for games made with it, on engines from before.
    /// </summary>
    [AttributeUsage(AttributeTargets.Class)]
    public sealed class StandsInAttribute : Attribute { public StandsInAttribute(string type, string since = null) { } }

    /// <summary>Fields that engine objects have in newer versions only, kept as long as the object is.</summary>
    public static class Side
    {
        sealed class Cell<T> { public T Value; }
        /// <summary>One object's added fields. The object itself is only pointed at weakly.</summary>
        sealed class Shelf { public System.Runtime.InteropServices.GCHandle owner; public int[] fields = new int[2]; public object[] cells = new object[2]; public int place, count; public bool gone; public Shelf next; }
        // Not a ConditionalWeakTable: this engine's doesn't always forget an object that is gone. A new one at the same address then got
        // the old one's entry, whose memory was somebody else's by now, and one start in ten of a game with a render pipeline failed.
        static readonly Dictionary<int, Shelf> all = new Dictionary<int, Shelf>(); static int shelves, clean = 512;

        public static ref T At<T>(object owner, int field, out bool fresh)
        {
            if (owner == null) throw new NullReferenceException();
            int place = System.Runtime.CompilerServices.RuntimeHelpers.GetHashCode(owner);
            lock (all)
            {
                all.TryGetValue(place, out var first); var mine = first;
                while (mine != null && !ReferenceEquals(mine.owner.Target, owner)) mine = mine.next;
                if (mine == null)
                {
                    if (shelves >= clean) { Clean(); all.TryGetValue(place, out first); }
                    all[place] = mine = new Shelf { place = place, owner = System.Runtime.InteropServices.GCHandle.Alloc(owner, System.Runtime.InteropServices.GCHandleType.Weak), next = first }; shelves++;
                }
                for (int i = 0; i < mine.count; i++) if (mine.fields[i] == field) { fresh = false; return ref ((Cell<T>)mine.cells[i]).Value; }
                if (mine.count == mine.fields.Length) { Array.Resize(ref mine.fields, mine.count * 2); Array.Resize(ref mine.cells, mine.count * 2); }
                var cell = new Cell<T>(); mine.fields[mine.count] = field; mine.cells[mine.count++] = cell; fresh = true; return ref cell.Value;
            }
        }

        /// <summary>
        /// Throws away what belonged to objects that are gone. A field can point back at its own object, which then never goes away by
        /// itself; objects of the engine count as gone once they are found destroyed twice in a row.
        /// </summary>
        static void Clean()
        {
            var left = new List<Shelf>();
            foreach (var head in all.Values) for (var s = head; s != null; s = s.next)
            {
                var o = s.owner.Target; bool dead = o is UnityEngine.Object u && u == null;
                if (o == null || dead && s.gone) s.owner.Free(); else { s.gone = dead; left.Add(s); }
            }
            all.Clear(); shelves = left.Count; clean = Math.Max(512, shelves * 2);
            foreach (var s in left) { all.TryGetValue(s.place, out var first); s.next = first; all[s.place] = s; }
        }
    }

    // Unity 6 renamed how fast a body moves and what slows it down
    [StandsIn("UnityEngine.Rigidbody2D")]
    public static class NewBody2D
    {
        public static Vector2 get_linearVelocity(Rigidbody2D b) => b.velocity;
        public static void set_linearVelocity(Rigidbody2D b, Vector2 v) => b.velocity = v;
        public static float get_linearVelocityX(Rigidbody2D b) => b.velocity.x;
        public static void set_linearVelocityX(Rigidbody2D b, float x) => b.velocity = new Vector2(x, b.velocity.y);
        public static float get_linearVelocityY(Rigidbody2D b) => b.velocity.y;
        public static void set_linearVelocityY(Rigidbody2D b, float y) => b.velocity = new Vector2(b.velocity.x, y);
        public static float get_velocityX(Rigidbody2D b) => b.velocity.x;
        public static void set_velocityX(Rigidbody2D b, float x) => set_linearVelocityX(b, x);
        public static float get_velocityY(Rigidbody2D b) => b.velocity.y;
        public static void set_velocityY(Rigidbody2D b, float y) => set_linearVelocityY(b, y);
        public static float get_linearDamping(Rigidbody2D b) => b.drag;
        public static void set_linearDamping(Rigidbody2D b, float d) => b.drag = d;
        public static float get_angularDamping(Rigidbody2D b) => b.angularDrag;
        public static void set_angularDamping(Rigidbody2D b, float d) => b.angularDrag = d;
        public static Matrix4x4 get_localToWorldMatrix(Rigidbody2D b) => Matrix4x4.TRS(b.position, Quaternion.Euler(0, 0, b.rotation), Vector3.one);
    }

    [StandsIn("UnityEngine.Rigidbody")]
    public static class NewBody
    {
        public static Vector3 get_linearVelocity(Rigidbody b) => b.velocity;
        public static void set_linearVelocity(Rigidbody b, Vector3 v) => b.velocity = v;
        public static float get_linearDamping(Rigidbody b) => b.drag;
        public static void set_linearDamping(Rigidbody b, float d) => b.drag = d;
        public static float get_angularDamping(Rigidbody b) => b.angularDrag;
        public static void set_angularDamping(Rigidbody b, float d) => b.angularDrag = d;
    }

    // many points at once (Unity 2022.3): one after the other
    [StandsIn("UnityEngine.Transform")]
    public static class NewTransform
    {
        public static void TransformPointsInternal(Transform t, ReadOnlySpan<Vector3> from, Span<Vector3> to) { var m = t.localToWorldMatrix; for (int i = 0; i < from.Length; i++) to[i] = m.MultiplyPoint3x4(from[i]); }
        public static void InverseTransformPointsInternal(Transform t, ReadOnlySpan<Vector3> from, Span<Vector3> to) { var m = t.worldToLocalMatrix; for (int i = 0; i < from.Length; i++) to[i] = m.MultiplyPoint3x4(from[i]); }
        public static void TransformVectorsInternal(Transform t, ReadOnlySpan<Vector3> from, Span<Vector3> to) { var m = t.localToWorldMatrix; for (int i = 0; i < from.Length; i++) to[i] = m.MultiplyVector(from[i]); }
        public static void InverseTransformVectorsInternal(Transform t, ReadOnlySpan<Vector3> from, Span<Vector3> to) { var m = t.worldToLocalMatrix; for (int i = 0; i < from.Length; i++) to[i] = m.MultiplyVector(from[i]); }
        public static void TransformDirectionsInternal(Transform t, ReadOnlySpan<Vector3> from, Span<Vector3> to) { var r = t.rotation; for (int i = 0; i < from.Length; i++) to[i] = r * from[i]; }
        public static void InverseTransformDirectionsInternal(Transform t, ReadOnlySpan<Vector3> from, Span<Vector3> to) { var r = Quaternion.Inverse(t.rotation); for (int i = 0; i < from.Length; i++) to[i] = r * from[i]; }
    }

    [StandsIn("UnityEngine.AnimationCurve")]
    public static class NewCurve
    {
        public static void ClearKeys(AnimationCurve c) => c.keys = new Keyframe[0];
        public static void CopyFrom(AnimationCurve c, AnimationCurve other) { c.keys = other.keys; c.preWrapMode = other.preWrapMode; c.postWrapMode = other.postWrapMode; }
    }

    [StandsIn("UnityEngine.SystemInfo")]
    public static class NewSystemInfo
    {
        /// <summary>The uses of a format became flags: 1 for the first, 2 for the second and so on.</summary>
        public static bool IsFormatSupported(GraphicsFormat format, int uses)
        {
            for (int i = 0; i < 31; i++) if ((uses & 1 << i) != 0 && Enum.IsDefined(typeof(FormatUsage), i) && !SystemInfo.IsFormatSupported(format, (FormatUsage)i)) return false;
            return true;
        }
        public static GraphicsFormat GetCompatibleFormat(GraphicsFormat format, int uses)
        {
            for (int i = 0; i < 31; i++) if ((uses & 1 << i) != 0 && Enum.IsDefined(typeof(FormatUsage), i)) return SystemInfo.GetCompatibleFormat(format, (FormatUsage)i);
            return format;
        }
    }

    [StandsIn("UnityEngine.Resources")]
    public static class NewResources
    {
        public static UnityEngine.Object EntityIdToObject(int id) => Resources.InstanceIDToObject(id);
        public static bool EntityIdIsValid(int id) => Resources.InstanceIDToObject(id) != null;
    }

    /// <summary>
    /// Object.InstantiateAsync (2022.3.20 and later): the copies are made at once, and the operation that hands them over is a
    /// real one of the engine, so that waiting for it works in every way: isDone, completed, yield return, await.
    /// </summary>
    [StandsIn("UnityEngine.Object")]
    public static class NewInstantiate
    {
        sealed class Order { public UnityEngine.Object[] Made; public AsyncOperation Real; }
        static readonly Dictionary<long, Order> orders = new Dictionary<long, Order>();
        static readonly HashSet<Order> waiting = new HashSet<Order>();
        static readonly FieldInfo pointer = typeof(AsyncOperation).GetField("m_Ptr", BindingFlags.Instance | BindingFlags.NonPublic);
        static readonly MethodInfo done = typeof(AsyncOperation).GetMethod("InvokeCompletionEvent", BindingFlags.Instance | BindingFlags.NonPublic);

        /// <summary>The newer engine reads eight bytes at the object's number; here four of them are something else and change.</summary>
        public static int GetEntityId(UnityEngine.Object self) => self == null ? 0 : self.GetInstanceID();
        public static int GetEntityIdForSerializationUnchecked(UnityEngine.Object self) => GetEntityId(self);

        // 6000: InstantiateParameters { parent, scene, worldSpace }
        public static IntPtr Internal_InstantiateAsyncWithParams(UnityEngine.Object original, int count, ref InstantiateParameters how, IntPtr positions, int positionCount, IntPtr rotations, int rotationCount) =>
            Copies(original, count, how.parent, how.worldSpace, how.scene, positions, positionCount, rotations, rotationCount);
        // 2022.3
        public static IntPtr Internal_InstantiateAsyncWithParent(UnityEngine.Object original, int count, Transform parent, IntPtr positions, int positionCount, IntPtr rotations, int rotationCount) =>
            Copies(original, count, parent, false, default, positions, positionCount, rotations, rotationCount);

        static IntPtr Copies(UnityEngine.Object original, int count, Transform parent, bool world, UnityEngine.SceneManagement.Scene scene, IntPtr positions, int places, IntPtr rotations, int turns)
        {
            var made = new UnityEngine.Object[count];
            for (int i = 0; i < count; i++)
            {
                var at = places > 0 ? (Vector3)Marshal.PtrToStructure(positions + 12 * (i % places), typeof(Vector3)) : Vector3.zero;
                var turned = turns > 0 ? (Quaternion)Marshal.PtrToStructure(rotations + 16 * (i % turns), typeof(Quaternion)) : Quaternion.identity;
                made[i] = places > 0 || turns > 0 ? parent != null ? UnityEngine.Object.Instantiate(original, at, turned, parent) : UnityEngine.Object.Instantiate(original, at, turned)
                    : parent != null ? UnityEngine.Object.Instantiate(original, parent, world) : UnityEngine.Object.Instantiate(original);
                if (parent == null && scene.IsValid() && scene.isLoaded && (made[i] as GameObject ?? (made[i] as Component)?.gameObject) is GameObject o) UnityEngine.SceneManagement.SceneManager.MoveGameObjectToScene(o, scene);
            }
            // looking for something that isn't there is the engine's cheapest operation
            var real = Resources.LoadAsync("unidroid/nothing"); var handle = (IntPtr)pointer.GetValue(real);
            orders[handle.ToInt64()] = new Order { Made = made, Real = real };
            return handle;
        }

        /// <summary>AsyncInstantiateOperation is built on this: it gets the engine's operation and the copies.</summary>
        internal static void Take(AsyncOperation self, IntPtr handle)
        {
            pointer.SetValue(self, handle);
            if (!orders.TryGetValue(handle.ToInt64(), out var order)) return;
            orders.Remove(handle.ToInt64());
            var place = self.GetType().GetMethod("CreateResultArray", BindingFlags.Instance | BindingFlags.NonPublic | BindingFlags.Public);
            if (place?.Invoke(self, new object[] { order.Made.Length }) is Array results) Array.Copy(order.Made, results, order.Made.Length);
            var real = order.Real; waiting.Add(order);
            real.completed += _ => { waiting.Remove(order); done.Invoke(self, null); };
            pointer.SetValue(real, IntPtr.Zero);   // one owner only: both would free it
        }
    }
    [StandsIn("UnityEngine.AsyncOperation")]
    public static class NewAsyncOperation { public static void Based(AsyncOperation self, IntPtr handle) => NewInstantiate.Take(self, handle); }
    /// <summary>Laid out like Unity 6's.</summary>
    public struct InstantiateParameters { public Transform parent; public UnityEngine.SceneManagement.Scene scene; public bool worldSpace; public bool originalImmutable; }


    /// <summary>
    /// What Unity's own machinery did for Awaitable ("await Awaitable.NextFrameAsync()" and the like, since 2023): the
    /// class itself is ordinary code and comes from the game's copy of the engine.
    /// </summary>
    [StandsIn("UnityEngine.Awaitable")]
    public static class NewAwaitable
    {
        sealed class Wait { public double Until; public bool Fixed; public AsyncOperation For; public object Owner; public bool Done; }
        static readonly Dictionary<long, Wait> waits = new Dictionary<long, Wait>();
        static readonly List<KeyValuePair<long, Wait>> now = new List<KeyValuePair<long, Wait>>();
        static readonly List<int> firedAt = new List<int>();
        static long last;
        static Action update, endOfFrame;
        static MethodInfo go, fail;

        /// <summary>Before the game's code: tells the class which thread is the main one, as Unity's start does.</summary>
        internal static void Start(Assembly generated)
        {
            NewMainThread.Id = Thread.CurrentThread.ManagedThreadId;
            var t = generated?.GetType("UnityEngine.Awaitable"); if (t == null) return;
            const BindingFlags any = BindingFlags.NonPublic | BindingFlags.Public | BindingFlags.Static | BindingFlags.Instance;
            t.GetField("_synchronizationContext", any)?.SetValue(null, SynchronizationContext.Current);
            t.GetField("_mainThreadId", any)?.SetValue(null, Thread.CurrentThread.ManagedThreadId);
            Action Call(string name) => t.GetMethod(name, any) is MethodInfo f ? (Action)(() => f.Invoke(null, null)) : null;
            update = Call("OnUpdate"); endOfFrame = Call("OnEndOfFrame");
            go = t.GetMethod("RunContinuation", any); fail = t.GetMethod("SetExceptionFromNative", any);
            var host = new GameObject("Unidroid awaitables") { hideFlags = HideFlags.HideAndDontSave };
            UnityEngine.Object.DontDestroyOnLoad(host); host.AddComponent<Clock>();
        }

        /// <summary>Unity's moments in a frame.</summary>
        sealed class Clock : MonoBehaviour
        {
            void Start() { StartCoroutine(Frames()); StartCoroutine(Steps()); StartCoroutine(Ends()); }
            IEnumerator Frames() { while (true) { yield return null; Safely(update); Settle(false); } }
            IEnumerator Steps() { var step = new WaitForFixedUpdate(); while (true) { yield return step; Settle(true); } }
            IEnumerator Ends() { var end = new WaitForEndOfFrame(); while (true) { yield return end; Safely(endOfFrame); } }
        }
        static void Safely(Action a) { try { a?.Invoke(); } catch (Exception e) { Debug.LogException(e is TargetInvocationException t && t.InnerException != null ? t.InnerException : e); } }

        static void Settle(bool step)
        {
            now.Clear();
            foreach (var w in waits) if (!w.Value.Done && w.Value.Owner != null && w.Value.Fixed == step && (w.Value.For != null ? w.Value.For.isDone : Time.timeAsDouble >= w.Value.Until)) now.Add(w);
            foreach (var w in now.ToArray()) Finish(w.Value);
        }
        static void Finish(Wait w) { if (w.Done) return; w.Done = true; Safely(() => go.Invoke(w.Owner, null)); }

        static IntPtr Add(Wait w) { waits[++last] = w; return new IntPtr(last * 16); }   // (odd or small numbers would have a meaning of their own)
        static Wait At(IntPtr handle) => waits.TryGetValue(handle.ToInt64() / 16, out var w) ? w : null;

        public static IntPtr WaitForScondsInternal(float seconds) => Add(new Wait { Until = Time.timeAsDouble + seconds });
        public static IntPtr WaitForSecondsInternal(float seconds) => WaitForScondsInternal(seconds);
        public static IntPtr NextFrameInternal() => Add(new Wait());
        public static IntPtr EndOfFrameInternal() => Add(new Wait());
        public static IntPtr FixedUpdateInternal() => Add(new Wait { Fixed = true });
        public static IntPtr FromAsyncOperationInternal(IntPtr operation)
        {
            var o = (AsyncOperation)FormatterServices.GetUninitializedObject(typeof(AsyncOperation)); GC.SuppressFinalize(o);   // the same one seen again: not ours to delete
            typeof(AsyncOperation).GetField("m_Ptr", BindingFlags.NonPublic | BindingFlags.Instance).SetValue(o, operation);
            return Add(new Wait { For = o });
        }
        public static void AttachManagedGCHandleToNativeAwaitable(IntPtr handle, UIntPtr owner)
        {
            var h = GCHandle.FromIntPtr(new IntPtr((long)owner.ToUInt64()));
            if (At(handle) is Wait w) w.Owner = h.Target;
            h.Free();
        }
        public static void ReleaseNativeAwaitable(IntPtr handle) => waits.Remove(handle.ToInt64() / 16);
        public static void CancelNativeAwaitable(IntPtr handle)
        {
            if (!(At(handle) is Wait w) || w.Done) return;
            if (w.Owner != null) fail?.Invoke(w.Owner, new object[] { new OperationCanceledException() });
            Finish(w);
        }
        public static int IsNativeAwaitableCompleted(IntPtr handle) => !(At(handle) is Wait w) || w.Done ? 1 : 0;
        public static void WireupNextFrameAndEndOfFrameCallbacks() { }
    }

    /// <summary>Time as a whole number of ticks (Unity 6): Count ticks, of which Number / Per make a second.</summary>
    [StructLayout(LayoutKind.Sequential)] public struct RationalTime
    {
        [StructLayout(LayoutKind.Sequential)] public struct TicksPerSecond { public uint Number, Per; public bool Good => Number != 0 && Per != 0; }
        public long Count; public TicksPerSecond Rate;
        internal static long In(decimal seconds, TicksPerSecond r) => r.Good ? (long)Math.Round(seconds * r.Number / r.Per, MidpointRounding.AwayFromZero) : 0;
        internal decimal Seconds => Rate.Good ? (decimal)Count * Rate.Per / Rate.Number : 0;
        internal RationalTime At(TicksPerSecond r) => r.Number == Rate.Number && r.Per == Rate.Per ? this : new RationalTime { Count = In(Seconds, r), Rate = r };
    }
    [StandsIn("Unity.IntegerTime.RationalTimeExtensions")]
    public static class NewExactTime
    {
        public static double ToDouble_Injected(ref RationalTime t) => t.Rate.Good ? (double)t.Count * t.Rate.Per / t.Rate.Number : 0;
        public static bool IsValid_Injected(ref RationalTime t) => t.Rate.Good;
        public static void Convert_Injected(ref RationalTime t, ref RationalTime.TicksPerSecond rate, out RationalTime to) => to = t.At(rate);
        public static void Add_Injected(ref RationalTime a, ref RationalTime b, out RationalTime to) => to = new RationalTime { Count = a.Count + b.At(a.Rate).Count, Rate = a.Rate };
        public static void Subtract_Injected(ref RationalTime a, ref RationalTime b, out RationalTime to) => to = new RationalTime { Count = a.Count - b.At(a.Rate).Count, Rate = a.Rate };
        public static void Multiply_Injected(ref RationalTime a, ref RationalTime b, out RationalTime to) => to = new RationalTime { Count = (long)Math.Round(a.Count * b.Seconds), Rate = a.Rate };
        public static void Divide_Injected(ref RationalTime a, ref RationalTime b, out RationalTime to) { var by = b.Seconds; to = new RationalTime { Count = by == 0 ? 0 : (long)Math.Round(a.Count / by), Rate = a.Rate }; }
    }
    [StandsIn("Unity.IntegerTime.RationalTime")]
    public static class NewExactTimeMade { public static void FromDouble_Injected(double t, ref RationalTime.TicksPerSecond rate, out RationalTime to) => to = new RationalTime { Count = rate.Good ? (long)Math.Round(t * rate.Number / rate.Per) : 0, Rate = rate }; }
    [StandsIn("Unity.IntegerTime.RationalTime/TicksPerSecond")]
    public static class NewExactTimeRate { public static bool IsValid_Injected(ref RationalTime.TicksPerSecond rate) => rate.Good; }
    [StandsIn("UnityEngine.Time")]
    public static class NewTime
    {
        static readonly RationalTime.TicksPerSecond usual = new RationalTime.TicksPerSecond { Number = 141120000, Per = 1 };   // Unity's own
        public static void get_timeAsRational_Injected(out RationalTime t) => t = new RationalTime { Count = (long)(Time.timeAsDouble * usual.Number), Rate = usual };
        public static void get_captureDeltaTimeRational_Injected(out RationalTime t) => t = new RationalTime { Count = (long)Math.Round((double)Time.captureDeltaTime * usual.Number), Rate = usual };
        public static void set_captureDeltaTimeRational_Injected(ref RationalTime t) => Time.captureDeltaTime = (float)NewExactTime.ToDouble_Injected(ref t);
    }

    /// <summary>How many lists jobs that run side by side need: one for each thread there could be.</summary>
    [StandsIn("Unity.Jobs.LowLevel.Unsafe.JobsUtility")]
    public static class NewJobs { public static int get_ThreadIndexCount() => Unity.Jobs.LowLevel.Unsafe.JobsUtility.MaxJobThreadCount; }

    /// <summary>Memory that belongs to a name (Burst's SharedStatic). Unity 6000.6 gives the name as two numbers instead of one Hash128.</summary>
    [StandsIn("Unity.Burst.LowLevel.BurstCompilerService")]
    public static unsafe class NewSharedMemory
    {
        sealed class Kept { public IntPtr At; public uint Size; }
        static readonly Dictionary<string, Kept> all = new Dictionary<string, Kept>();
        /// <summary>Empty at first, the same every time after that, and nothing if it was made with another size (as in Unity).</summary>
        public static void* GetOrCreateSharedMemory(long name, long part, uint size, uint alignment)
        {
            var key = name + "|" + part;
            lock (all)
            {
                if (!all.TryGetValue(key, out var kept))
                {
                    void* p = UnsafeUtility.Malloc(size, Math.Max(16, (int)alignment), Unity.Collections.Allocator.Persistent);
                    UnsafeUtility.MemClear(p, size);
                    all[key] = kept = new Kept { At = (IntPtr)p, Size = size };
                }
                return kept.Size == size ? (void*)kept.At : null;
            }
        }
    }

    [StandsIn("UnityEngineInternal.Input.NativeInputSystem")]
    public static class NewInput
    {
        public static float GetScrollWheelDeltaPerTick() => 1;   // Android reports one per notch
        public static float GetPollingFrequency() => 60;
    }

    [StandsIn("UnityEngine.UnitySynchronizationContext")]
    public static class NewMainThread
    {
        internal static int Id;
        public static int get_MainThreadId() => Id;
    }

    /// <summary>
    /// Unity 6.3 gives every font it opens a handle and takes it with each call; until then there was one current font.
    /// The handle here remembers how its font was opened, and the font becomes the current one again when it's its turn.
    /// </summary>
    [StandsIn("UnityEngine.TextCore.LowLevel.FontEngine")]
    public static class NewFonts
    {
        [StructLayout(LayoutKind.Sequential)] public struct FontFaceHandle { public long Font; public int Face, Size; }   // as in Unity
        static readonly Dictionary<long, Func<FontEngineError>> opened = new Dictionary<long, Func<FontEngineError>>();
        static readonly Dictionary<string, long> known = new Dictionary<string, long>();
        static long current;

        static FontEngineError Open(string what, int face, int size, Func<FontEngineError> open, out FontFaceHandle handle)
        {
            handle = default;
            var error = open(); current = 0;
            if (error != FontEngineError.Success) return error;
            what += "|" + face + "|" + size;
            if (!known.TryGetValue(what, out var id)) known[what] = id = known.Count + 1;
            opened[id] = open; current = id;
            handle = new FontFaceHandle { Font = id, Face = face, Size = size };
            return error;
        }
        static int Whole(float size) => (int)Math.Round(size, MidpointRounding.AwayFromZero);

        public static FontEngineError LoadFontFace(Font font, float size, int face, out FontFaceHandle handle) { int s = Whole(size); return Open("font " + (font != null ? font.GetInstanceID() : 0), face, s, () => FontEngine.LoadFontFace(font, s, face), out handle); }
        public static FontEngineError LoadFontFace(string path, float size, int face, out FontFaceHandle handle) { int s = Whole(size); return Open("file " + path, face, s, () => FontEngine.LoadFontFace(path, s, face), out handle); }
        public static FontEngineError LoadFontFace(byte[] data, float size, int face, out FontFaceHandle handle) { int s = Whole(size); return Open("data " + data.Length + " " + data.GetHashCode(), face, s, () => FontEngine.LoadFontFace(data, s, face), out handle); }
        public static FontEngineError LoadFontFace(string family, string style, float size, out FontFaceHandle handle) { int s = Whole(size); return Open("name " + family + "|" + style, 0, s, () => FontEngine.LoadFontFace(PcFonts.Family(family), style, s), out handle); }

        /// <summary>Called before a function that takes a handle (see Bridge.ByHandle).</summary>
        public static void Use(ref FontFaceHandle handle)
        {
            if (handle.Font == current || !opened.TryGetValue(handle.Font, out var open)) return;
            current = open() == FontEngineError.Success ? handle.Font : 0;
        }
        /// <summary>The game opened a font the old way: nobody knows which one is current now.</summary>
        public static FontEngineError UnloadFontFace() { current = 0; return FontEngine.UnloadFontFace(); }
    }
}
