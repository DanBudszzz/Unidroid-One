package dev.unidroid.controls;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;

/** Portable, versioned controls. Positions are fractions of the available travel. */
public final class ControlLayout {
    public static final int VERSION = 1, MAX_BYTES = 131072, MAX_PROFILES = 12, MAX_CONTROLS = 48;
    public boolean visible = true;
    public int frameLimit;
    public int renderScale = 100;
    public int memoryMode;
    public float menuX = 1, menuY = 0;
    public String selected;
    public final List<Profile> profiles = new ArrayList<>();

    public static final class Element {
        public String id = UUID.randomUUID().toString(), label = "Enter", type = "button";
        public String binding = "key:66", mode = "hold", shape = "rounded";
        // Up, right, down, left. Each direction may also be a key combination.
        public String[] directions = {"key:19", "key:22", "key:20", "key:21"};
        public float x = .8f, y = .7f, width = 68, height = 48, opacity = .7f;

        public JSONObject json() throws JSONException {
            JSONObject j = new JSONObject().put("id", id).put("label", label).put("type", type)
                .put("binding", binding).put("mode", mode).put("shape", shape)
                .put("x", x).put("y", y).put("width", width).put("height", height).put("opacity", opacity);
            JSONArray d = new JSONArray(); for (String b : directions) d.put(b);
            return j.put("directions", d);
        }
        static Element read(JSONObject j) throws JSONException {
            Element e = new Element();
            e.id = identifier(j.getString("id")); e.label = shortText(j.optString("label", "Key"), 24);
            e.type = choice(j.optString("type", "button"), "button", "dpad");
            e.binding = binding(j.optString("binding", "key:66"));
            e.mode = choice(j.optString("mode", "hold"), "hold", "tap", "toggle");
            e.shape = choice(j.optString("shape", "rounded"), "rounded", "circle", "rectangle");
            e.x = number(j, "x", .8f, 0, 1); e.y = number(j, "y", .7f, 0, 1);
            e.width = number(j, "width", 68, 32, 320); e.height = number(j, "height", 48, 32, 320);
            e.opacity = number(j, "opacity", .7f, .15f, 1);
            JSONArray d = j.optJSONArray("directions");
            if (d != null) {
                if (d.length() != 4) throw new JSONException("A D-pad needs four bindings");
                for (int i = 0; i < 4; i++) {
                    e.directions[i] = binding(d.getString(i));
                    if (!e.directions[i].startsWith("key:") && !e.directions[i].equals("none"))
                        throw new JSONException("D-pad directions must be keys");
                }
            }
            return e;
        }
    }

    public static final class Profile {
        public String id = UUID.randomUUID().toString(), name = "My controls";
        public final List<Element> elements = new ArrayList<>();
        public JSONObject json() throws JSONException {
            JSONArray a = new JSONArray(); for (Element e : elements) a.put(e.json());
            return new JSONObject().put("id", id).put("name", name).put("elements", a);
        }
        static Profile read(JSONObject j) throws JSONException {
            Profile p = new Profile(); p.id = identifier(j.getString("id")); p.name = shortText(j.getString("name"), 40);
            JSONArray a = j.getJSONArray("elements");
            if (a.length() > MAX_CONTROLS) throw new JSONException("Too many controls");
            HashSet<String> ids = new HashSet<>();
            for (int i = 0; i < a.length(); i++) {
                Element e = Element.read(a.getJSONObject(i));
                if (!ids.add(e.id)) throw new JSONException("Duplicate control id");
                p.elements.add(e);
            }
            return p;
        }
    }

