using System;
using System.Collections;
using System.Collections.Generic;
using System.Reflection;
using System.Runtime.InteropServices;
using System.Runtime.Serialization;
using Unity.Collections.LowLevel.Unsafe;
using UnityEngine;
using UnityEngine.Experimental.Rendering;
using UnityEngine.Rendering;
using OldList = UnityEngine.Rendering.RendererUtils.RendererList;

namespace Unidroid.Compat.EngineBridge
{
    // Unity 6's renderer (URP 17) is ordinary C# and comes with the game. What it is built on is newer than this engine:
    // it records whole "render passes" with their targets, and "lists" of what to draw, into one command buffer. Until
    // then targets were set one by one, and only the camera's objects came as a list; its shadows and its sky were drawn
    // by the frame ("context") itself. Both are translated here.

    /// <summary>What is being rendered, and the engine's objects behind the addresses Unity 6 passes around.</summary>
    static class Rendering
    {
        const BindingFlags Hidden = BindingFlags.NonPublic | BindingFlags.Instance;
        static readonly FieldInfo bufferAddress = typeof(CommandBuffer).GetField("m_Ptr", Hidden), objectAddress = typeof(UnityEngine.Object).GetField("m_CachedPtr", Hidden);
        static readonly Dictionary<IntPtr, CommandBuffer> buffers = new Dictionary<IntPtr, CommandBuffer>();
        static readonly Dictionary<IntPtr, Camera> cameras = new Dictionary<IntPtr, Camera>();
        internal static ScriptableRenderContext Context;

        internal static void Start()
        {
            RenderPipelineManager.beginContextRendering += (context, all) =>
            {
                Context = context; foreach (var c in all) Known(c);
                SupportedRenderingFeatures.active.rendersUIOverlay = false;   // the engine puts the interface on top by itself, as it always did
            };
            RenderPipelineManager.beginCameraRendering += (context, camera) => { Context = context; Known(camera); };
        }
        static IntPtr Address(UnityEngine.Object o) => (IntPtr)objectAddress.GetValue(o);
        static void Known(Camera c) { if (c != null) cameras[Address(c)] = c; }

        internal static CommandBuffer Buffer(IntPtr address)
        {
            if (buffers.TryGetValue(address, out var b)) return b;
            b = (CommandBuffer)FormatterServices.GetUninitializedObject(typeof(CommandBuffer)); GC.SuppressFinalize(b);   // the same one seen again: not ours to delete
            bufferAddress.SetValue(b, address);
            return buffers[address] = b;
        }
        internal static Camera Camera(IntPtr address)
        {
            if (cameras.TryGetValue(address, out var c) && c != null) return c;
            foreach (var a in Resources.FindObjectsOfTypeAll<Camera>()) if (Address(a) == address) return cameras[address] = a;
            return null;
        }

        /// <summary>Everything recorded so far is handed to the frame, so that what the frame draws itself comes after it.</summary>
        internal static void Flush(CommandBuffer b) { Context.ExecuteCommandBuffer(b); b.Clear(); }
    }

    /// <summary>What to draw, by number: one of the engine's own lists or something the frame draws itself.</summary>
    [StructLayout(LayoutKind.Sequential)] public struct RendererList { public UIntPtr Context; public uint Index, Frame, Type, ContextID; }   // as in Unity

    [StandsIn("UnityEngine.Rendering.RendererList")]
    public static class NewListState { public static bool get_isValid(ref RendererList list) => list.Index != 0; }

    [StandsIn("UnityEngine.Rendering.ScriptableRenderContext")]
    public static unsafe class NewLists
    {
        static readonly List<Action<CommandBuffer>> lists = new List<Action<CommandBuffer>> { null };
        static int frame;
        static readonly MethodInfo create = typeof(ScriptableRenderContext).GetMethod("CreateRendererList_Internal", BindingFlags.NonPublic | BindingFlags.Instance);

        static RendererList Add(ref ScriptableRenderContext context, Action<CommandBuffer> draw)
        {
            Rendering.Context = context;
            if (Time.frameCount != frame) { frame = Time.frameCount; lists.RemoveRange(1, lists.Count - 1); }
            lists.Add(draw);
            return new RendererList { Context = new UIntPtr(1), Index = (uint)lists.Count - 1, Frame = (uint)frame };
        }
        internal static void Draw(CommandBuffer b, ref RendererList list) { if (list.Index != 0 && list.Index < lists.Count && list.Frame == (uint)frame) lists[(int)list.Index]?.Invoke(b); }

