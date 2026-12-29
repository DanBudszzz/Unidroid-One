using System;
using System.Collections.Generic;
using System.Reflection;
using UnityEngine;
using UnityEngine.UIElements;

namespace Unidroid.Compat.EngineBridge
{
    /// <summary>
    /// Drawing lines, curves and filled shapes in menus (Painter2D, since Unity 2022). Its functions are the game's; they pass
    /// everything on to the engine, and here is what stands for that: a pen that remembers the path and turns it into triangles.
    /// </summary>
    [StandsIn("UnityEngine.UIElements.UIPainter2D")]
    public static class NewPainter
    {
        internal sealed class Pen
        {
            public float Width, Miter, Opacity, DashOffset; public Color Line, Area; public Gradient Along; public int Join, Cap; public float[] Dashes;
            public readonly List<List<Vector2>> Paths = new List<List<Vector2>>(); public readonly HashSet<List<Vector2>> Closed = new HashSet<List<Vector2>>();
            public Pen() { Start(); }
            public void Start() { Width = 1; Miter = 10; Opacity = 1; DashOffset = 0; Line = Area = Color.black; Along = null; Join = Cap = 0; Dashes = null; Clear(); }
            public void Clear() { Paths.Clear(); Closed.Clear(); }
            public List<Vector2> Path => Paths.Count == 0 ? null : Paths[Paths.Count - 1];
            public Vector2 At => Path == null ? Vector2.zero : Closed.Contains(Path) ? Path[0] : Path[Path.Count - 1];
            public void Move(Vector2 p) { Paths.Add(new List<Vector2> { p }); }
            public void To(Vector2 p)
            {
                if (Path == null) { Move(p); return; }
                if (Closed.Contains(Path)) Move(Path[0]);
                if ((Path[Path.Count - 1] - p).sqrMagnitude > 1e-6f) Path.Add(p);
            }
        }
        static readonly Dictionary<IntPtr, Pen> pens = new Dictionary<IntPtr, Pen>(); static int made;
        internal static Pen Of(IntPtr h) { lock (pens) { if (!pens.TryGetValue(h, out var p)) pens[h] = p = new Pen(); return p; } }

        static IntPtr New() { lock (pens) { var h = new IntPtr(++made); pens[h] = new Pen(); return h; } }
        public static IntPtr Create(bool own) => New();
        public static IntPtr Create(float arcs) => New();
        public static void Destroy(IntPtr h) { lock (pens) pens.Remove(h); }
        public static void Reset(IntPtr h) => Of(h).Start();
        public static float GetLineWidth(IntPtr h) => Of(h).Width;
        public static void SetLineWidth(IntPtr h, float v) => Of(h).Width = v;
        public static Color GetStrokeColor(IntPtr h) => Of(h).Line;
        public static void SetStrokeColor(IntPtr h, Color v) { Of(h).Line = v; Of(h).Along = null; }
        public static Gradient GetStrokeGradient(IntPtr h) => Of(h).Along;
        public static void SetStrokeGradient(IntPtr h, Gradient v) => Of(h).Along = v;
        public static Color GetFillColor(IntPtr h) => Of(h).Area;
        public static void SetFillColor(IntPtr h, Color v) => Of(h).Area = v;
        public static int GetLineJoin(IntPtr h) => Of(h).Join;
        public static void SetLineJoin(IntPtr h, int v) => Of(h).Join = v;
        public static int GetLineCap(IntPtr h) => Of(h).Cap;
        public static void SetLineCap(IntPtr h, int v) => Of(h).Cap = v;
        public static float GetMiterLimit(IntPtr h) => Of(h).Miter;
        public static void SetMiterLimit(IntPtr h, float v) => Of(h).Miter = v;
        public static float GetOpacity(IntPtr h) => Of(h).Opacity;
        public static void SetOpacity(IntPtr h, float v) => Of(h).Opacity = v;
        public static float GetDashOffset(IntPtr h) => Of(h).DashOffset;
        public static void SetDashOffset(IntPtr h, float v) => Of(h).DashOffset = v;
        public static void SetDashGapPattern(IntPtr h, float dash, float gap) => Of(h).Dashes = dash > 0 && gap > 0 ? new[] { dash, gap } : null;
        public static void ClearSnapshots(IntPtr h) { }

