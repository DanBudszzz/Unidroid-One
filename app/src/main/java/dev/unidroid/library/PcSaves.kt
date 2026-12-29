package dev.unidroid.library

import java.io.StringReader
import java.io.StringWriter

/** Saves a game made on a PC, and where they belong here. Nothing in this file touches Android. */
object PcSaves {
    // ---- files --------------------------------------------------------------------------------------------------------

    private fun plain(s: String) = s.lowercase().filter { it.isLetterOrDigit() }
    /** Folders Windows keeps such files in, and what the engine bridge names them (PcSystem in PcGame.cs). */
    private val WINDOWS = listOf(listOf("AppData", "Roaming") to "Windows/AppData/Roaming", listOf("AppData", "Local") to "Windows/AppData/Local", listOf("Documents") to "Windows/Documents", listOf("My Documents") to "Windows/Documents", listOf("Saved Games") to "Windows/Saved Games", listOf("ProgramData") to "Windows/ProgramData")

    /**
     * Where each of [names] ("folder/file") goes below the game's save folder; those left out aren't saves. [there]: what the game
     * has written here already. A file it knows by name goes where it lies now, and everything from the same folder with it.
     */
    fun places(names: List<String>, there: List<String>, company: String, product: String, pack: String = ""): Map<String, String> {
        val out = LinkedHashMap<String, String>(); val left = ArrayList<List<String>>()
        for (n in names) {
            val p = n.split('/', '\\').filter { it.isNotEmpty() && it != "." }; if (p.isEmpty() || ".." in p || n.endsWith("/") || p.last().endsWith(".reg", true) || p.last().equals("Player.log", true) || p.last().equals("Player-prev.log", true)) continue
            val low = p.indexOfFirst { it.equals("LocalLow", true) }
            if (low >= 0) { if (p.size > low + 3) out[n] = p.drop(low + 3).joinToString("/"); continue }
            val win = WINDOWS.firstNotNullOfOrNull { (path, to) -> (0..p.size - path.size - 1).firstOrNull { i -> path.indices.all { p[i + it].equals(path[it], true) } }?.let { to + "/" + p.drop(it + path.size).joinToString("/") } }
            if (win != null) out[n] = win else left += p
        }
        // folders where a file of the same name lies here already
        val homes = HashMap<String, String>(); val known = there.groupBy({ it.substringAfterLast('/').lowercase() }, { it.substringBeforeLast('/', "") })
        for (p in left) known[p.last().lowercase()]?.distinct()?.singleOrNull()?.let { homes.putIfAbsent(p.dropLast(1).joinToString("/"), it) }
        // the folders around everything are only the ones it was packed in, if they are called like the game, its maker or the file itself
        var top = 0; val own = setOf(plain(company), plain(product), plain(pack)) - ""
        while (left.isNotEmpty() && left.all { it.size > top + 1 && it[top] == left[0][top] } && plain(left[0][top]) in own) top++
        for (p in left) {
            val dir = p.dropLast(1); val home = dir.indices.reversed().map { dir.take(it + 1) }.plusElement(emptyList()).firstOrNull { it.joinToString("/") in homes }
            out[names.first { n -> n.split('/', '\\').filter { it.isNotEmpty() && it != "." } == p }] = if (home != null) (listOf(homes[home.joinToString("/")]!!) + p.drop(home.size)).filter { it.isNotEmpty() }.joinToString("/") else p.drop(top).joinToString("/")
        }
        return out
    }

    // ---- the registry ---------------------------------------------------------------------------------------------------

    /** What Unity's PlayerPrefs hold, by name: an Int, a Float or a String. */
    fun registry(bytes: ByteArray): Map<String, Any> {
        val text = when { bytes.size > 1 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte() -> String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE); else -> String(bytes, Charsets.UTF_8) }
        val out = LinkedHashMap<String, Any>(); val lines = text.replace("\r", "").replace(Regex("\\\\\n\\s*"), "").lines()
        for (l in lines) {
            val m = VALUE.matchEntire(l.trim()) ?: continue; val name = m.groupValues[1].replace("\\\"", "\"").replace("\\\\", "\\"); val key = name.replace(Regex("_h\\d+$"), ""); if (key == name || OWN.containsMatchIn(key)) continue
            val v = m.groupValues[2]
            fun hex(s: String) = s.split(',').mapNotNull { it.trim().toIntOrNull(16)?.toByte() }.toByteArray()
            out[key] = when {
                v.startsWith("dword:") -> v.substring(6).trim().toLongOrNull(16)?.toInt() ?: continue
                v.startsWith("hex(4):") -> hex(v.substring(7)).let { b -> if (b.size == 8) java.nio.ByteBuffer.wrap(b).order(java.nio.ByteOrder.LITTLE_ENDIAN).double.toFloat() else if (b.size == 4) java.nio.ByteBuffer.wrap(b).order(java.nio.ByteOrder.LITTLE_ENDIAN).int else null } ?: continue
                v.startsWith("hex:") -> hex(v.substring(4)).let { b -> String(b, 0, if (b.isNotEmpty() && b.last() == 0.toByte()) b.size - 1 else b.size, Charsets.UTF_8) }
                v.startsWith("\"") && v.endsWith("\"") && v.length > 1 -> v.substring(1, v.length - 1).replace("\\\"", "\"").replace("\\\\", "\\")
                else -> continue
            }
        }
        return out
    }
    private val VALUE = Regex("\"((?:[^\"\\\\]|\\\\.)*)\"=(.*)")
    /** The PC's window and screen, and Unity's own notes. */
    private val OWN = Regex("^(Screenmanager |unity\\.|UnityGraphicsQuality|UnitySelectMonitor)", RegexOption.IGNORE_CASE)

    /** As android.net.Uri.encode does it, which is how the engine writes names and texts. */
    fun encode(s: String): String = buildString { for (b in s.toByteArray()) { val c = b.toInt().toChar(); if (b > 0 && (c.isLetterOrDigit() || c in "_-!.~'()*")) append(c) else append("%%%02X".format(b.toInt() and 255)) } }
    private fun xml(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    /** [now]: the game's stored settings as Android keeps them, or null. The same file with [values] in it. */
    fun merge(now: String?, values: Map<String, Any>): String {
        val keep = LinkedHashMap<String, String>()
        if (now != null) {
            val doc = javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(org.xml.sax.InputSource(StringReader(now))).documentElement.childNodes
            for (i in 0 until doc.length) (doc.item(i) as? org.w3c.dom.Element)?.let { e -> val n = e.getAttribute("name"); keep[n] = if (e.tagName == "string") line(n, e.textContent) else "    <${e.tagName} name=\"${xml(n)}\" value=\"${xml(e.getAttribute("value"))}\" />" }
        }
        for ((k, v) in values) { val n = encode(k); keep[n] = when (v) { is Int -> "    <int name=\"${xml(n)}\" value=\"$v\" />"; is Float -> "    <float name=\"${xml(n)}\" value=\"$v\" />"; else -> line(n, encode(v.toString())) } }
        return StringWriter().apply { write("<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map>\n"); keep.values.forEach { write(it + "\n") }; write("</map>\n") }.toString()
    }
    private fun line(name: String, text: String) = "    <string name=\"${xml(name)}\">${xml(text)}</string>"
}