        public static void CreateRendererList_Internal_Injected(ref ScriptableRenderContext context, IntPtr culling, ref DrawingSettings draw, ref FilteringSettings filter, ref ShaderTagId tag, bool isPassTag, IntPtr tags, IntPtr states, int count, out RendererList list)
        {
            var made = (OldList)create.Invoke(context, new object[] { culling, draw, filter, tag, isPassTag, tags, states, count });
            list = Add(ref context, b => b.DrawRendererList(made));
        }
        public static void CreateShadowRendererList_Internal_Injected(ref ScriptableRenderContext context, IntPtr settings, out RendererList list)
        {
            var s = *(ShadowDrawingSettings*)settings;
            list = Add(ref context, b => { Rendering.Flush(b); Rendering.Context.DrawShadows(ref s); });
        }
        public static void CreateSkyboxRendererList_Internal_Injected(ref ScriptableRenderContext context, IntPtr camera, int mode, ref Matrix4x4 projection, ref Matrix4x4 view, ref Matrix4x4 projectionRight, ref Matrix4x4 viewRight, out RendererList list)
        {
            var c = Rendering.Camera(camera);
            list = Add(ref context, b => { if (c == null) return; Rendering.Flush(b); Rendering.Context.DrawSkybox(c); });
        }
        public static void CreateUIOverlayRendererList_Internal_Injected(ref ScriptableRenderContext context, IntPtr camera, int part, out RendererList list) => list = Add(ref context, null);
        public static void CreateGizmoRendererList_Internal_Injected(ref ScriptableRenderContext context, IntPtr camera, int part, out RendererList list) => list = Add(ref context, null);
        public static void CreateWireOverlayRendererList_Internal_Injected(ref ScriptableRenderContext context, IntPtr camera, out RendererList list) => list = Add(ref context, null);

        public static int QueryRendererListStatus_Internal_Injected(ref ScriptableRenderContext context, ref RendererList list) => 1;   // something is in it
        public static void PrepareRendererListsAsync(ref ScriptableRenderContext context, object lists) { }
        public static bool HasInvokeOnRenderObjectCallbacks_Internal() => true;

        // ---- shadows: which part of a light's shadow map is drawn was part of the drawing settings, and became a number

        [StructLayout(LayoutKind.Sequential)] struct Light { public int Start, Length, Projection; public ushort Excluded; }                  // LightShadowCasterCullingInfo
        [StructLayout(LayoutKind.Sequential)] struct Culling { public IntPtr Results; public ShadowSplitData* Parts; public int PartCount; public Light* Lights; public int LightCount; }   // CullShadowCastersContext
        static readonly Dictionary<IntPtr, ShadowSplitData[][]> shadows = new Dictionary<IntPtr, ShadowSplitData[][]>();

        public static void Internal_CullShadowCasters_Injected(ref ScriptableRenderContext context, IntPtr what)
        {
            var c = (Culling*)what; var all = new ShadowSplitData[c->LightCount][];
            for (int l = 0; l < all.Length; l++)
            {
                all[l] = new ShadowSplitData[Math.Max(0, c->Lights[l].Length)];
                for (int i = 0; i < all[l].Length; i++) if (c->Lights[l].Start + i < c->PartCount) all[l][i] = c->Parts[c->Lights[l].Start + i];
            }
            if (shadows.Count > 32) shadows.Clear();
            shadows[c->Results] = all;
        }
        internal static void Part(ref ShadowDrawingSettings s, int part)
        {
            var results = s.cullingResults; int light = s.lightIndex;
            if (shadows.TryGetValue(*(IntPtr*)&results, out var all) && light >= 0 && light < all.Length && part >= 0 && part < all[light].Length) s.splitData = all[light][part];
        }
    }
    [StandsIn("UnityEngine.Rendering.ShadowDrawingSettings")]
    public static class NewShadows { public static void set_splitIndex(ref ShadowDrawingSettings s, int part) => NewLists.Part(ref s, part); }

    [StandsIn("UnityEngine.Rendering.CommandBuffer")]
    public static unsafe class NewCommands
    {
        [StructLayout(LayoutKind.Sequential)] public struct ManagedSpanWrapper { public IntPtr Begin; public int Length; }                    // as in Unity