        public static void BeginPath(IntPtr h) => Of(h).Clear();
        public static void ClosePath(IntPtr h) { var p = Of(h); if (p.Path != null && p.Path.Count > 1) p.Closed.Add(p.Path); }
        public static void MoveTo(IntPtr h, Vector2 at) => Of(h).Move(at);
        public static void LineTo(IntPtr h, Vector2 at) => Of(h).To(at);

        /// <summary>Angles grow clockwise, as the screen's y goes down.</summary>
        public static void Arc(IntPtr h, Vector2 middle, float radius, float from, float to, int back)
        {
            var p = Of(h); const float turn = 2 * Mathf.PI; float sweep = to - from;
            if (back == 0) { if (sweep >= turn) sweep = turn; else sweep = Mathf.Repeat(sweep, turn); }
            else { if (sweep <= -turn) sweep = -turn; else sweep = -Mathf.Repeat(-sweep, turn); }
            if (sweep == 0 && from != to) sweep = back == 0 ? turn : -turn;
            int n = Steps(Mathf.Abs(sweep) * radius, Mathf.Abs(sweep));
            for (int i = 0; i <= n; i++) { float a = from + sweep * i / n; p.To(middle + radius * new Vector2(Mathf.Cos(a), Mathf.Sin(a))); }
        }
        /// <summary>A rounded corner at <paramref name="corner"/>, on the way to <paramref name="end"/>.</summary>
        public static void ArcTo(IntPtr h, Vector2 corner, Vector2 end, float radius)
        {
            var p = Of(h); var a = p.At - corner; var b = end - corner; float half = Vector2.Angle(a, b) * Mathf.Deg2Rad / 2;
            if (p.Path == null || radius <= 0 || a.sqrMagnitude < 1e-6f || b.sqrMagnitude < 1e-6f || half < 1e-3f || half > Mathf.PI / 2 - 1e-3f) { p.To(corner); return; }
            a.Normalize(); b.Normalize(); float away = radius / Mathf.Tan(half); var middle = corner + (a + b).normalized * (radius / Mathf.Sin(half));
            Vector2 first = corner + a * away - middle, last = corner + b * away - middle; float sweep = Vector2.SignedAngle(first, last) * Mathf.Deg2Rad, start = Mathf.Atan2(first.y, first.x);
            int n = Steps(Mathf.Abs(sweep) * radius, Mathf.Abs(sweep));
            for (int i = 0; i <= n; i++) { float t = start + sweep * i / n; p.To(middle + radius * new Vector2(Mathf.Cos(t), Mathf.Sin(t))); }
        }
        public static void BezierCurveTo(IntPtr h, Vector2 a, Vector2 b, Vector2 end)
        {
            var p = Of(h); if (p.Path == null) p.Move(a); var s = p.At; int n = Steps((a - s).magnitude + (b - a).magnitude + (end - b).magnitude, 6);
            for (int i = 1; i <= n; i++) { float t = (float)i / n, u = 1 - t; p.To(u * u * u * s + 3 * u * u * t * a + 3 * u * t * t * b + t * t * t * end); }
        }
        public static void QuadraticCurveTo(IntPtr h, Vector2 a, Vector2 end) { var p = Of(h); if (p.Path == null) p.Move(a); var s = p.At; BezierCurveTo(h, s + (a - s) * 2 / 3, end + (a - end) * 2 / 3, end); }
        static int Steps(float length, float turned) => Mathf.Clamp(Mathf.CeilToInt(Mathf.Max(turned * 2, Mathf.Sqrt(length * Mathf.Max(turned, .1f)) * .9f)), 2, 96);

        public static Rect GetBBox(IntPtr h)
        {
            bool any = false; Vector2 a = default, b = default;
            foreach (var path in Of(h).Paths) foreach (var p in path) { a = any ? Vector2.Min(a, p) : p; b = any ? Vector2.Max(b, p) : p; any = true; }
            return Rect.MinMaxRect(a.x, a.y, b.x, b.y);
        }

        // ---- triangles ---------------------------------------------------------------------------------

