package dev.unidroid.controls;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/** The keys of a PC: Android's numbers for them, Unity's names (as a game's keys.txt has them) and what people call them. */
public final class ControlKeys {
    private static final Map<Integer, String> LABELS = new HashMap<>();
    private static final Map<String, String> UNITY = new HashMap<>();
    private static void key(int code, String label, String... unity) { LABELS.put(code, label); for (String u : unity) UNITY.put(u, "key:" + code); }
    static {
        key(111, "Esc", "Escape"); key(66, "Enter", "Return", "KeypadEnter"); key(62, "Space", "Space"); key(61, "Tab", "Tab"); key(67, "Backspace", "Backspace"); key(112, "Delete", "Delete"); key(124, "Insert", "Insert");
        key(19, "Up", "UpArrow"); key(20, "Down", "DownArrow"); key(21, "Left", "LeftArrow"); key(22, "Right", "RightArrow");
        key(92, "Page up", "PageUp"); key(93, "Page down", "PageDown"); key(122, "Home", "Home"); key(123, "End", "End");
        key(113, "Ctrl", "LeftControl", "RightControl"); key(114, "Right Ctrl"); key(59, "Shift", "LeftShift", "RightShift"); key(60, "Right Shift"); key(57, "Alt", "LeftAlt", "RightAlt", "AltGr"); key(58, "Right Alt");
        key(115, "Caps lock", "CapsLock"); key(160, "Number pad Enter");
        for (int i = 0; i < 26; i++) { String letter = String.valueOf((char)('A' + i)); key(29 + i, letter, letter); }
        for (int i = 0; i < 10; i++) { key(7 + i, "" + i, "Alpha" + i); key(144 + i, "Number pad " + i, "Keypad" + i); }
        for (int i = 0; i < 12; i++) key(131 + i, "F" + (i + 1), "F" + (i + 1));
        key(68, "`", "BackQuote"); key(69, "-", "Minus"); key(70, "=", "Equals"); key(71, "[", "LeftBracket"); key(72, "]", "RightBracket"); key(73, "\\", "Backslash"); key(74, ";", "Semicolon"); key(75, "'", "Quote");
        key(76, "/", "Slash"); key(55, ",", "Comma"); key(56, ".", "Period");
        key(154, "Number pad /", "KeypadDivide"); key(155, "Number pad *", "KeypadMultiply"); key(156, "Number pad -", "KeypadMinus"); key(157, "Number pad +", "KeypadPlus"); key(158, "Number pad .", "KeypadPeriod");
        UNITY.put("Mouse1", "click:right"); UNITY.put("Wheel", "wheel:up");
    }
    private ControlKeys() { }

    /** What to offer, and under which heading. */
    public static List<String> often() { return keys(111, 66, 62, 113, 59, 61, 67, 112, 21, 22, 19, 20, 92, 93, 122, 123, 57); }
    public static List<String> letters() { return range(29, 54); }
    public static List<String> numbers() { List<String> l = range(8, 16); l.add("key:7"); return l; }
    public static List<String> functions() { return range(131, 142); }
    public static List<String> mouse() { return new ArrayList<>(java.util.Arrays.asList("click:right", "aim:right", "click:left", "wheel:up", "wheel:down")); }
    public static List<String> together() { return new ArrayList<>(java.util.Arrays.asList("key:113+47", "key:113+40", "key:113+54", "key:113+53", "key:113+29", "key:113+31", "key:113+50", "key:57+66", "key:59+61")); }
    private static List<String> keys(int... codes) { List<String> l = new ArrayList<>(); for (int c : codes) l.add("key:" + c); return l; }
    private static List<String> range(int from, int to) { List<String> l = new ArrayList<>(); for (int c = from; c <= to; c++) l.add("key:" + c); return l; }

    public static String label(String binding) {
        switch (binding) {
            case "none": return "Nothing"; case "click:left": return "Left click"; case "click:right": return "Right click"; case "aim:right": return "Right click where I tap next";
            case "wheel:up": return "Wheel up"; case "wheel:down": return "Wheel down";
        }
        StringBuilder text = new StringBuilder();
        for (int code : ControlInputState.keys(binding)) { if (text.length() > 0) text.append(" + "); String l = LABELS.get(code); text.append(l == null ? "Key " + code : l); }
        return text.toString();
    }
    /** As it stands on a button; there is little room. */
    public static String brief(String binding) { return binding.equals("aim:right") ? "Right click" : label(binding); }
    static boolean named(int code) { return LABELS.containsKey(code); }

    private static final List<String> FIRST = java.util.Arrays.asList("key:111", "key:113", "click:right", "wheel:up", "wheel:down", "key:62", "key:66"), WALK = java.util.Arrays.asList("key:19", "key:20", "key:21", "key:22");
    /** What a novel needs comes first, the arrows last. */
    private static int place(String b) { int i = FIRST.indexOf(b); return i >= 0 ? i : WALK.contains(b) ? 9 : 8; }

    /** What a game listens to, as the engine bridge wrote it down (PcHeard): the usual ones first, then in the order it asked; empty as long as nobody knows. */
    public static List<String> heard(File list) {
        if (!list.isFile() || list.length() >= 20000) return Collections.emptyList();
        try (java.io.InputStream in = new java.io.FileInputStream(list)) {
            java.io.ByteArrayOutputStream all = new java.io.ByteArrayOutputStream(); byte[] b = new byte[4096]; for (int n; (n = in.read(b)) > 0; ) all.write(b, 0, n);
            return heard(new String(all.toByteArray(), StandardCharsets.UTF_8));
        }
        catch (IOException | RuntimeException e) { return Collections.emptyList(); }
    }
    public static List<String> heard(String list) {
        LinkedHashSet<String> found = new LinkedHashSet<>();
        for (String name : list.split("\\s+")) { String b = UNITY.get(name); if (b != null) { found.add(b); if (b.equals("wheel:up")) found.add("wheel:down"); } }
        List<String> sorted = new ArrayList<>(found); sorted.sort((a, b) -> place(a) - place(b)); return sorted;
    }
    /** Whether a button with this does something in the game. A click always does. */
    public static boolean answers(String binding, Collection<String> heard) {
        if (binding.equals("none")) return false; if (binding.equals("click:left")) return true; if (binding.equals("aim:right")) return heard.contains("click:right");
        if (!binding.startsWith("key:")) return heard.contains(binding);
        for (int code : ControlInputState.keys(binding)) if (!heard.contains("key:" + (code == 114 ? 113 : code == 60 ? 59 : code == 58 ? 57 : code == 160 ? 66 : code))) return false;
        return true;
    }
}
