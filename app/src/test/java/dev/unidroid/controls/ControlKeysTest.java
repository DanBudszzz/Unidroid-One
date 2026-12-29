package dev.unidroid.controls;

import org.junit.Test;
import static org.junit.Assert.*;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;

public class ControlKeysTest {
    private static List<String> offered() {
        List<String> all = new ArrayList<>(ControlKeys.often());
        all.addAll(ControlKeys.letters()); all.addAll(ControlKeys.numbers()); all.addAll(ControlKeys.functions()); all.addAll(ControlKeys.mouse()); all.addAll(ControlKeys.together());
        return all;
    }
    @Test public void everythingOfferedHasANameCanBeSavedAndIsThereOnce() throws Exception {
        List<String> all = offered();
        assertEquals("offered twice", all.size(), new HashSet<>(all).size());
        for (String b : all) {
            assertEquals(b, ControlLayout.binding(b));
            assertFalse(b + " has no name", ControlKeys.label(b).isEmpty() || ControlKeys.label(b).contains("Key "));
            ControlLayout.shortText(ControlKeys.brief(b), 24);
        }
        assertEquals(26, ControlKeys.letters().size()); assertEquals("Z", ControlKeys.label("key:54")); assertEquals("0", ControlKeys.label("key:7")); assertEquals("F12", ControlKeys.label("key:142"));
        assertEquals("Ctrl + S", ControlKeys.label("key:113+47")); assertEquals("Key 250", ControlKeys.label("key:250"));
    }
    @Test public void whatAGameListensToIsReadWithTheUsualKeysFirst() {
        assertEquals(Arrays.asList("key:111", "key:113", "key:67"), ControlKeys.heard("LeftControl\nRightControl\nBackspace\nEscape\n"));
        assertEquals("both ways of the wheel, and no left click", Arrays.asList("click:right", "wheel:up", "wheel:down"), ControlKeys.heard("Mouse0\r\nWheel\r\nMouse1"));
        assertEquals("letters, digits and the number pad are different keys", Arrays.asList("key:29", "key:8", "key:145"), ControlKeys.heard("A Alpha1 Keypad1"));
        assertEquals("arrows last, the rest as the game asked", Arrays.asList("key:111", "key:62", "key:59", "key:93", "key:19", "key:20"), ControlKeys.heard("UpArrow DownArrow LeftShift Escape PageDown Space"));
        assertEquals("no key has such a name", Collections.emptyList(), ControlKeys.heard("JoystickButton0 F99 \u0000 <html>"));
        assertEquals(Collections.emptyList(), ControlKeys.heard(new java.io.File("not there")));
    }
    @Test public void aButtonAnswersOnlyIfTheGameListensToAllOfIt() {
        List<String> heard = ControlKeys.heard("LeftControl Return Mouse1");
        assertTrue(ControlKeys.answers("click:left", heard)); assertFalse(ControlKeys.answers("none", heard));
        assertTrue(ControlKeys.answers("aim:right", heard)); assertFalse(ControlKeys.answers("wheel:up", heard));
        assertTrue("the right one of two is as good", ControlKeys.answers("key:114", heard)); assertTrue(ControlKeys.answers("key:160", heard));
        assertFalse("S is missing", ControlKeys.answers("key:113+47", heard)); assertTrue(ControlKeys.answers("key:113+66", heard));
    }
}