        public static void Internal_DrawRendererList_Injected(IntPtr buffer, ref RendererList list) => NewLists.Draw(Rendering.Buffer(buffer), ref list);
        public static void SetupCameraProperties_Internal(CommandBuffer b, Camera camera) { Rendering.Flush(b); Rendering.Context.SetupCameraProperties(camera); }
        public static void InvokeOnRenderObjectCallbacks_Internal(CommandBuffer b) { Rendering.Flush(b); Rendering.Context.InvokeOnRenderObjectCallback(); }

        /// <summary>1 colour, 2 depth, 4 stencil; Unity 6 can also name single colours, from 8 on.</summary>
        static RTClearFlags Flags(int f) => (RTClearFlags)((f & 7) | (f >> 3 != 0 ? 1 : 0));
        public static void ClearRenderTargetSingle_Internal(CommandBuffer b, int flags, Color color, float depth, uint stencil) => b.ClearRenderTarget(Flags(flags), color, depth, stencil);
        public static void ClearRenderTargetMulti_Internal(CommandBuffer b, int flags, Color[] colors, float depth, uint stencil) => b.ClearRenderTarget(Flags(flags), colors != null && colors.Length > 0 ? colors[0] : Color.clear, depth, stencil);

        // ---- render passes -------------------------------------------------------------------------

        [StructLayout(LayoutKind.Sequential)] struct Slots { public fixed int At[8]; public int Count; }                                      // AttachmentIndexArray
        [StructLayout(LayoutKind.Sequential)] struct Step { public Slots Inputs, Colors; public int Flags; }                                  // SubPassDescriptor
        /// <summary>Unity's (2021.2 and later): which targets there are, then which of them each step draws into.</summary>
        sealed class Pass { public AttachmentDescriptor[] Targets; public int Depth; public int[][] Colors, Inputs; public bool[] Used; public int Now; }
        static readonly Dictionary<IntPtr, Pass> passes = new Dictionary<IntPtr, Pass>();

        public static void BeginRenderPass_Internal_Injected(IntPtr buffer, int width, int height, int depthSlices, int samples, ref ManagedSpanWrapper targets, int depth, int rate, ref ManagedSpanWrapper steps, ref ManagedSpanWrapper name) =>
            BeginRenderPass_Internal_Injected(buffer, width, height, depthSlices, samples, ref targets, depth, ref steps, ref name);
        public static void BeginRenderPass_Internal_Injected(IntPtr buffer, int width, int height, int depthSlices, int samples, ref ManagedSpanWrapper targets, int depth, ref ManagedSpanWrapper steps, ref ManagedSpanWrapper name)
        {
            var p = new Pass { Targets = new AttachmentDescriptor[targets.Length], Depth = depth, Colors = new int[steps.Length][], Inputs = new int[steps.Length][], Used = new bool[targets.Length] };
            for (int i = 0; i < p.Targets.Length; i++) p.Targets[i] = ((AttachmentDescriptor*)targets.Begin)[i];
            for (int i = 0; i < p.Colors.Length; i++) { var s = (Step*)steps.Begin + i; p.Colors[i] = Copy(&s->Colors); p.Inputs[i] = Copy(&s->Inputs); }
            passes[buffer] = p;
            Bind(Rendering.Buffer(buffer), p);
        }
        public static void NextSubPass_Internal_Injected(IntPtr buffer) { if (passes.TryGetValue(buffer, out var p)) { p.Now++; Bind(Rendering.Buffer(buffer), p); } }
        public static void EndRenderPass_Internal_Injected(IntPtr buffer) => passes.Remove(buffer);
        static int[] Copy(Slots* s) { var a = new int[Math.Min(8, Math.Max(0, s->Count))]; for (int i = 0; i < a.Length; i++) a[i] = s->At[i]; return a; }