        internal sealed class Shape
        {
            public readonly List<Vertex> Points = new List<Vertex>(); public readonly List<ushort> Corners = new List<ushort>();
            public int Add(Vector2 p, Color c) { Points.Add(new Vertex { position = new Vector3(p.x, p.y, Vertex.nearZ), tint = c }); return Points.Count - 1; }
            /// <summary>The engine shows triangles only from the front: clockwise.</summary>
            public void Face(int a, int b, int c)
            {
                Vector2 o = Points[a].position, u = (Vector2)Points[b].position - o, v = (Vector2)Points[c].position - o; float turn = u.x * v.y - u.y * v.x;
                if (turn == 0) return;
                Corners.Add((ushort)a); Corners.Add((ushort)(turn > 0 ? b : c)); Corners.Add((ushort)(turn > 0 ? c : b));
            }
            public void Four(int a, int b, int c, int d) { Face(a, b, c); Face(a, c, d); }
            public void Put(MeshGenerationContext to)
            {
                if (Corners.Count == 0) return;
                var m = to.Allocate(Points.Count, Corners.Count);
                foreach (var p in Points) m.SetNextVertex(p);
                foreach (var c in Corners) m.SetNextIndex(c);
            }
        }
        const int Most = 60000;
        static Vector2 Side(Vector2 d) => new Vector2(-d.y, d.x);
        static Color Clear(Color c) { c.a = 0; return c; }

        internal static void Stroke(Pen pen, MeshGenerationContext to)
        {
            var shape = new Shape();
            foreach (var path in pen.Paths)
                foreach (var (line, round) in Dashed(pen, path, pen.Closed.Contains(path)))
                {
                    if (shape.Points.Count + line.Count * 12 > Most) { shape.Put(to); shape = new Shape(); }
                    Line(shape, pen, line, round);
                }
            shape.Put(to);
        }

        static IEnumerable<(List<Vector2>, bool)> Dashed(Pen pen, List<Vector2> path, bool closed)
        {
            if (closed && path.Count > 2 && (path[0] - path[path.Count - 1]).sqrMagnitude < 1e-6f) { path = new List<Vector2>(path); path.RemoveAt(path.Count - 1); }
            if (path.Count < 2) yield break;
            if (pen.Dashes == null) { yield return (path, closed && path.Count > 2); yield break; }
            float total = 0; foreach (var d in pen.Dashes) total += d;
            if (!(total > .01f)) { yield return (path, closed); yield break; }
            int k = 0; float left = Mathf.Repeat(pen.DashOffset, total); while (left >= pen.Dashes[k]) { left -= pen.Dashes[k]; k = (k + 1) % pen.Dashes.Length; } left = pen.Dashes[k] - left;
            var part = new List<Vector2> { path[0] };
            for (int i = 0; i < path.Count - (closed ? 0 : 1); i++)
            {
                Vector2 a = path[i], b = path[(i + 1) % path.Count]; float length = (b - a).magnitude, at = 0;
                while (length - at > left)
                {
                    at += left; var p = Vector2.Lerp(a, b, at / length);
                    if (k % 2 == 0) { part.Add(p); if (part.Count > 1) yield return (part, false); }
                    part = new List<Vector2> { p }; k = (k + 1) % pen.Dashes.Length; left = Mathf.Max(pen.Dashes[k], .01f);
                }
                left -= length - at; part.Add(b);
            }
            if (k % 2 == 0 && part.Count > 1) yield return (part, false);
        }

