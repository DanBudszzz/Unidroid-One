package dev.unidroid.controls;

import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public class ControlLayoutTest {
    @Test public void profilesRoundTripWithIndependentBindingsAndAppearance() throws Exception {
        ControlLayout c=ControlLayout.defaults(false);
        ControlLayout.Profile second=ControlLayout.preset("WASD"); c.profiles.add(second); c.selected=second.id;
        ControlLayout.Element e=second.elements.get(0); e.x=.13f; e.y=.82f; e.width=176; e.opacity=.43f;
        e.directions[0]="key:113+51"; c.menuX=.2f; c.menuY=.4f;
        ControlLayout loaded=ControlLayout.decode(c.encode());
        assertFalse(loaded.visible); assertEquals(2,loaded.profiles.size()); assertEquals(second.id,loaded.selected);
        assertEquals("key:113+51",loaded.current().elements.get(0).directions[0]);
        assertEquals(.13f,loaded.current().elements.get(0).x,0); assertEquals(176,loaded.current().elements.get(0).width,0);
        assertEquals(.43f,loaded.current().elements.get(0).opacity,0); assertEquals(.4f,loaded.menuY,0);
        loaded.current().elements.get(0).directions[0]="none";
        assertEquals("key:113+51",c.current().elements.get(0).directions[0]);
    }
    @Test public void positionsClampAfterScreenAndFileChanges() throws Exception {
        JSONObject c=new JSONObject(ControlLayout.defaults(true).encode());
        JSONObject button=c.getJSONArray("profiles").getJSONObject(0).getJSONArray("elements").getJSONObject(0);
        button.put("x",-50).put("y",80).put("width",4).put("height",900).put("opacity",0);
        ControlLayout.Element e=ControlLayout.decode(c.toString()).current().elements.get(0);
        assertEquals(0,e.x,0); assertEquals(1,e.y,0); assertEquals(32,e.width,0); assertEquals(320,e.height,0); assertEquals(.15f,e.opacity,0);
    }
    @Test public void performancePreferencesRemainReadableByOldMenus() throws Exception {
        ControlLayout layout=ControlLayout.defaults(true); layout.frameLimit=30; layout.renderScale=75; layout.memoryMode=1;
        JSONObject json=new JSONObject(layout.encode());
        assertEquals(1,json.getInt("version")); assertEquals(0,json.getInt("frameLimit"));
        ControlLayout restored=ControlLayout.decode(json.toString());
        assertEquals(30,restored.frameLimit); assertEquals(75,restored.renderScale); assertEquals(1,restored.memoryMode);
        json.remove("performance"); json.put("frameLimit",60);
        restored=ControlLayout.decode(json.toString());
        assertEquals(60,restored.frameLimit); assertEquals(100,restored.renderScale); assertEquals(0,restored.memoryMode);
        for(Object bad:new Object[]{45,30.5,"30",JSONObject.NULL}) {
            JSONObject invalid=new JSONObject(layout.encode()); invalid.getJSONObject("performance").put("frameLimit",bad); rejects(invalid);
        }
    }
    @Test public void malformedProfilesNeverBecomeSuccessfulEmptyLayouts() throws Exception {
        JSONObject c=new JSONObject(ControlLayout.defaults(true).encode()); c.put("version",99); rejects(c);
        c.put("version",1).put("selected","missing"); rejects(c);
        c=new JSONObject(ControlLayout.defaults(true).encode());
        c.getJSONArray("profiles").put(c.getJSONArray("profiles").getJSONObject(0)); rejects(c);
        for(String binding:new String[]{"key:0","key:113+113","key:66+","command:delete","key:999","key:x"}) {
            try { ControlLayout.binding(binding); fail(binding); } catch(JSONException expected) { }
        }
    }
    private static void rejects(JSONObject c) throws Exception {
        try { ControlLayout.decode(c.toString()); fail("Invalid controls accepted"); } catch(JSONException expected) { }
    }
    @Test public void twoControlsSharingAKeyDoNotReleaseEachOther() {
        List<String> events=new ArrayList<>(); ControlInputState s=new ControlInputState((k,d,m)->events.add(k+":"+d));
        s.press("a","key:62",false); s.press("b","key:62",false); s.release("a");
        assertEquals(Arrays.asList("62:true"),events); s.release("b");
        assertEquals(Arrays.asList("62:true","62:false"),events);
    }
    @Test public void togglesAndCancellationReleaseModifiersAndMouseButtons() {
        List<String> events=new ArrayList<>(); ControlInputState s=new ControlInputState((k,d,m)->events.add(k+":"+d+":"+m));
        s.press("skip","key:113",true); s.press("advance","key:66",false); s.press("mouse","click:right",true);
        assertEquals("66:true:12288",events.get(1)); s.releaseAll();
        assertFalse(s.isHeld("skip")); assertTrue(events.contains("1002:false:0"));
        int size=events.size(); s.releaseAll(); assertEquals(size,events.size());
        s.press("skip","key:113",true); s.press("skip","key:113",true); assertFalse(s.isHeld("skip"));
    }
    @Test public void dpadSlidesAcrossDiagonalsAndDeadZone() {
        List<String> events=new ArrayList<>(); ControlInputState s=new ControlInputState((k,d,m)->events.add(k+":"+d));
        String[] bindings={"key:51","key:32","key:47","key:29"};
        s.set("pad",ControlInputState.dpad(1,-1,bindings));
        s.set("pad",ControlInputState.dpad(-1,-1,bindings));
        assertEquals(Arrays.asList("51:true","32:true","32:false","29:true"),events);
        s.set("pad",ControlInputState.dpad(0,0,bindings));
        assertEquals(Arrays.asList("51:true","32:true","32:false","29:true","29:false","51:false"),events);
    }
    @Test public void shortcutReleasesInReverseAndKeepsOtherOwners() {
        List<String> events=new ArrayList<>(); ControlInputState s=new ControlInputState((k,d,m)->events.add(k+":"+d));
        s.press("hold","key:113",false); s.press("shortcut","key:113+47",false); s.release("shortcut");
        assertEquals(Arrays.asList("113:true","47:true","47:false"),events);
        s.release("hold"); assertEquals("113:false",events.get(3));
    }
    private static List<String> bindings(ControlLayout.Profile p) { List<String> l=new ArrayList<>(); for(ControlLayout.Element e:p.elements) l.add(e.binding); return l; }
    @Test public void aSetForTheGameHasItsKeysAndNoOthers() throws Exception {
        ControlLayout.Profile p=ControlLayout.fitted(ControlKeys.heard("Return Escape LeftControl Space Mouse0 Mouse1"));
        assertEquals(Arrays.asList("key:111","key:113","click:right","key:62","key:66"),bindings(p));
        assertEquals("skipping stays on until the next tap","toggle",p.elements.get(1).mode); assertEquals("hold",p.elements.get(0).mode);
        ControlLayout c=ControlLayout.defaults(true); c.profiles.clear(); c.profiles.add(p); c.selected=p.id;
        assertEquals("it can be saved",bindings(p),bindings(ControlLayout.decode(c.encode()).current()));
    }
    @Test public void walkingGamesGetOneCrossAndNothingLiesOnTopOfAnother() {
        ControlLayout.Profile p=ControlLayout.fitted(ControlKeys.heard("W A S D UpArrow DownArrow LeftArrow RightArrow Escape E Q R F Tab LeftShift Space Return Mouse1 Wheel"));
        ControlLayout.Element cross=p.elements.get(0); assertEquals("dpad",cross.type); assertArrayEquals(new String[]{"key:19","key:22","key:20","key:21"},cross.directions);
        for(String b:Arrays.asList("key:51","key:29","key:47","key:32","key:19")) assertFalse(b,bindings(p).contains(b));
        assertTrue("no more than fit",p.elements.size()<=9);
        for(ControlLayout.Element a:p.elements) for(ControlLayout.Element b:p.elements) assertTrue(a==b||a.x!=b.x||a.y!=b.y);
        assertArrayEquals("letters alone",new String[]{"key:51","key:32","key:47","key:29"},ControlLayout.fitted(ControlKeys.heard("W A S D")).elements.get(0).directions);
    }
    @Test public void aSetForTheGameGrowsUntilSomebodyChangesIt() throws Exception {
        ControlLayout c=ControlLayout.defaults(true); ControlLayout.Profile p=ControlLayout.fitted(ControlKeys.heard("LeftControl Backspace")); c.profiles.clear(); c.profiles.add(p); c.selected=p.id;
        List<String> more=ControlKeys.heard("LeftControl Backspace Return Space Escape");
        assertFalse("nothing new",c.grow(ControlKeys.heard("LeftControl Backspace"))); c=ControlLayout.decode(c.encode());
        for(ControlLayout.Element e:c.current().elements) e.opacity=.4f;
        assertTrue(c.grow(more)); assertEquals(Arrays.asList("key:111","key:113","key:62","key:66","key:67"),bindings(c.current())); assertEquals(c.current().id,c.selected);
        assertEquals("as solid as before",.4f,c.current().elements.get(4).opacity,0); assertFalse(c.grow(more));
        assertTrue("with arrows as well",c.grow(ControlKeys.heard("LeftControl Backspace Return Space Escape UpArrow DownArrow LeftArrow RightArrow"))); assertFalse(c.grow(ControlKeys.heard("LeftControl Backspace Return Space Escape UpArrow DownArrow LeftArrow RightArrow")));
        ControlLayout moved=c.copy(); moved.current().elements.get(1).x=.5f; assertFalse(moved.grow(more));
        ControlLayout named=c.copy(); named.current().elements.get(1).label="Skip"; assertFalse(named.grow(more));
        assertFalse("the usual set is no such set",ControlLayout.defaults(true).grow(more));
    }
    @Test public void onlyASetNobodyTouchedMayBeReplaced() throws Exception {
        assertTrue(ControlLayout.defaults(true).untouched()); assertTrue(ControlLayout.decode(ControlLayout.defaults(false).encode()).untouched());
        ControlLayout old=ControlLayout.defaults(true); for(ControlLayout.Element e:old.current().elements) if(e.binding.equals("click:right")) e.binding="aim:right";
        assertTrue("as older versions wrote it",old.untouched());
        ControlLayout moved=ControlLayout.defaults(true); moved.current().elements.get(0).x=.5f; assertFalse(moved.untouched());
        ControlLayout more=ControlLayout.defaults(true); more.profiles.add(ControlLayout.preset("WASD")); assertFalse(more.untouched());
        ControlLayout fewer=ControlLayout.defaults(true); fewer.current().elements.remove(0); assertFalse(fewer.untouched());
    }
}