        /// <summary>Sets the targets of the current step. Each is loaded or emptied where it is first used and kept until it is last used.</summary>
        static void Bind(CommandBuffer b, Pass p)
        {
            if (p.Now >= p.Colors.Length) return;
            var colors = p.Colors[p.Now]; bool depth = p.Depth >= 0 && p.Depth < p.Targets.Length;
            bool Empty(int t) => !p.Used[t] && p.Targets[t].loadAction == RenderBufferLoadAction.Clear;
            RenderBufferLoadAction Load(int t) => p.Used[t] ? RenderBufferLoadAction.Load : Empty(t) ? RenderBufferLoadAction.DontCare : p.Targets[t].loadAction;
            RenderBufferStoreAction Store(int t)
            {
                for (int s = p.Now + 1; s < p.Colors.Length; s++) if (t == p.Depth || Array.IndexOf(p.Colors[s], t) >= 0 || Array.IndexOf(p.Inputs[s], t) >= 0) return RenderBufferStoreAction.Store;
                return p.Targets[t].storeAction;
            }
            for (int i = 0; i < p.Inputs[p.Now].Length; i++) b.SetGlobalTexture("_UnityFBInput" + i, p.Targets[p.Inputs[p.Now][i]].loadStoreTarget);

            int emptied = 0; bool alike = true;
            foreach (var c in colors) if (Empty(c)) emptied++;
            if (emptied > 0) foreach (var c in colors) alike &= Empty(c) && p.Targets[c].clearColor == p.Targets[colors[0]].clearColor;
            if (!alike)   // each has its own colour, or some are to be kept: one after the other
                foreach (var c in colors)
                    if (Empty(c)) { b.SetRenderTarget(p.Targets[c].loadStoreTarget, RenderBufferLoadAction.DontCare, RenderBufferStoreAction.Store, RenderBufferLoadAction.DontCare, RenderBufferStoreAction.DontCare); b.ClearRenderTarget(false, true, p.Targets[c].clearColor); p.Used[c] = true; }

            var clear = (depth && Empty(p.Depth) ? RTClearFlags.DepthStencil : 0) | (alike && emptied > 0 ? RTClearFlags.Color : 0);
            var none = new RenderTargetIdentifier(BuiltinRenderTextureType.None);
            if (colors.Length == 0) { if (depth) b.SetRenderTarget(p.Targets[p.Depth].loadStoreTarget, Load(p.Depth), Store(p.Depth), Load(p.Depth), Store(p.Depth)); }
            else if (colors.Length == 1)
            {
                var t = p.Targets[colors[0]];
                if (!depth || t.loadStoreTarget == new RenderTargetIdentifier(BuiltinRenderTextureType.CameraTarget, 0, CubemapFace.Unknown, -1) || t.loadStoreTarget == new RenderTargetIdentifier(BuiltinRenderTextureType.CameraTarget))
                    b.SetRenderTarget(t.loadStoreTarget, Load(colors[0]), Store(colors[0]), depth ? Load(p.Depth) : RenderBufferLoadAction.DontCare, depth ? Store(p.Depth) : RenderBufferStoreAction.DontCare);
                else b.SetRenderTarget(t.loadStoreTarget, Load(colors[0]), Store(colors[0]), p.Targets[p.Depth].loadStoreTarget, Load(p.Depth), Store(p.Depth));
            }
            else
            {
                var ids = new RenderTargetIdentifier[colors.Length]; var loads = new RenderBufferLoadAction[colors.Length]; var stores = new RenderBufferStoreAction[colors.Length];
                for (int i = 0; i < colors.Length; i++) { ids[i] = p.Targets[colors[i]].loadStoreTarget; loads[i] = Load(colors[i]); stores[i] = Store(colors[i]); }
                b.SetRenderTarget(new RenderTargetBinding(ids, loads, stores, depth ? p.Targets[p.Depth].loadStoreTarget : none, depth ? Load(p.Depth) : RenderBufferLoadAction.DontCare, depth ? Store(p.Depth) : RenderBufferStoreAction.DontCare));
            }
            if (clear != 0)
            {
                var d = depth ? p.Targets[p.Depth] : default;
                b.ClearRenderTarget(clear, colors.Length > 0 ? p.Targets[colors[0]].clearColor : Color.clear, depth ? d.clearDepth : 1, depth ? d.clearStencil : 0);
            }
            foreach (var c in colors) p.Used[c] = true;
            if (depth) p.Used[p.Depth] = true;
        }

        // things only some devices have, and this engine none: coarser shading, and that following the eye
        public static void SetFoveatedRenderingMode(CommandBuffer b, int mode) { }
        public static void ConfigureFoveatedRendering(CommandBuffer b, IntPtr how) { }
        public static void SetWireframe(CommandBuffer b, bool on) { }
        public static void SetShadingRateFragmentSize(CommandBuffer b, int size) { }
        public static void SetShadingRateCombiner(CommandBuffer b, int stage, int how) { }
        public static void SetShadingRateImage(CommandBuffer b, ref RenderTargetIdentifier image) { }
        public static void ResetShadingRate(CommandBuffer b) { }
    }

