using System;

namespace Unidroid.Controls
{
    public class State
    {
        int[] state, previous;
        public bool PointerActive { get; private set; }
        public float X => state == null ? .5f : state[2] / 1000000f;
        public float Y => state == null ? .5f : state[3] / 1000000f;
        public int Wheel => state == null ? 0 : state[4];
        public int FrameLimit => state != null && (state[5] == 30 || state[5] == 60) ? state[5] : 0;
        public int RenderScale => state != null && (state[6] == 50 || state[6] == 75) ? state[6] : 100;
        public bool CompactMemory => state != null && state[7] == 1;
        public void Set(int[] next)
        {
            if (next == null || next.Length != 296 || next[0] != 1) { Clear(); return; }
            previous = state;
            PointerActive = next[1] != 0 || (state != null && state[1] != 0); state = next;
        }
        public void Clear() { state = previous = null; PointerActive = false; }
        public bool Mouse(int button) => state != null && button >= 0 && button <= 1 && (state[1] & (1 << button)) != 0;
        public bool Key(int key)
        {
            return state != null && key > 0 && key < 289 && state[7 + key] != 0;
        }
        public bool KeyDown(int key) => Key(key) && !(previous != null && key > 0 && key < 289 && previous[7 + key] != 0);
        public bool KeyUp(int key) => !Key(key) && previous != null && key > 0 && key < 289 && previous[7 + key] != 0;
        public bool MouseDown(int button) => Mouse(button) && !(previous != null && (previous[1] & (1 << button)) != 0);
        public bool MouseUp(int button) => button >= 0 && button <= 1 && !Mouse(button) && previous != null && (previous[1] & (1 << button)) != 0;
    }
    public sealed class FrameStats
    {
        public int Count, Over33, Over50, Over100;
        public double Total, Peak;
        public void Add(double ms)
        {
            if (ms < 0 || double.IsNaN(ms) || double.IsInfinity(ms)) return;
            Count++; Total += ms; Peak = Math.Max(Peak, ms);
            if (ms > 33.334) Over33++; if (ms > 50) Over50++; if (ms > 100) Over100++;
        }
        public void Clear() { Count = Over33 = Over50 = Over100 = 0; Total = Peak = 0; }
    }
    public sealed class FrameMeter
    {
        bool started;
        int lastFrame, count;
        double start, previous, peak;
        public double Fps { get; private set; }
        public double PeakMs { get; private set; }
        public bool Step(int frame, double timeMs)
        {
            if (!started) { started = true; lastFrame = frame; start = previous = timeMs; return false; }
            if (frame == lastFrame) return false;
            lastFrame = frame; count++;
            peak = Math.Max(peak, timeMs - previous); previous = timeMs;
            double elapsed = timeMs - start;
            if (elapsed < 1000) return false;
            Fps = count * 1000.0 / elapsed; PeakMs = peak;
            count = 0; peak = 0; start = timeMs; return true;
        }
        public void Clear() { started = false; count = 0; peak = Fps = PeakMs = 0; }
    }
}