        /// <summary>A band along the line with an edge that fades out over one point. Corners that turn little share their points; at sharp ones the bands end and the gap is filled.</summary>
        static void Line(Shape s, Pen pen, List<Vector2> p, bool closed)
        {
            int n = p.Count, parts = closed ? n : n - 1; float total = 0, done = 0; for (int i = 0; i < parts; i++) total += (p[(i + 1) % n] - p[i]).magnitude;
            float half = pen.Width / 2, core = Mathf.Max(half - .5f, 0), strength = pen.Opacity * Mathf.Min(1, pen.Width); if (half <= 0 || total <= 0) return;
            Color At(float t) { var c = pen.Along != null ? pen.Along.Evaluate(t / total) : pen.Line; c.a *= strength; return c; }
            int[] Across(Vector2 at, Vector2 side, float stretch, Color c) => new[] { s.Add(at - side * ((half + .5f) * stretch), Clear(c)), s.Add(at - side * (core * stretch), c), s.Add(at + side * (core * stretch), c), s.Add(at + side * ((half + .5f) * stretch), Clear(c)) };
            void Band(int[] a, int[] b) { for (int k = 0; k < 3; k++) s.Four(a[k], a[k + 1], b[k + 1], b[k]); }
            void Fan(Vector2 at, Vector2 from, Vector2 end, Color c)            // both seen from the middle; the shorter way round
            {
                float sweep = Vector2.SignedAngle(from, end) * Mathf.Deg2Rad, start = Mathf.Atan2(from.y, from.x); int k = Steps(half * Mathf.Abs(sweep), Mathf.Abs(sweep));
                int middle = s.Add(at, c), inner = -1, outer = -1;
                for (int i = 0; i <= k; i++)
                {
                    float a = start + sweep * i / k; var d = new Vector2(Mathf.Cos(a), Mathf.Sin(a)); int x = s.Add(at + d * core, c), y = s.Add(at + d * (half + .5f), Clear(c));
                    if (i > 0) { s.Face(middle, inner, x); s.Four(inner, outer, y, x); }
                    inner = x; outer = y;
                }
            }
            Vector2 Way(int i) => (p[(i + 1) % n] - p[i % n]).normalized;
            void Cap(Vector2 at, Vector2 outwards, int[] edge, Color c)
            {
                var side = Side(outwards);
                if (pen.Cap == 1) { Fan(at, -side, outwards, c); Fan(at, outwards, side, c); return; }
                var end = new[] { s.Add(at + outwards * .5f - side * (half + .5f), Clear(c)), s.Add(at + outwards * .5f - side * core, Clear(c)), s.Add(at + outwards * .5f + side * core, Clear(c)), s.Add(at + outwards * .5f + side * (half + .5f), Clear(c)) };
                Band(new[] { s.Add(at - side * (half + .5f), Clear(c)), s.Add(at - side * core, c), s.Add(at + side * core, c), s.Add(at + side * (half + .5f), Clear(c)) }, end);
            }
            // how a corner looks from the piece before and the one after
            (int[], int[]) Corner(int i, Color c)
            {
                Vector2 a = Way((i - 1 + n) % n), b = Way(i); float cos = Vector2.Dot(a, b); var middle = (a + b).normalized; float stretch = 1 / Mathf.Max(Vector2.Dot(middle, a), 1e-4f);
                float shortest = Mathf.Min((p[i] - p[(i - 1 + n) % n]).magnitude, (p[(i + 1) % n] - p[i]).magnitude);
                bool share = cos > .7f || pen.Join == 0 && stretch <= pen.Miter;
                if (share && (half * stretch < shortest * 2 || cos > .95f)) { var one = Across(p[i], Side(middle), stretch, c); return (one, one); }
                var before = Across(p[i], Side(a), 1, c); var after = Across(p[i], Side(b), 1, c);
                float turn = a.x * b.y - a.y * b.x; var outer = turn > 0 ? -1 : 1; Vector2 u = Side(a) * outer, v = Side(b) * outer;
                if (pen.Join == 2) Fan(p[i], u, v, c);
                else
                {
                    int o = s.Add(p[i], c), x = s.Add(p[i] + u * half, c), y = s.Add(p[i] + v * half, c); s.Face(o, x, y);
                    if (pen.Join == 0 && stretch <= pen.Miter) s.Face(x, s.Add(p[i] + (u + v).normalized * (half * stretch), c), y);
                }
                return (before, after);
            }
            var tint = At(0); int[] first, last = null;
            if (closed) (last, first) = Corner(0, tint); else { first = Across(p[0], Side(Way(0)), 1, tint); Cap(p[0], -Way(0), first, tint); }
            var now = first;
            for (int i = 0; i < parts; i++)
            {
                done += (p[(i + 1) % n] - p[i]).magnitude; tint = At(done);
                if (i == parts - 1) { if (!closed) { last = Across(p[n - 1], Side(Way(i)), 1, tint); Cap(p[n - 1], Way(i), last, tint); } Band(now, last); break; }
                var (before, after) = Corner(i + 1, tint); Band(now, before); now = after;
            }
        }

        struct Edge { public Vector2 A, B; public int Up; public float X(float y) => A.x + (B.x - A.x) * (y - A.y) / (B.y - A.y); }