    /// <summary>The settings of the renderer: one asset for the whole game, found by the renderer's name.</summary>
    [StandsIn("UnityEngine.Rendering.GraphicsSettings")]
    public static class NewSettings
    {
        static RenderPipelineGlobalSettings settings;
        internal static void Use(RenderPipelineAsset pipeline, RenderPipelineGlobalSettings found)
        {
            if (found.GetType().Namespace != pipeline.GetType().Namespace) return;    // another renderer's, left over in the project
            settings = found;
            var name = pipeline.GetType().FullName; if (!name.EndsWith("Asset", StringComparison.Ordinal)) return;
            typeof(GraphicsSettings).GetMethod("RegisterRenderPipeline", BindingFlags.NonPublic | BindingFlags.Static).Invoke(null, new object[] { name.Substring(0, name.Length - 5), found });
            var parts = NewSettingsParts.Of(found);
            Debug.Log("[Unidroid] engine bridge: the renderer's settings '" + found.name + "'" + (parts == null ? "" : ": " + parts.Count + " parts"));
        }
        public static UnityEngine.Object Internal_GetSettingsForRenderPipeline(string pipeline) => settings;
        public static UnityEngine.Object get_INTERNAL_currentRenderPipelineGlobalSettings() => settings;
        public static void set_INTERNAL_currentRenderPipelineGlobalSettings(UnityEngine.Object to) => settings = to as RenderPipelineGlobalSettings;
    }
    /// <summary>Its parts by their class: Unity makes this list when it loads the asset, which this engine doesn't know about.</summary>
    [StandsIn("UnityEngine.Rendering.RenderPipelineGlobalSettings")]
    public static class NewSettingsParts
    {
        static readonly Dictionary<Type, int> parts = new Dictionary<Type, int>();
        static object made; static int count;
        internal static IList Of(RenderPipelineGlobalSettings s)
        {
            for (var t = s.GetType(); t != null; t = t.BaseType)
                if (t.GetProperty("settingsList", BindingFlags.NonPublic | BindingFlags.Public | BindingFlags.Instance | BindingFlags.DeclaredOnly)?.GetValue(s) is IList list) return list;
            return null;
        }
        public static Dictionary<Type, int> get_settingsMap(RenderPipelineGlobalSettings s)
        {
            var list = Of(s);
            if (list == null || ReferenceEquals(made, list) && count == list.Count) return parts;
            made = list; count = list.Count; parts.Clear();
            for (int i = 0; i < list.Count; i++) if (list[i] != null) parts[list[i].GetType()] = i;
            return parts;
        }
        public static void RecreateSettingsMap(RenderPipelineGlobalSettings s) => made = null;
    }

    /// <summary>Names for groups of objects that lights can be told to leave out: the game's own aren't known here, so none is left out.</summary>
    [StandsIn("UnityEngine.RenderingLayerMask")]
    public static class NewLayers
    {
        public static int GetDefinedRenderingLayerCount() => 1;
        public static int GetLastDefinedRenderingLayerIndex() => 0;
        public static int GetRenderingLayerCount() => 32;
        public static string[] GetDefinedRenderingLayerNames() => new[] { "Default" };
        public static int[] GetDefinedRenderingLayerValues() => new[] { 1 };
        public static uint GetDefinedRenderingLayersCombinedMaskValue() => uint.MaxValue;
        public static uint Internal_GetDefaultRenderingLayerValue() => 1;
        public static string RenderingLayerToName(int layer) => layer == 0 ? "Default" : "";
        public static int NameToRenderingLayer(string name) => name == "Default" ? 0 : -1;
    }

    [StandsIn("UnityEngine.Experimental.Rendering.GraphicsFormatUtility")]
    public static class NewFormats { public static bool IsDepthStencilFormat(GraphicsFormat f) => GraphicsFormatUtility.IsDepthFormat(f) || GraphicsFormatUtility.IsStencilFormat(f); }

