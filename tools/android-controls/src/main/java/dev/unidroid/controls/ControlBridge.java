package dev.unidroid.controls;

/** Process-local input mailbox. A compatible game pack polls once per game frame. */
public final class ControlBridge {
    private static final boolean[] held = new boolean[289], pending = new boolean[289];
    private static int mouse, mousePending, x = 500000, y = 500000, wheel, frameLimit;
    private static int renderScale = 100, memoryMode, features;
    private static long lastPoll;
    private static java.util.function.Consumer<String> notifier;
    private ControlBridge() { }
    public static synchronized void key(int code, boolean down) {
        if (code >= 1001 && code <= 1002) {
            int bit = 1 << (code - 1001);
            if (down) { mouse |= bit; mousePending |= bit; } else mouse &= ~bit;
        } else if (code > 0 && code < held.length) {
            held[code] = down; if (down) pending[code] = true;
        }
    }
    public static synchronized void pointer(float nx, float ny) {
        x = Math.round(Math.max(0, Math.min(1, nx)) * 1000000);
        y = Math.round(Math.max(0, Math.min(1, ny)) * 1000000);
    }
    public static synchronized void scroll(int value) { wheel = Math.max(-10, Math.min(10, wheel + value)); }
    public static synchronized void limit(int value) { frameLimit = value == 30 || value == 60 ? value : 0; }
    public static synchronized void settings(int limit, int scale, int memory) {
        limit(limit); renderScale = scale == 50 || scale == 75 ? scale : 100; memoryMode = memory == 1 ? 1 : 0;
    }
    public static synchronized void registerFeatures(int supported) { features |= supported & 7; }
    public static synchronized int features() { return features; }
    public static synchronized void reset() {
        java.util.Arrays.fill(held, false); java.util.Arrays.fill(pending, false);
        mouse = mousePending = wheel = 0;
    }
    public static synchronized int[] poll() {
        int[] state = new int[296]; state[0] = 1; state[1] = mouse | mousePending;
        state[2] = x; state[3] = y; state[4] = wheel; state[5] = frameLimit;
        // Reserved fields preserve the version-1 input packet and all key indices.
        state[6] = renderScale; state[7] = memoryMode;
        for (int code = 1; code < held.length; code++) state[7 + code] = held[code] || pending[code] ? 1 : 0;
        java.util.Arrays.fill(pending, false); mousePending = wheel = 0;
        lastPoll = System.nanoTime(); return state;
    }
    public static synchronized boolean connected() { return lastPoll != 0 && System.nanoTime() - lastPoll < 3000000000L; }
    public static synchronized void setNotifier(java.util.function.Consumer<String> value) { notifier = value; }
    public static void notice(String text) {
        java.util.function.Consumer<String> callback;
        synchronized (ControlBridge.class) { callback = notifier; }
        if (callback != null) callback.accept(text);
    }
}
