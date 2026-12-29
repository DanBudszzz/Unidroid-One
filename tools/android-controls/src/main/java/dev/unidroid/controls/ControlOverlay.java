package dev.unidroid.controls;

import android.app.Activity;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** The buttons over a game and the handle of its menu: a normal view, so only the buttons take touches and no permission is needed. Everything with words in it belongs to [Screens]. */
public final class ControlOverlay extends FrameLayout {
    /** What the app shows around the buttons. Without it the handle only shows and hides them. */
    public interface Screens {
        /** The handle was tapped. */
        void menu();
        /** A button was tapped while they are arranged. */
        void button(ControlLayout.Element element);
        /** Arranging or trying began or ended. */
        void mode();
        /** While trying: something was pressed or let go. */
        void tried(String binding, boolean down);
        void note(String text);
    }
    private static final int DARK = 0xff14181d, LIGHT = 0xffedf1f5, YELLOW = 0xffffcb1f, ON_YELLOW = 0xff1c1703;
    public final Activity activity;
    private ControlLayout layout;
    private final ControlStore store;
    private final View game;
    private final boolean preview;
    private Screens screens;
    private List<String> heard = Collections.emptyList();
    private final Handler hand = new Handler(Looper.getMainLooper());
    private final Map<String, Runnable> taps = new HashMap<>();
    private final ControlInputState input;
    private final ControlSender sender;
    private final ArrayList<ControlView> controls = new ArrayList<>();
    private ControlLayout before;
    private ControlLayout.Element chosen;
    private boolean editing, testing, editingBeforeTest, rightArmed, aiming, mouseGesture, gameGesture, unreadable;
    private int aimingPointer = -1;
    private View handle, under;
    private int insetLeft, insetRight, insetTop, insetBottom;

    public ControlOverlay(Activity activity, View game, ControlSender.Target target, ControlStore store, boolean visible, boolean preview) {
        super(activity); this.activity = activity; this.game = game; this.store = store; this.preview = preview;
        String problem = null;
        try { layout = store.load(visible); } catch (IOException e) { layout = ControlLayout.defaults(visible); unreadable = true; problem = e.getMessage(); }
        if (problem != null) android.util.Log.w("Unidroid", "controls: " + problem);
        setMotionEventSplittingEnabled(true); setFocusable(false); setClipChildren(true);
        sender = new ControlSender(target, new ControlSender.Size() { public int width() { return game.getWidth(); } public int height() { return game.getHeight(); } });
        input = new ControlInputState(this::key);
        if (!preview) { ControlBridge.reset(); ControlBridge.settings(layout.frameLimit, layout.renderScale, layout.memoryMode); ControlBridge.setNotifier(text -> activity.runOnUiThread(() -> note(text))); }
        refresh();
        setOnApplyWindowInsetsListener((v, insets) -> {
            if (Build.VERSION.SDK_INT >= 28) { android.view.DisplayCutout c = insets.getDisplayCutout(); insetLeft = c == null ? 0 : c.getSafeInsetLeft(); insetRight = c == null ? 0 : c.getSafeInsetRight(); insetTop = c == null ? 0 : c.getSafeInsetTop(); insetBottom = c == null ? 0 : c.getSafeInsetBottom(); }
            place(); for (int i = 0; i < getChildCount(); i++) getChildAt(i).dispatchApplyWindowInsets(insets); return insets;
        });
    }

    // ---- for the app's screens ----