    // Since Unity 2023.2 a texture for depth only has no colour format at all; before, the colour format said "depth".
    [StandsIn("UnityEngine.Experimental.Rendering.GraphicsFormatUtility", OnlyDepth.Since)]
    public static class NewDepthFormats
    {
        public static GraphicsFormat GetGraphicsFormat(RenderTextureFormat f, bool srgb) => OnlyDepth.Is(f) ? GraphicsFormat.None : GraphicsFormatUtility.GetGraphicsFormat(f, srgb);
        public static GraphicsFormat GetGraphicsFormat(RenderTextureFormat f, RenderTextureReadWrite w) => OnlyDepth.Is(f) ? GraphicsFormat.None : GraphicsFormatUtility.GetGraphicsFormat(f, w);
    }
    [StandsIn("UnityEngine.RenderTextureDescriptor", OnlyDepth.Since)]
    public static class OnlyDepth
    {
        internal const string Since = "UnityEngine.RenderTexture::GetShadowSamplingModeForFormat";
        internal static bool Is(RenderTextureFormat f) => f == RenderTextureFormat.Depth || f == RenderTextureFormat.Shadowmap;
        public static void set_colorFormat(ref RenderTextureDescriptor d, RenderTextureFormat f)
        {
            d.shadowSamplingMode = f == RenderTextureFormat.Shadowmap ? ShadowSamplingMode.CompareDepths : ShadowSamplingMode.None;
            if (Is(f)) d.graphicsFormat = GraphicsFormat.None; else d.colorFormat = f;
        }
        public static RenderTextureDescriptor New(int w, int h, RenderTextureFormat f) => New(w, h, f, 0);
        public static RenderTextureDescriptor New(int w, int h, RenderTextureFormat f, int depth) => Made(new RenderTextureDescriptor(w, h, f, depth), f, depth);
        public static RenderTextureDescriptor New(int w, int h, RenderTextureFormat f, int depth, int mips) => Made(new RenderTextureDescriptor(w, h, f, depth, mips), f, depth);
        public static RenderTextureDescriptor New(int w, int h, RenderTextureFormat f, int depth, int mips, RenderTextureReadWrite c)
        {
            var d = Made(new RenderTextureDescriptor(w, h, f, depth, mips), f, depth);
            if (!Is(f)) { d.sRGB = c == RenderTextureReadWrite.sRGB || c == RenderTextureReadWrite.Default && QualitySettings.activeColorSpace == ColorSpace.Linear; }
            return d;
        }
        static RenderTextureDescriptor Made(RenderTextureDescriptor d, RenderTextureFormat f, int depth)
        {
            if (!Is(f)) return d;
            d.graphicsFormat = GraphicsFormat.None; d.shadowSamplingMode = f == RenderTextureFormat.Shadowmap ? ShadowSamplingMode.CompareDepths : ShadowSamplingMode.None;
            int bits = Math.Max(depth, 16); d.depthStencilFormat = GraphicsFormatUtility.GetDepthStencilFormat(bits, bits > 16 && f == RenderTextureFormat.Depth ? 8 : 0);
            return d;
        }
    }

    [StandsIn("UnityEngine.Graphics")]
    public static class NewGraphics { public static bool HasBackBufferDepthStencil() => true; }

    [StandsIn("UnityEngine.Screen")]
    public static class NewScreen
    {
        public static int GetMSAASamples() => 1;
        public static void SetMSAASamples(int samples) { }
    }

    /// <summary>Buffers the game writes into directly: here into a copy, which is then sent.</summary>
    [StandsIn("UnityEngine.GraphicsBuffer")]
    public static unsafe class NewGraphicsBuffer
    {
        struct Open { public IntPtr Copy; public int Offset, Size; }
        static readonly MethodInfo send = typeof(GraphicsBuffer).GetMethod("InternalSetNativeData", BindingFlags.NonPublic | BindingFlags.Instance);

        public static GraphicsBuffer New(GraphicsBuffer.Target target, int usage, int count, int stride) => new GraphicsBuffer(target, count, stride);
        public static int GetUsageFlags(GraphicsBuffer b) => 1;                                                                               // may be written into
        public static void* BeginBufferWrite(GraphicsBuffer b, int offset, int size)
        {
            ref var o = ref Side.At<Open>(b, -1, out _);
            if (o.Size < size) { if (o.Copy != IntPtr.Zero) Marshal.FreeHGlobal(o.Copy); o.Copy = Marshal.AllocHGlobal(size); o.Size = size; }
            o.Offset = offset; return (void*)o.Copy;
        }
        public static void EndBufferWrite(GraphicsBuffer b, int written)
        {
            ref var o = ref Side.At<Open>(b, -1, out _); if (written > 0 && o.Copy != IntPtr.Zero) send.Invoke(b, new object[] { o.Copy, 0, o.Offset, written, 1 });
        }
    }
}
