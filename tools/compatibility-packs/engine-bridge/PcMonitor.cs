using System.Collections.Generic;
using System.Linq;
using UnityEngine;
using UnityEngine.UI;

namespace Unidroid.Compat.EngineBridge
{
    /// <summary>
    /// A menu whose sizes are fixed numbers of pixels only fits the monitor it was made on. Made on a larger one than the usual
    /// 1920 x 1080, its buttons can lie below the edge of the picture, and a phone has no larger monitor to switch to. When none
    /// of a menu's buttons can be reached, and a picture as large as that other monitor lies behind them, everything measured in
    /// pixels is drawn smaller by the same factor from then on, as if that monitor was there.
    /// </summary>
    static class PcMonitor
    {
        static float factor = 1; static int loaded = -1;
        static readonly HashSet<int> done = new HashSet<int>();

        internal static void Start()
        {
            UnityEngine.SceneManagement.SceneManager.sceneLoaded += (_, __) => loaded = Time.frameCount;
            Canvas.willRenderCanvases += () =>
            {
                int since = Time.frameCount - loaded;
                if (share < 1 && (since <= 2 || since % 6 == 0)) try { Shrink(); } catch (System.Exception e) { share = 1; Debug.LogWarning("[Unidroid] engine bridge: menus keep their size in the smaller picture: " + e.Message); }
                if (loaded >= 0 && (since == 2 || since == 30 || since % 120 == 0 && (since <= 600 || factor != 1))) try { Look(); } catch (System.Exception e) { loaded = -1; Debug.LogWarning("[Unidroid] engine bridge: menus keep their size: " + e.Message); }
            };
        }

        static float share = PcLow.Height > 0 && PcLow.Full > PcLow.Height ? PcLow.Height / (float)PcLow.Full : 1; static readonly Dictionary<int, (Canvas, float)> shrunk = new Dictionary<int, (Canvas, float)>();
        static void Size(Canvas c, float to) { var s = c.GetComponent<CanvasScaler>(); if (s != null && s.enabled) s.scaleFactor = to; c.scaleFactor = to; }
        /// <summary>
        /// Low-end mode draws a smaller picture than the PC. Menus laid out in fixed pixels get smaller by as much, or half of them would lie
        /// outside. Not those the game has fitted to the screen itself.
        /// </summary>
        static void Shrink()
        {
            foreach (var c in Object.FindObjectsOfType<Canvas>())
            {
                if (shrunk.ContainsKey(c.GetInstanceID()) || !c.isRootCanvas || c.renderMode == RenderMode.WorldSpace) continue; bool ours = Fixed(c); float now = c.TryGetComponent<CanvasScaler>(out var s) && s.enabled ? s.scaleFactor : c.scaleFactor;
                ours = ours && !(now < 1 && Mathf.Abs(now / share - 1) < 0.03f); shrunk.Add(c.GetInstanceID(), (ours ? c : null, now)); if (!ours) continue; Size(c, now * share);
                if (shrunk.Count < 20) Debug.Log("[Unidroid] engine bridge: the menu '" + c.name + "' is laid out in fixed pixels and gets smaller with the picture");
            }
        }
        /// <summary>The game sizes its letters or menus by the screen: everything keeps the size it gave.</summary>
        internal static void FitsItself()
        {
            if (share == 1) return; share = 1; Debug.Log("[Unidroid] engine bridge: the game fits its menus to the picture itself");
            foreach (var (c, was) in shrunk.Values) if (c != null) Size(c, was);
        }

        static void Look()
        {
            var menus = Object.FindObjectsOfType<Canvas>().Where(c => c.isRootCanvas && c.renderMode != RenderMode.WorldSpace && Fixed(c)).ToList();
            if (factor == 1)
                foreach (var c in menus)
                {
                    var buttons = c.GetComponentsInChildren<Selectable>().Where(b => b.IsInteractable()).Select(b => On(c, (RectTransform)b.transform).center).ToList();
                    var screen = new Rect(0, 0, Screen.width, Screen.height);
                    if (buttons.Count == 0 || buttons.Any(screen.Contains)) continue;
                    var behind = c.GetComponentsInChildren<Graphic>().Select(g => On(c, g.rectTransform)).Where(r => (r.center - screen.center).magnitude < screen.height * 0.03f &&
                        r.width > screen.width * 1.2f && r.height > screen.height * 1.2f && r.width < screen.width * 4 && r.height < screen.height * 4 && buttons.Any(r.Contains)).OrderByDescending(r => r.height).ToList();
                    if (behind.Count == 0) continue;
                    factor = Mathf.Max(screen.width / behind[0].width, screen.height / behind[0].height);
                    Debug.Log("[Unidroid] engine bridge: the menus are made for a monitor of " + Mathf.RoundToInt(screen.width / factor) + "x" + Mathf.RoundToInt(screen.height / factor) + " and are drawn smaller");
                    break;
                }
            if (factor == 1) return;
            foreach (var c in menus)
            {
                if (!done.Add(c.GetInstanceID())) continue;
                var scaler = c.GetComponent<CanvasScaler>();
                if (scaler != null) scaler.scaleFactor *= factor; else c.scaleFactor *= factor;
            }
        }

        static bool Fixed(Canvas c) { var s = c.GetComponent<CanvasScaler>(); return s == null || !s.enabled || s.uiScaleMode == CanvasScaler.ScaleMode.ConstantPixelSize; }

        static readonly Vector3[] corners = new Vector3[4];
        static Rect On(Canvas c, RectTransform t)
        {
            t.GetWorldCorners(corners); var eye = c.renderMode == RenderMode.ScreenSpaceOverlay ? null : c.worldCamera;
            Vector2 a = RectTransformUtility.WorldToScreenPoint(eye, corners[0]), b = RectTransformUtility.WorldToScreenPoint(eye, corners[2]);
            return Rect.MinMaxRect(Mathf.Min(a.x, b.x), Mathf.Min(a.y, b.y), Mathf.Max(a.x, b.x), Mathf.Max(a.y, b.y));
        }
    }

    /// <summary>Called from the game's own code, where it reads the screen's size and sets sizes by it (EngineBridgeModule.Fitted).</summary>
    public static class PcFits { public static void Itself() => PcMonitor.FitsItself(); }
}