    public void setScreens(Screens s) { screens = s; if (unreadable) note("The saved buttons can't be read. These are the ones everybody starts with."); }
    public ControlLayout layout() { return layout; }
    /** Something that stands behind the buttons while they are arranged; null takes it away. */
    public void setUnder(View v) { if (under != null) removeView(under); under = v; if (v != null) addView(v, 0, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, android.view.Gravity.CENTER)); }
    /** What this game listens to (ControlKeys.heard); empty as long as nobody knows. */
    public void setHeard(List<String> list) { heard = list; if (!editing && !testing && layout.grow(list)) changed(); }
    public List<String> heard() { return heard; }
    public boolean isPreview() { return preview; }
    public boolean isArranging() { return editing; }
    public boolean isTrying() { return testing; }
    public int inset(boolean end) { return end ? insetRight : insetLeft; }
    /** The button whose settings are open: it is marked. */
    public void choose(ControlLayout.Element e) { chosen = e; for (ControlView v : controls) v.invalidate(); }
    /** Where on the screen this button is: false for the left half. */
    public boolean onTheRight(ControlLayout.Element e) { for (ControlView v : controls) if (v.element == e) return v.getX() + v.getWidth() / 2f > getWidth() / 2f; return e.x > .5f; }

    /** Whether a button would be alone at this place (0 to 1, as in the file). */
    public boolean isFree(ControlLayout.Element e, float x, float y) {
        float one = getResources().getDisplayMetrics().density, w = usableWidth() / one, h = usableHeight() / one, l = x * (w - e.width), t = y * (h - e.height);
        for (ControlLayout.Element o : layout.current().elements) { float ol = o.x * (w - o.width), ot = o.y * (h - o.height); if (l < ol + o.width + 4 && ol < l + e.width + 4 && t < ot + o.height + 4 && ot < t + e.height + 4) return false; }
        return true;
    }

    public void show(boolean on) {
        // the first time, the buttons are the ones this game listens to, if that is known
        if (on && heard.size() > 1 && layout.untouched()) { ControlLayout.Profile p = ControlLayout.fitted(heard); if (p.elements.size() > 1) { layout.profiles.clear(); layout.profiles.add(p); layout.selected = p.id; } }
        layout.visible = on; changed();
    }
    public void arrange() { if (testing) endTry(); releaseInputs(); if (!editing) before = layout.copy(); editing = true; refresh(); if (screens != null) screens.mode(); }
    /** Everything is kept as it is changed; this only ends arranging. */
    public void done() { releaseInputs(); chosen = null; before = null; editing = false; save(); refresh(); if (screens != null) screens.mode(); }
    /** Whether something is different from when arranging began. */
    public boolean differs() { try { return before != null && !before.encode().equals(layout.encode()); } catch (org.json.JSONException e) { return true; } }
    public void undo() { if (before == null) return; layout = before; before = layout.copy(); chosen = null; changed(); }
    /** Something about the buttons was changed: keep it and draw them anew. */
    public void changed() { releaseInputs(); refresh(); save(); if (!preview) ControlBridge.settings(layout.frameLimit, layout.renderScale, layout.memoryMode); }
    /** While a slider moves: the same buttons, drawn again. */
    public void restyle() { place(); for (ControlView v : controls) { v.describe(); v.invalidate(); } }
    public void tryOut() { if (testing) return; releaseInputs(); editingBeforeTest = editing; editing = false; testing = true; refresh(); if (screens != null) screens.mode(); }
    public void endTry() { if (!testing) return; releaseInputs(); testing = false; editing = editingBeforeTest; refresh(); if (screens != null) screens.mode(); }
    /** One short press of something that needs no button of its own. */
    public void press(String binding) { ControlLayout.Element e = new ControlLayout.Element(); e.id = "menu"; e.binding = binding; e.mode = "tap"; activate(e, true); }

    /** Keeps what a slider has changed. */
    public void keep() { save(); }
    private void save() {
        if (unreadable) try { store.preserveUnreadable(); unreadable = false; } catch (IOException e) { note(e.getMessage()); return; }
        try { store.save(layout); } catch (IOException e) { note("The buttons were not saved: " + e.getMessage()); }
    }
    private void note(String text) { if (screens != null && text != null) screens.note(text); }
    int dp(float value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private int usableWidth() { return Math.max(1, getWidth() - insetLeft - insetRight - dp(16)); }
    private int usableHeight() { return Math.max(1, getHeight() - insetTop - insetBottom - dp(16)); }
    private static float fraction(float value, float travel) { return travel <= 0 ? 0 : Math.max(0, Math.min(1, value / travel)); }

    private void refresh() {
        for (ControlView v : controls) removeView(v); controls.clear(); if (handle != null) removeView(handle);
        setClickable(editing || testing); int at = under == null ? 0 : 1;
        if (layout.visible || editing || testing) for (ControlLayout.Element e : layout.current().elements) { ControlView v = new ControlView(e); controls.add(v); addView(v, at++, new LayoutParams(dp(e.width), dp(e.height))); }
        handle = null;
        if (!testing && !preview && !editing) { handle = new Handle(); addView(handle, at, new LayoutParams(dp(48), dp(48))); }
        place(); post(this::place);
    }
    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) { super.onSizeChanged(w, h, oldw, oldh); post(this::place); }
    private void place() {
        if (getWidth() == 0 || getHeight() == 0) return;
        int width = usableWidth(), height = usableHeight(), left = insetLeft + dp(8), top = insetTop + dp(8);
        for (ControlView v : controls) { int w = Math.min(width, dp(v.element.width)), h = Math.min(height, dp(v.element.height)); put(v, w, h, left + Math.round(v.element.x * (width - w)), top + Math.round(v.element.y * (height - h))); }
        if (handle != null) put(handle, dp(48), dp(48), left + Math.round(layout.menuX * Math.max(0, width - dp(48))), top + Math.round(layout.menuY * Math.max(0, height - dp(48))));
    }
    private static void put(View v, int w, int h, int x, int y) {
        LayoutParams p = (LayoutParams)v.getLayoutParams(); if (p.width == w && p.height == h && p.leftMargin == x && p.topMargin == y && p.gravity == (android.view.Gravity.TOP | android.view.Gravity.LEFT)) return;
        p.width = w; p.height = h; p.leftMargin = x; p.topMargin = y; p.gravity = android.view.Gravity.TOP | android.view.Gravity.LEFT; v.setLayoutParams(p);
    }
    static Typeface heavy(int weight) { return Build.VERSION.SDK_INT >= 28 ? Typeface.create(Typeface.DEFAULT, weight, false) : Typeface.DEFAULT_BOLD; }
    private static int fade(int color, float share) { return color & 0xffffff | Math.round(255 * share) << 24; }

    // ---- pressing ----

    public void releaseInputs() {
        hand.removeCallbacksAndMessages(null); taps.clear(); if (input != null) input.releaseAll();
        if (!preview) ControlBridge.reset();
        rightArmed = aiming = mouseGesture = gameGesture = false; aimingPointer = -1;
        for (ControlView v : controls) { v.tracking = -1; v.invalidate(); }
    }
    @Override protected void onDetachedFromWindow() { releaseInputs(); if (!preview) ControlBridge.setNotifier(null); super.onDetachedFromWindow(); }
    private void key(int code, boolean down, int meta) {
        if (testing) { if (screens != null) screens.tried(code == ControlSender.LEFT ? "click:left" : code == ControlSender.RIGHT ? "click:right" : "key:" + code, down); return; }
        if (!preview) sender.key(code, down, meta);
    }
    private void wheel(String binding) { if (testing) { if (screens != null) { screens.tried(binding, true); } } else if (!preview) sender.wheel(binding.equals("wheel:up") ? 1 : -1); }
    private void activate(ControlLayout.Element e, boolean once) {
        String binding = e.binding, owner = "button:" + e.id;
        if (binding.equals("aim:right")) { rightArmed = !rightArmed; if (testing) { if (screens != null) screens.tried(binding, rightArmed); } else if (rightArmed) note("Now tap where the right click goes."); }
        else if (binding.startsWith("wheel:")) {
            wheel(binding);   // held, it goes on turning, as a finger on a real wheel does
            if (!once) { Runnable more = new Runnable() { public void run() { wheel(binding); hand.postDelayed(this, 110); } }; Runnable old = taps.put(owner, more); if (old != null) hand.removeCallbacks(old); hand.postDelayed(more, 400); }
        } else {
            Runnable old = taps.remove(owner); if (old != null) { hand.removeCallbacks(old); input.release(owner); }
            input.press(owner, binding, e.mode.equals("toggle") && !once);
            if (e.mode.equals("tap") || once) { Runnable release = () -> { input.release(owner); taps.remove(owner); redraw(); }; taps.put(owner, release); hand.postDelayed(release, 100); }
        }
        redraw();
    }
    private void redraw() { for (ControlView v : controls) v.invalidate(); }

    /** Called before Activity.dispatchTouchEvent: the pointer stays where a finger was last, and an armed right click takes the next tap. */
    public boolean gameTouch(MotionEvent event) {
        if (editing || preview || testing) return false;
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) { gameGesture = !hitsOverlay(event, 0); mouseGesture = gameGesture && rightArmed; }
        // a second finger on the game while the first holds a button
        if (action == MotionEvent.ACTION_POINTER_DOWN && !gameGesture && !hitsOverlay(event, event.getActionIndex())) at(event, event.getActionIndex());
        if (!gameGesture) return false;
        int pointer = aimingPointer < 0 ? 0 : event.findPointerIndex(aimingPointer); if (pointer >= 0) at(event, pointer);
        if (!mouseGesture) { if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) gameGesture = false; return false; }
        switch (action) {
            case MotionEvent.ACTION_DOWN: aiming = true; aimingPointer = event.getPointerId(0); input.press("aim", "click:right", false); break;
            case MotionEvent.ACTION_MOVE: if (aiming && pointer < 0) { input.release("aim"); aiming = rightArmed = false; } else if (aiming) sender.drag(); break;
            case MotionEvent.ACTION_POINTER_UP: if (event.getPointerId(event.getActionIndex()) == aimingPointer) { input.release("aim"); aiming = rightArmed = false; } break;
            case MotionEvent.ACTION_UP: case MotionEvent.ACTION_CANCEL: input.release("aim"); aiming = rightArmed = mouseGesture = gameGesture = false; aimingPointer = -1; redraw(); break;
        }
        return true;
    }
    private void at(MotionEvent event, int pointer) {
        int[] corner = new int[2]; game.getLocationOnScreen(corner);
        sender.at(event.getRawX() + event.getX(pointer) - event.getX(0) - corner[0], event.getRawY() + event.getY(pointer) - event.getY(0) - corner[1]);
    }
    private boolean hitsOverlay(MotionEvent event, int pointer) {
        int[] p = new int[2]; float x = event.getRawX() + event.getX(pointer) - event.getX(0), y = event.getRawY() + event.getY(pointer) - event.getY(0);
        for (int i = 0; i < getChildCount(); i++) { View v = getChildAt(i); if (!v.isShown()) continue; v.getLocationOnScreen(p); if (x >= p[0] && x < p[0] + v.getWidth() && y >= p[1] && y < p[1] + v.getHeight()) return true; }
        return false;
    }

    // ---- what is drawn ----

    /** Three lines on a dark spot. It steps back after a moment, so that it isn't part of the picture. */
    private final class Handle extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG); private float x, y, startX, startY; private boolean moved;
        Handle() {
            super(activity); setFocusable(true); setClickable(true); setContentDescription("Menu"); if (Build.VERSION.SDK_INT >= 26) setTooltipText("Menu"); rest();
            setOnClickListener(v -> { if (screens != null) screens.menu(); else show(!layout.visible); });
        }
        private void rest() { animate().cancel(); setAlpha(1); animate().alpha(.35f).setStartDelay(3500).setDuration(400); }
        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight(), in = dp(4); paint.setStyle(Paint.Style.FILL); paint.setColor(fade(DARK, isPressed() ? 1 : .9f)); c.drawRoundRect(in, in, w - in, h - in, dp(12), dp(12), paint);
            paint.setColor(LIGHT); paint.setStrokeWidth(dp(2)); paint.setStrokeCap(Paint.Cap.ROUND);
            for (int i = -1; i <= 1; i++) c.drawLine(w / 2 - dp(8), h / 2 + i * dp(6), w / 2 + dp(8), h / 2 + i * dp(6), paint);
        }
        @Override public boolean onTouchEvent(MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN: x = e.getRawX(); y = e.getRawY(); startX = getX(); startY = getY(); moved = false; animate().cancel(); setAlpha(1); setPressed(true); invalidate(); break;
                case MotionEvent.ACTION_MOVE:
                    float dx = e.getRawX() - x, dy = e.getRawY() - y; moved |= Math.abs(dx) + Math.abs(dy) > dp(12);
                    if (moved) { layout.menuX = fraction(startX + dx - insetLeft - dp(8), usableWidth() - getWidth()); layout.menuY = fraction(startY + dy - insetTop - dp(8), usableHeight() - getHeight()); place(); }
                    break;
                case MotionEvent.ACTION_UP: setPressed(false); invalidate(); rest(); if (moved) save(); else performClick(); break;
                case MotionEvent.ACTION_CANCEL: setPressed(false); invalidate(); rest(); break;
            }
            return true;
        }
    }

    private final class ControlView extends View {
        final ControlLayout.Element element;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG); private final RectF rect = new RectF(); private final Path path = new Path();
        int tracking = -1;
        private float startRawX, startRawY, startX, startY, startW, startH; private boolean moved, resize, snapped;
        ControlView(ControlLayout.Element e) { super(activity); element = e; setClickable(true); setFocusable(editing); describe(); }
        void describe() {
            String does = element.type.equals("dpad") ? "arrows" : ControlKeys.label(element.binding);
            setContentDescription((element.label.equalsIgnoreCase(does) ? element.label : element.label + ", " + does) + (editing ? ". Tap to change it." : ""));
        }
        private boolean held() { return input.isHeld("button:" + element.id) || element.binding.equals("aim:right") && rightArmed || element.binding.startsWith("wheel:") && tracking != -1 && !editing; }
        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight(), line = Math.max(1, dp(1)), clear = editing ? Math.max(.65f, element.opacity) : element.opacity; boolean pad = element.type.equals("dpad"), held = !pad && held();
            rect.set(line / 2, line / 2, w - line / 2, h - line / 2);
            float corner = pad || element.shape.equals("circle") ? Math.min(w, h) / 2 : element.shape.equals("rectangle") ? dp(3) : Math.min(dp(14), Math.min(w, h) / 2);
            paint.setStyle(Paint.Style.FILL); paint.setColor(fade(held ? YELLOW : DARK, held ? Math.max(clear, .85f) : clear)); c.drawRoundRect(rect, corner, corner, paint);
            boolean marked = element == chosen; paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(marked ? dp(2) : line);
            paint.setColor(marked ? YELLOW : fade(LIGHT, clear * .4f)); if (marked) rect.inset(line / 2, line / 2); c.drawRoundRect(rect, corner, corner, paint);
            // the words stay clearer than their ground: over a white picture 70 % for both would be hard to read; a faint button needs a shadow besides
            int over = held ? ON_YELLOW : fade(LIGHT, Math.min(1, Math.max(clear, .45f) + .25f)); if (!held && clear < .65f) paint.setShadowLayer(dp(3), 0, dp(1), fade(DARK, .9f));
            if (pad) arrows(c, w, h, over); else {
                paint.setStyle(Paint.Style.FILL); paint.setColor(over); paint.setTextAlign(Paint.Align.CENTER); paint.setTypeface(heavy(600));
                // in dp, not sp: the button has a size of its own, and the letters have to stay in it
                float size = Math.min(dp(15), h * .5f); paint.setTextSize(size); String[] lines = lines(w - dp(10)); while (lines.length == 1 && paint.measureText(lines[0]) > w - dp(10) && size > dp(9)) paint.setTextSize(size -= dp(.5f) < 1 ? 1 : dp(.5f));
                if (lines.length > 1) paint.setTextSize(size = Math.min(size, h / 2.7f)); float step = size * 1.12f, y = h / 2 - (paint.ascent() + paint.descent()) / 2 - (lines.length - 1) * step / 2;
                for (String s : lines) { c.drawText(s, w / 2, y, paint); y += step; }
            }
            paint.clearShadowLayer();
            if (editing) { paint.setStyle(Paint.Style.STROKE); paint.setStrokeCap(Paint.Cap.ROUND); paint.setColor(YELLOW); paint.setStrokeWidth(dp(2)); for (int i = 1; i <= 2; i++) c.drawLine(w - dp(3 + 5 * i), h - dp(4), w - dp(4), h - dp(3 + 5 * i), paint); }
        }
        /** Two words go under each other where one line would have to be tiny. */
        private String[] lines(float room) {
            String t = element.label; if (paint.measureText(t) <= room || !t.contains(" ") || getHeight() < dp(40)) return new String[]{t};
            int mid = t.length() / 2, best = -1; for (int i = 0; i < t.length(); i++) if (t.charAt(i) == ' ' && (best < 0 || Math.abs(i - mid) < Math.abs(best - mid))) best = i;
            String a = t.substring(0, best), b = t.substring(best + 1); return Math.max(paint.measureText(a), paint.measureText(b)) <= room ? new String[]{a, b} : new String[]{t};
        }
        private void arrows(Canvas c, float w, float h, int over) {
            java.util.Set<Integer> now = down; float r = Math.min(w, h), a = r * .075f;
            for (int i = 0; i < 4; i++) {
                float dx = i == 1 ? 1 : i == 3 ? -1 : 0, dy = i == 0 ? -1 : i == 2 ? 1 : 0, x = w / 2 + dx * w * .33f, y = h / 2 + dy * h * .33f; boolean on = !now.isEmpty() && !element.directions[i].equals("none") && now.containsAll(ControlInputState.keys(element.directions[i]));
                if (on) { paint.setStyle(Paint.Style.FILL); paint.setColor(YELLOW); c.drawCircle(x, y, r * .15f, paint); }
                path.rewind(); path.moveTo(x - dx * a / 2 - dy * a, y - dy * a / 2 - dx * a); path.lineTo(x + dx * a / 2, y + dy * a / 2); path.lineTo(x - dx * a / 2 + dy * a, y - dy * a / 2 + dx * a);
                paint.setStyle(Paint.Style.STROKE); paint.setStrokeCap(Paint.Cap.ROUND); paint.setStrokeJoin(Paint.Join.ROUND); paint.setStrokeWidth(Math.max(dp(2), r * .018f)); paint.setColor(on ? ON_YELLOW : over); c.drawPath(path, paint);
            }
        }
        private java.util.Set<Integer> down = Collections.emptySet();

        @Override public boolean performClick() {
            super.performClick();
            if (tracking == -1) { if (editing) open(); else activate(element, true); }
            return true;
        }
        private void open() { if (screens != null) screens.button(element); }
        @Override public boolean onTouchEvent(MotionEvent e) {
            int action = e.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                tracking = e.getPointerId(0); startRawX = e.getRawX(); startRawY = e.getRawY(); startX = getX(); startY = getY(); startW = element.width; startH = element.height; moved = snapped = false;
                float grip = Math.min(dp(26), Math.min(getWidth(), getHeight()) * .55f); resize = e.getX() > getWidth() - grip && e.getY() > getHeight() - grip;
                if (!editing) { performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP); if (element.type.equals("dpad")) direction(e); else activate(element, false); }
                return true;
            }
            if (tracking == -1) return true;
            if (action == MotionEvent.ACTION_MOVE) { if (editing) drag(e); else if (element.type.equals("dpad")) direction(e); return true; }
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_POINTER_UP && e.getPointerId(e.getActionIndex()) == tracking) {
                boolean tapped = editing && action == MotionEvent.ACTION_UP && !moved;
                if (editing && moved) save();
                if (!editing) {
                    input.release("dpad:" + element.id); down = Collections.emptySet();
                    if (element.binding.startsWith("wheel:")) { Runnable more = taps.remove("button:" + element.id); if (more != null) hand.removeCallbacks(more); }
                    else if (element.mode.equals("hold") || action == MotionEvent.ACTION_CANCEL) input.release("button:" + element.id);
                }
                // pressing happened on the way down already: without this, the click would press again
                if (action == MotionEvent.ACTION_UP) super.performClick();
                tracking = -1; invalidate(); if (tapped) open();
            }
            return true;
        }
        private void drag(MotionEvent e) {
            float dx = e.getRawX() - startRawX, dy = e.getRawY() - startRawY, one = getResources().getDisplayMetrics().density; moved |= Math.abs(dx) + Math.abs(dy) > dp(6); if (!moved) return;
            if (resize) { element.width = Math.max(40, Math.min(320, startW + dx / one)); element.height = Math.max(40, Math.min(320, startH + dy / one)); }
            else {
                float x = startX + dx, y = startY + dy; float[] at = {x, y}; boolean near = false;
                // edges and middles of the others hold it, so that a row becomes a row
                for (ControlView v : controls) if (v != this) for (int axis = 0; axis < 2; axis++) {
                    float mine = axis == 0 ? x : y, size = axis == 0 ? getWidth() : getHeight(), other = axis == 0 ? v.getX() : v.getY(), length = axis == 0 ? v.getWidth() : v.getHeight();
                    for (float share : new float[]{0, .5f, 1}) if (Math.abs(mine + size * share - other - length * share) < dp(5)) { at[axis] = other + length * share - size * share; near = true; break; }
                }
                if (near && !snapped) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); snapped = near;
                element.x = fraction(at[0] - insetLeft - dp(8), usableWidth() - getWidth()); element.y = fraction(at[1] - insetTop - dp(8), usableHeight() - getHeight());
            }
            place(); invalidate();
        }
        private void direction(MotionEvent e) {
            int i = e.findPointerIndex(tracking); if (i < 0) { input.release("dpad:" + element.id); down = Collections.emptySet(); return; }
            java.util.Set<Integer> now = ControlInputState.dpad(e.getX(i) * 2 / Math.max(1, getWidth()) - 1, e.getY(i) * 2 / Math.max(1, getHeight()) - 1, element.directions);
            if (!now.isEmpty() && !now.equals(down) && !down.isEmpty()) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            input.set("dpad:" + element.id, now); down = now; invalidate();
        }
    }
}
