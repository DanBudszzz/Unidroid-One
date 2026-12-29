package dev.unidroid.controls;

import android.os.SystemClock;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.KeyEvent;
import android.view.MotionEvent;
import java.util.HashMap;
import java.util.Map;

/** Turns held keys and mouse buttons into what Android would send for a real keyboard and mouse. Knows no views, so it can be tried on the engine alone. */
public final class ControlSender {
    public interface Target { boolean inject(InputEvent event); }
    /** The game's picture on the screen, in the screen's pixels. */
    public interface Size { int width(); int height(); }
    public static final int LEFT = 1001, RIGHT = 1002;
    private final Target target; private final Size size;
    private final Map<Integer, Long> since = new HashMap<>();
    private int buttons; private long mouseSince; private float x, y; private boolean known;

    public ControlSender(Target target, Size size) { this.target = target; this.size = size; }

    /** Where the finger was last: a click or a turn of the wheel happens there. */
    public void at(float px, float py) { x = px; y = py; known = true; }

    public void key(int code, boolean down, int meta) {
        ControlBridge.key(code, down);
        if (code >= LEFT) {
            int flag = code == LEFT ? MotionEvent.BUTTON_PRIMARY : MotionEvent.BUTTON_SECONDARY, previous = buttons;
            if (down) buttons |= flag; else buttons &= ~flag;
            if (previous == 0 && buttons != 0) mouseSince = SystemClock.uptimeMillis();
            mouse(buttons == 0 ? MotionEvent.ACTION_UP : previous == 0 ? MotionEvent.ACTION_DOWN : MotionEvent.ACTION_MOVE, 0);
            return;
        }
        long time = SystemClock.uptimeMillis(); if (down) since.put(code, time);
        Long start = since.get(code);
        target.inject(new KeyEvent(start == null ? time : start, time, down ? KeyEvent.ACTION_DOWN : KeyEvent.ACTION_UP, code, 0, meta, -1, 0, 0, InputDevice.SOURCE_KEYBOARD));
        if (!down) since.remove(code);
    }
    public void wheel(int turns) { mouse(MotionEvent.ACTION_SCROLL, turns); }
    public void drag() { mouse(MotionEvent.ACTION_MOVE, 0); }

    private void mouse(int action, float wheel) {
        if (!known) { x = size.width() / 2f; y = size.height() / 2f; }
        ControlBridge.pointer(x / Math.max(1, size.width()), y / Math.max(1, size.height()));
        if (wheel != 0) ControlBridge.scroll(wheel > 0 ? 1 : -1);
        MotionEvent.PointerProperties p = new MotionEvent.PointerProperties(); p.id = 0; p.toolType = MotionEvent.TOOL_TYPE_MOUSE;
        MotionEvent.PointerCoords c = new MotionEvent.PointerCoords(); c.x = x; c.y = y;
        c.pressure = buttons == 0 ? 0 : 1; c.size = 1; c.setAxisValue(MotionEvent.AXIS_VSCROLL, wheel);
        long now = SystemClock.uptimeMillis();
        MotionEvent event = MotionEvent.obtain(mouseSince == 0 ? now : mouseSince, now, action, 1,
            new MotionEvent.PointerProperties[]{p}, new MotionEvent.PointerCoords[]{c}, 0, buttons, 1, 1, 0, 0, InputDevice.SOURCE_MOUSE, 0);
        try { target.inject(event); } finally { event.recycle(); }
    }
}