    public Profile current() {
        for (Profile p : profiles) if (p.id.equals(selected)) return p;
        throw new IllegalStateException("Missing selected controls profile");
    }
    public String encode() throws JSONException {
        JSONArray a = new JSONArray(); for (Profile p : profiles) a.put(p.json());
        return new JSONObject().put("version", VERSION).put("visible", visible).put("selected", selected)
            // Old menu builds still read version 1: retain their valid 0/60 field.
            .put("frameLimit", frameLimit == 60 ? 60 : 0)
            .put("performance", new JSONObject().put("frameLimit", frameLimit)
                .put("renderScale", renderScale).put("memoryMode", memoryMode))
            .put("menuX", menuX).put("menuY", menuY).put("profiles", a).toString(2);
    }
    public ControlLayout copy() {
        try { return decode(encode()); } catch (JSONException e) { throw new IllegalStateException(e); }
    }
    public static ControlLayout decode(String text) throws JSONException {
        if (text.length() > MAX_BYTES) throw new JSONException("Controls file is too large");
        JSONObject j = new JSONObject(text);
        if (j.getInt("version") != VERSION) throw new JSONException("Unsupported controls version");
        ControlLayout c = new ControlLayout(); c.visible = j.optBoolean("visible", true);
        c.frameLimit = j.optInt("frameLimit", 0);
        if (c.frameLimit != 0 && c.frameLimit != 60) throw new JSONException("Unsupported frame limit");
        if (j.has("performance")) {
            JSONObject performance = j.getJSONObject("performance");
            c.frameLimit = option(performance, "frameLimit", c.frameLimit, 0, 30, 60);
            c.renderScale = option(performance, "renderScale", 100, 50, 75, 100);
            c.memoryMode = option(performance, "memoryMode", 0, 0, 1);
        }
        c.menuX = number(j, "menuX", 1, 0, 1); c.menuY = number(j, "menuY", 0, 0, 1);
        c.selected = identifier(j.getString("selected"));
        JSONArray a = j.getJSONArray("profiles");
        if (a.length() < 1 || a.length() > MAX_PROFILES) throw new JSONException("Invalid profile count");
        HashSet<String> ids = new HashSet<>();
        for (int i = 0; i < a.length(); i++) {
            Profile p = Profile.read(a.getJSONObject(i));
            if (!ids.add(p.id)) throw new JSONException("Duplicate profile id");
            c.profiles.add(p);
        }
        if (!ids.contains(c.selected)) throw new JSONException("Selected profile does not exist");
        return c;
    }
    private static int option(JSONObject object, String key, int fallback, int... allowed) throws JSONException {
        if (!object.has(key)) return fallback;
        Object value = object.get(key);
        if (value instanceof Number) {
            Number number = (Number)value;
            int integer = number.intValue();
            if (number.doubleValue() == integer) for (int candidate : allowed) if (integer == candidate) return integer;
        }
        throw new JSONException("Unsupported performance setting: " + key);
    }
    public static ControlLayout defaults(boolean visible) {
        ControlLayout c = new ControlLayout(); c.visible = visible;
        Profile p = preset("Visual novel"); c.profiles.add(p); c.selected = p.id;
        return c;
    }
    public static Profile preset(String name) {
        Profile p = new Profile(); p.name = name;
        if (name.equals("Visual novel")) {
            add(p, "Esc", "key:111", .02f, .12f);
            add(p, "Skip", "key:113", .02f, .38f).mode = "toggle";
            add(p, "Right click", "click:right", .02f, .64f);
            add(p, "Backlog", "wheel:up", .98f, .36f);
            add(p, "Space", "key:62", .98f, .63f);
            add(p, "Enter", "key:66", .98f, .90f);
        } else if (name.equals("WASD") || name.equals("Arrow keys")) {
            Element e = add(p, "D-pad", "none", .04f, .82f); e.type = "dpad"; e.width = e.height = 144;
            if (name.equals("WASD")) e.directions = new String[]{"key:51", "key:32", "key:47", "key:29"};
            add(p, "Space", "key:62", .97f, .83f);
            add(p, "Enter", "key:66", .97f, .54f);
            add(p, "Esc", "key:111", .02f, .04f);
        }
        return p;
    }
    /** Buttons for what a game listens to ([heard], see ControlKeys): the usual ones first, never so many that they cover the picture. */
    private static final String FITTED = "For this game";
    public static Profile fitted(List<String> heard) {
        Profile p = new Profile(); p.name = FITTED; List<String> left = new ArrayList<>(heard);
        String[] arrows = {"key:19", "key:22", "key:20", "key:21"}, wasd = {"key:51", "key:32", "key:47", "key:29"}; String[] walk = null;
        int found = 0; for (String a : arrows) if (left.contains(a)) found++;
        if (found > 2) walk = arrows; else if (left.containsAll(java.util.Arrays.asList(wasd))) walk = wasd;
        if (walk != null) { // the other four do the same where a game has both
            left.removeAll(java.util.Arrays.asList(arrows)); if (heard.containsAll(java.util.Arrays.asList(wasd))) left.removeAll(java.util.Arrays.asList(wasd));
            Element e = add(p, "Arrows", "none", .04f, .86f); e.type = "dpad"; e.width = e.height = 144; e.directions = walk.clone();
        }
        List<String> chosen = new ArrayList<>();
        for (String b : new String[]{"key:111", "key:113", "click:right", "wheel:up", "wheel:down", "key:62", "key:66"}) if (left.remove(b)) chosen.add(b);
        for (String b : left) if (chosen.size() < 8 && !b.equals("click:left")) chosen.add(b);
        float[] near = walk == null ? new float[]{.12f, .38f, .64f} : new float[]{.04f, .24f}, far = {.36f, .54f, .72f, .90f}; int l = 0, r = 0;
        for (String b : chosen) {
            boolean here = l < near.length && (b.equals("key:111") || b.equals("key:113") || b.equals("click:right"));
            Element e = here ? add(p, "", b, .02f, near[l++]) : add(p, "", b, r < far.length ? .98f : .88f, far[r++ % far.length]);
            e.label = ControlKeys.brief(b); if (b.equals("key:113")) e.mode = "toggle";
        }
        return p;
    }
    /** Still what everybody starts with: nobody has moved, changed or added anything. */
    public boolean untouched() {
        return profiles.size() == 1 && same(current(), preset("Visual novel"), true);
    }
    /** A game asks for some keys only later on. A set made for it that nobody has changed, except for how solid it is, gets them too; true if it is another one now. */
    public boolean grow(List<String> heard) {
        if (profiles.size() != 1 || !current().name.equals(FITTED) || heard.size() < 2) return false;
        Profile now = current(); if (now.elements.isEmpty()) return false; List<String> had = new ArrayList<>(); float solid = now.elements.get(0).opacity;
        for (Element e : now.elements) { if (e.opacity != solid) return false; if (e.type.equals("dpad")) had.addAll(java.util.Arrays.asList(e.directions)); else had.add(e.binding); }
        Profile more = fitted(heard); if (!same(now, fitted(had), false) || same(now, more, false)) return false;
        for (Element e : more.elements) e.opacity = solid;
        profiles.set(0, more); selected = more.id; return true;
    }
    private static boolean same(Profile p, Profile q, boolean solid) {
        if (p.elements.size() != q.elements.size()) return false;
        for (int i = 0; i < p.elements.size(); i++) {
            Element a = p.elements.get(i), b = q.elements.get(i);
            if (!a.label.equals(b.label) || !(a.binding.equals(b.binding) || a.binding.equals("aim:right") && b.binding.equals("click:right")) || !a.mode.equals(b.mode) || !a.type.equals(b.type)
                || a.x != b.x || a.y != b.y || a.width != b.width || a.height != b.height || solid && a.opacity != b.opacity || !a.shape.equals(b.shape) || a.type.equals("dpad") && !java.util.Arrays.equals(a.directions, b.directions)) return false;
        }
        return true;
    }
    private static Element add(Profile p, String label, String binding, float x, float y) {
        Element e = new Element(); e.label = label; e.binding = binding; e.x = x; e.y = y;
        p.elements.add(e); return e;
    }
    public static String binding(String b) throws JSONException {
        if (b.equals("none") || b.equals("click:left") || b.equals("click:right") || b.equals("aim:right")
            || b.equals("wheel:up") || b.equals("wheel:down")) return b;
        if (!b.startsWith("key:")) throw new JSONException("Unknown control binding");
        String[] parts = b.substring(4).split("\\+", -1);
        if (parts.length < 1 || parts.length > 4) throw new JSONException("Invalid key combination");
        HashSet<Integer> codes = new HashSet<>();
        for (String part : parts) {
            int code;
            try { code = Integer.parseInt(part); } catch (NumberFormatException e) { throw new JSONException("Invalid key code"); }
            if (code < 1 || code > 288 || !codes.add(code)) throw new JSONException("Invalid or duplicate key code");
        }
        return b;
    }
    static String identifier(String s) throws JSONException {
        if (!s.matches("[a-zA-Z0-9_-]{1,80}")) throw new JSONException("Invalid controls id"); return s;
    }
    static String shortText(String s, int limit) throws JSONException {
        s = s.trim(); if (s.isEmpty() || s.length() > limit) throw new JSONException("Invalid label length"); return s;
    }
    private static String choice(String s, String... choices) throws JSONException {
        for (String c : choices) if (s.equals(c)) return s;
        throw new JSONException("Unknown controls option: " + s);
    }
    private static float number(JSONObject j, String name, float fallback, float min, float max) throws JSONException {
        double d = j.has(name) ? j.getDouble(name) : fallback;
        if (Double.isNaN(d) || Double.isInfinite(d)) throw new JSONException("Invalid controls dimension");
        return (float)Math.max(min, Math.min(max, d));
    }
}
