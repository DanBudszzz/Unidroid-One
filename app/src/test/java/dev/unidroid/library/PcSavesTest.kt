package dev.unidroid.library

import org.junit.Assert.*
import org.junit.Test

class PcSavesTest {
    private fun places(vararg names: String, there: List<String> = emptyList(), pack: String = "") = PcSaves.places(names.toList(), there, "Maker Co.", "My Novel", pack)

    @Test fun windowsFolders() = assertEquals(mapOf("Users/me/AppData/LocalLow/Maker Co_/My Novel/Saves/1.sav" to "Saves/1.sav", "x/AppData/Roaming/Maker/N/a.dat" to "Windows/AppData/Roaming/Maker/N/a.dat", "Documents/My Games/N/b.dat" to "Windows/Documents/My Games/N/b.dat"),
        places("Users/me/AppData/LocalLow/Maker Co_/My Novel/Saves/1.sav", "x/AppData/Roaming/Maker/N/a.dat", "Documents/My Games/N/b.dat", "x/AppData/LocalLow/Maker Co_/My Novel"))
    @Test fun theFolderItWasPackedInGoes() { assertEquals(mapOf("My Novel/Saves/1.sav" to "Saves/1.sav", "My Novel/a.json" to "a.json"), places("My Novel/Saves/1.sav", "My Novel/a.json")); assertEquals(mapOf("Maker Co/My Novel/1.sav" to "1.sav"), places("Maker Co/My Novel/1.sav")); assertEquals(mapOf("backup/1.sav" to "1.sav"), places("backup/1.sav", pack = "backup")) }
    @Test fun otherFoldersStay() = assertEquals(mapOf("SaveData/1.sav" to "SaveData/1.sav", "SaveData/2.sav" to "SaveData/2.sav"), places("SaveData/1.sav", "SaveData/2.sav"))
    @Test fun wherTheGameHasThemAlready() {
        val there = listOf("Windows/AppData/Roaming/novel/N/savedatageneral.dat", "Windows/AppData/Roaming/novel/N/x.json")
        assertEquals(mapOf("N/savedatageneral.dat" to "Windows/AppData/Roaming/novel/N/savedatageneral.dat", "N/savedata0007.dat" to "Windows/AppData/Roaming/novel/N/savedata0007.dat", "N/pic/7.png" to "Windows/AppData/Roaming/novel/N/pic/7.png"), places("N/savedatageneral.dat", "N/savedata0007.dat", "N/pic/7.png", there = there))
    }
    @Test fun whatIsNoSaveAndWhatIsDangerous() = assertEquals(emptyMap<String, String>(), places("My Novel/Player.log", "prefs.reg", "../../etc/x"))

    @Test fun registry() {
        val reg = "Windows Registry Editor Version 5.00\r\n\r\n[HKEY_CURRENT_USER\\Software\\Maker Co.\\My Novel]\r\n\"Level_h193429431\"=dword:0000002a\r\n\"Minus_h1\"=dword:ffffffff\r\n\"Volume_h2\"=hex(4):00,00,00,00,00,00,e0,3f\r\n\"Name of\\\"it_h3\"=hex:e3,82,86,\\\r\n  41,00\r\n\"Screenmanager Fullscreen mode_h3630240806\"=dword:00000001\r\n\"other\"=dword:00000001\r\n"
        val want = mapOf<String, Any>("Level" to 42, "Minus" to -1, "Volume" to 0.5f, "Name of\"it" to "ゆA")
        assertEquals(want, PcSaves.registry(reg.toByteArray())); assertEquals(want, PcSaves.registry(byteArrayOf(-1, -2) + reg.toByteArray(Charsets.UTF_16LE)))
    }
    @Test fun settingsAreMerged() {
        val now = "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map>\n    <int name=\"Level\" value=\"1\" />\n    <string name=\"Old%20one\">a%20b</string>\n</map>\n"
        val x = PcSaves.merge(now, mapOf("Level" to 42, "Volume" to 0.5f, "Na me" to "ゆ<&"))
        assertEquals("<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map>\n    <int name=\"Level\" value=\"42\" />\n    <string name=\"Old%20one\">a%20b</string>\n    <float name=\"Volume\" value=\"0.5\" />\n    <string name=\"Na%20me\">%E3%82%86%3C%26</string>\n</map>\n", x)
        assertEquals("merging nothing changes nothing", x, PcSaves.merge(x, emptyMap())); assertTrue(PcSaves.merge(null, mapOf("a" to 1)).contains("<int name=\"a\" value=\"1\" />"))
    }
}