        /// <summary>Cut into slices at every height where something begins, ends or crosses; between those a slice is a row of simple pieces.</summary>
        internal static void Fill(Pen pen, bool oddEven, MeshGenerationContext to)
        {
            var edges = new List<Edge>(); var heights = new List<float>();
            foreach (var path in pen.Paths)
                for (int i = 0; i < path.Count && path.Count > 2; i++)
                {
                    Vector2 a = path[i], b = path[(i + 1) % path.Count]; heights.Add(a.y);
                    if (a.y != b.y) edges.Add(a.y < b.y ? new Edge { A = a, B = b, Up = 1 } : new Edge { A = b, B = a, Up = -1 });
                }
            if (edges.Count < 2) return;
            if (edges.Count <= 600)
                for (int i = 0; i < edges.Count; i++)
                    for (int j = i + 1; j < edges.Count; j++)
                    {
                        Edge e = edges[i], f = edges[j]; float top = Mathf.Max(e.A.y, f.A.y), bottom = Mathf.Min(e.B.y, f.B.y); if (!(bottom > top)) continue;
                        float d0 = e.X(top) - f.X(top), d1 = e.X(bottom) - f.X(bottom); if (d0 * d1 < 0) heights.Add(top + (bottom - top) * d0 / (d0 - d1));
                    }
            heights.Sort(); edges.Sort((x, y) => x.A.y.CompareTo(y.A.y));
            var color = pen.Area; color.a *= pen.Opacity; var shape = new Shape(); var active = new List<Edge>(); int next = 0; float y0 = heights[0];
            foreach (var y1 in heights)
            {
                if (y1 - y0 < 1e-4f) continue;
                float mid = (y0 + y1) / 2;
                while (next < edges.Count && edges[next].A.y < mid) active.Add(edges[next++]);
                active.RemoveAll(e => e.B.y <= mid); active.Sort((a, b) => a.X(mid).CompareTo(b.X(mid)));
                int inside = 0;
                for (int i = 0; i + 1 < active.Count; i++)
                {
                    inside += active[i].Up; if (oddEven ? i % 2 != 0 : inside == 0) continue;
                    if (shape.Points.Count > Most) { shape.Put(to); shape = new Shape(); }
                    Edge l = active[i], r = active[i + 1];
                    shape.Four(shape.Add(new Vector2(l.X(y0), y0), color), shape.Add(new Vector2(r.X(y0), y0), color), shape.Add(new Vector2(r.X(y1), y1), color), shape.Add(new Vector2(l.X(y1), y1), color));
                }
                y0 = y1;
            }
            if (color.a > .99f)                                                   // a soft edge; over itself it doesn't show
            {
                var soft = new Pen { Width = 1, Line = color };
                foreach (var path in pen.Paths)
                {
                    if (path.Count < 3) continue;
                    if (shape.Points.Count + path.Count * 12 > Most) { shape.Put(to); shape = new Shape(); }
                    Line(shape, soft, (path[0] - path[path.Count - 1]).sqrMagnitude < 1e-6f ? path.GetRange(0, path.Count - 1) : path, true);
                }
            }
            shape.Put(to);
        }
    }

    [StandsIn("UnityEngine.UIElements.Painter2D")]
    public static class NewPaint
    {
        const BindingFlags All = BindingFlags.Instance | BindingFlags.NonPublic | BindingFlags.Public;
        static FieldInfo handle, context, address;
        static NewPainter.Pen Pen(object painter, out MeshGenerationContext to)
        {
            if (handle == null || handle.DeclaringType != painter.GetType()) { handle = painter.GetType().GetField("m_Handle", All); context = painter.GetType().GetField("m_Ctx", All); address = handle.FieldType.GetField("m_Handle", All); }
            to = context.GetValue(painter) as MeshGenerationContext; var h = handle.GetValue(painter);
            return NewPainter.Of((IntPtr)(address == null ? h : address.GetValue(h)));
        }
        public static bool ValidateState(object painter) => true;
        public static void Stroke(object painter) { var p = Pen(painter, out var to); if (to != null) NewPainter.Stroke(p, to); }
        public static void Fill(object painter, int rule) { var p = Pen(painter, out var to); if (to != null) NewPainter.Fill(p, rule == 1, to); }
    }
}
