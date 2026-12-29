package dev.unidroid.controls;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Reference-counted keys: two fingers bound to the same key cannot release each other. */
public final class ControlInputState {
    public interface Sink { void key(int code, boolean down, int meta); }
    private final Sink sink;
    private final Map<String, Set<Integer>> owners = new LinkedHashMap<>();
    private final Map<Integer, Integer> counts = new LinkedHashMap<>();
    public ControlInputState(Sink sink) { this.sink = sink; }

    public static Set<Integer> keys(String binding) {
        Set<Integer> result = new LinkedHashSet<>();
        if (binding.startsWith("key:")) for (String part : binding.substring(4).split("\\+")) result.add(Integer.parseInt(part));
        if (binding.equals("click:left")) result.add(1001);
        if (binding.equals("click:right")) result.add(1002);
        return result;
    }
    public boolean isHeld(String owner) { return owners.containsKey(owner); }
    public void press(String owner, String binding, boolean toggle) {
        if (toggle && isHeld(owner)) release(owner); else set(owner, keys(binding));
    }
    public void set(String owner, Set<Integer> next) {
        Set<Integer> previous = owners.get(owner);
        if (previous == null) previous = Collections.emptySet();
        List<Integer> releasing = new ArrayList<>(previous); Collections.reverse(releasing);
        for (int code : releasing) if (!next.contains(code)) releaseKey(code);
        for (int code : next) if (!previous.contains(code)) {
            int count = counts.containsKey(code) ? counts.get(code) : 0;
            counts.put(code, count + 1);
            if (count == 0) sink.key(code, true, meta());
        }
        if (next.isEmpty()) owners.remove(owner); else owners.put(owner, new LinkedHashSet<>(next));
    }
    public void release(String owner) { set(owner, Collections.emptySet()); }
    public void releaseAll() {
        for (String owner : new ArrayList<>(owners.keySet())) release(owner);
    }
    private void releaseKey(int code) {
        int n = counts.get(code) - 1;
        if (n == 0) { counts.remove(code); sink.key(code, false, meta()); } else counts.put(code, n);
    }
    private int meta() {
        int result = 0;
        if (counts.containsKey(59)) result |= 0x1 | 0x40; // Shift left
        if (counts.containsKey(60)) result |= 0x1 | 0x80;
        if (counts.containsKey(57)) result |= 0x2 | 0x10; // Alt left
        if (counts.containsKey(58)) result |= 0x2 | 0x20;
        if (counts.containsKey(113)) result |= 0x1000 | 0x2000; // Ctrl left
        if (counts.containsKey(114)) result |= 0x1000 | 0x4000;
        return result;
    }
    /** Diagonals hold both directions; the center releases all directions. */
    public static Set<Integer> dpad(float x, float y, String[] directions) {
        Set<Integer> result = new LinkedHashSet<>();
        if (y < -.25f) result.addAll(keys(directions[0]));
        if (x > .25f) result.addAll(keys(directions[1]));
        if (y > .25f) result.addAll(keys(directions[2]));
        if (x < -.25f) result.addAll(keys(directions[3]));
        return result;
    }
}
