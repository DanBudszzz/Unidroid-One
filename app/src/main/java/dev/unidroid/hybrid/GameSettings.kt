package dev.unidroid.hybrid

import dev.unidroid.assets.Bin
import dev.unidroid.assets.BinOut
import dev.unidroid.assets.EngineTrees
import dev.unidroid.assets.Lz4
import dev.unidroid.assets.SerializedLayout
import dev.unidroid.assets.TreeNode
import dev.unidroid.assets.TypeTree
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.Deflater

/**
 * The project settings a game was built with: tags, layers and sorting layers, input axes, physics, time step,
 * quality levels, colour space. Unity reads them from the player's own "globalgamemanagers" before anything else
 * runs and most can't be changed later, so a game on the built-in engine would get the engine's settings
 * ("Tag: Enemy is not defined", "Input Axis Fire4 is not setup", objects falling through the floor).
 *
 * The engine therefore starts from a small package per game: its own data with these objects replaced by the game's.
 */
object GameSettings {
    /** Class id -> the fields to take (null: all of them). The rest stays as the engine was built. */
    private val TAKE: Map<Int, Set<String>?> = mapOf(
        5 to null,          // TimeManager
        13 to null,         // InputManager
        19 to null,         // Physics2DSettings
        47 to null,         // QualitySettings
        55 to null,         // PhysicsManager
        78 to null,         // TagManager
        30 to setOf("m_TransparencySortMode", "m_TransparencySortAxis", "m_LightsUseLinearIntensity", "m_LightsUseColorTemperature"),
        126 to null,        // NavMeshProjectSettings
        11 to setOf("m_Volume", "Rolloff Scale", "Doppler Factor", "Default Speaker Mode", "m_VirtualVoiceCount", "m_RealVoiceCount"),
        129 to setOf("companyName", "productName", "bundleVersion", "m_ActiveColorSpace"),
        // whether any script has OnMouseDown, OnMouseEnter and the like: Unity looks when it builds, and the engine sends none of them if not
        141 to setOf("usesOnMouseEvents"),
    )

    /** Since 2023.2 the player settings end with a number or two that no published layout names; everything before is right. */
    private fun whole(read: Int, size: Int) = read <= size && size - read <= 8

    /** [version]: the game's own version number, for its code: Android only knows the app's. [screen]: see [screen]. */
    class Merged(val data: ByteArray, val taken: List<String>, val failed: List<String>, val version: String?, val screen: Pair<Int, Int> = MONITOR, val linear: Boolean = false)

    /** What most PC games are drawn on, and what they get here if they don't ask for a size of their own. */
    val MONITOR = 1920 to 1080

    /**
     * The picture size the game starts with on a PC. Many games place their menus in fixed numbers of pixels, or
     * for one shape of screen only: on a longer or smaller picture parts of them would lie outside it.
     */
    fun screen(player: Map<String, Any?>): Pair<Int, Int> {
        fun number(k: String) = (player[k] as? Number)?.toInt()
        fun yes(k: String) = player[k]?.let { it == true || (it as? Number)?.toInt()?.let { n -> n != 0 } == true }
        val window = number("fullscreenMode")?.let { it == 3 } ?: (yes("defaultIsFullScreen") == false)
        val w = number("defaultScreenWidth") ?: 0; val h = number("defaultScreenHeight") ?: 0
        if (!window && yes("defaultIsNativeResolution") != false) return MONITOR
        if (w < 160 || h < 160 || w > 5 * h || h > 5 * w) return MONITOR
        val most = maxOf(w / 2560f, h / 1440f, 1f)   // more than any phone shows
        return Math.round(w / most) to Math.round(h / most)
    }

    /** The engine's globalgamemanagers with the game's settings in it. A part that can't be read stays the engine's. */
    fun merge(engine: ByteArray, game: ByteArray, engineTrees: EngineTrees, gameTrees: EngineTrees): Merged {
        val e = SerializedLayout.parse(engine, engine.size.toLong()); val g = SerializedLayout.parse(game, game.size.toLong())
        val taken = ArrayList<String>(); val failed = ArrayList<String>(); var version: String? = null; var size = MONITOR; var linear = false
        fun raw(l: SerializedLayout, file: ByteArray, o: SerializedLayout.Obj): ByteArray {
            val at = (l.dataOffset + o.start).toInt(); return file.copyOfRange(at, at + o.size.toInt())
        }
        fun tree(t: List<TreeNode>) = TypeTree(t.map { TypeTree.Node(it.type, it.name, it.byteSize, it.level, it.meta) })
        fun read(t: List<TreeNode>, b: ByteArray): Map<String, Any?> {
            val s = Bin(b, 0, false); val m = tree(t).read(s)
            check(whole(s.pos, b.size)) { "read ${s.pos} of ${b.size} bytes" }
            return m
        }
        val objects = e.objects.map { o ->
            val own = raw(e, engine, o); val cid = e.classOf(o)
            if (cid !in TAKE) return@map own
            val et = engineTrees.forClass(cid); val gt = gameTrees.forClass(cid)
            val go = g.objects.firstOrNull { g.classOf(it) == cid } ?: return@map own
            val name = et?.firstOrNull()?.type ?: "class $cid"
            try {
                checkNotNull(et); checkNotNull(gt)
                val base = read(et, own); val theirs = read(gt, raw(g, game, go)); val fields = TAKE[cid]
                val out = LinkedHashMap<String, Any?>(base)
                for (k in base.keys) if (k in theirs && (fields == null || k in fields)) out[k] = convert(base[k], theirs[k])
                if (cid == 141 && "usesOnMouseEvents" !in theirs) out["usesOnMouseEvents"] = true
                if (cid == 129) { input(out, theirs); version = theirs["bundleVersion"] as? String; size = screen(theirs); linear = (out["m_ActiveColorSpace"] as? Number)?.toInt() == 1 }
                val b = BinOut(); tree(et).write(out, b); val bytes = b.toByteArray()
                read(et, bytes)   // what the engine will do
                taken += name; bytes
            } catch (x: Exception) { failed += "$name (${x.message})"; own }
        }
        return Merged(put(e, objects), taken, failed, version, size, linear)
    }

    /** The file with other contents in the same objects. */
    private fun put(e: SerializedLayout, objects: List<ByteArray>): ByteArray {
        val data = BinOut(); val places = ArrayList<Pair<Long, Long>>()
        for (o in objects) { data.align(16); places += data.pos.toLong() to o.size.toLong(); data.bytes(o) }
        val bytes = data.toByteArray()
        val (head, _) = e.rewrite(e.externals, newObjects = places, newDataLen = bytes.size.toLong())
        return head + bytes
    }

    /** Where the engine keeps its own shaders. */
    const val SHADERS = "assets/bin/Data/Resources/unity_builtin_extra"
    private const val GAMMA = "#define UNITY_COLORSPACE_GAMMA 1"; private const val LINEAR = "#define UNITY_COLORSPACE_LINEAR "

    /**
     * The engine's shaders for a game that counts in linear colours. Android's films come with colours made for the screen, and
     * Unity's shader for them turns these into linear ones, unless its text says that the player was built for the other
     * kind. The engine was, so every film looked pale. The word is as long as the other; nothing else moves. Null: nothing to do.
     */
    fun linearFilms(file: ByteArray, shader: List<TreeNode>): ByteArray? {
        val e = SerializedLayout.parse(file, file.size.toLong()); var changed = 0
        val tree = TypeTree(shader.map { TypeTree.Node(it.type, it.name, it.byteSize, it.level, it.meta) })
        val from = GAMMA.toByteArray(); val to = LINEAR.toByteArray()
        val objects = e.objects.map { o ->
            val at = (e.dataOffset + o.start).toInt(); val own = file.copyOfRange(at, at + o.size.toInt())
            if (e.classOf(o) != 48) return@map own
            val b = Bin(own, 0, false); val m = LinkedHashMap(tree.read(b)); check(b.pos == own.size) { "a shader of the engine is not understood" }
            fun table(k: String) = (m[k] as List<*>).map { l -> (l as List<*>).map { (it as Number).toInt() } }
            val offsets = table("offsets"); val packed = table("compressedLengths"); val plain = table("decompressedLengths"); val blob = m["compressedBlob"] as ByteArray
            var here = 0
            val parts = offsets.indices.map { i -> offsets[i].indices.map { j ->
                val t = Lz4.decompress(blob, offsets[i][j], packed[i][j], plain[i][j]); var hits = 0; var k = 0
                while (k <= t.size - from.size) if (t[k] == from[0] && from.indices.all { t[k + it] == from[it] }) { to.copyInto(t, k); hits++; k += from.size } else k++
                here += hits; if (hits > 0) Lz4.compress(t) else blob.copyOfRange(offsets[i][j], offsets[i][j] + packed[i][j])
            } }
            if (here == 0) return@map own
            changed += here; var pos = 0
            m["offsets"] = parts.map { l -> l.map { p -> pos.also { pos += p.size } } }; m["compressedLengths"] = parts.map { l -> l.map { it.size } }
            m["compressedBlob"] = BinOut().also { x -> parts.flatten().forEach(x::bytes) }.toByteArray()
            BinOut().also { tree.write(m, it) }.toByteArray()
        }
        return if (changed == 0) null else put(e, objects)
    }

    /** An object of the game under a name the engine bridge knows. */
    class Named(val name: String, val file: String, val pathId: Long)
    const val PRELOAD = "unidroid/preload/"

    /** What the game's settings point to: the render pipeline assets (the general one and those of single quality levels) and everything to be loaded before the game starts. */
    fun named(game: ByteArray, trees: EngineTrees): List<Named> {
        val g = SerializedLayout.parse(game, game.size.toLong()); val out = ArrayList<Named>()
        fun read(cid: Int): Map<String, Any?> {
            val o = g.objects.firstOrNull { g.classOf(it) == cid } ?: return emptyMap(); val t = trees.forClass(cid) ?: return emptyMap()
            val b = Bin(game, (g.dataOffset + o.start).toInt(), false)
            return try { TypeTree(t.map { TypeTree.Node(it.type, it.name, it.byteSize, it.level, it.meta) }).read(b).takeIf { whole((b.pos - g.dataOffset - o.start).toInt(), o.size.toInt()) }.orEmpty() } catch (e: Exception) { emptyMap() }
        }
        fun add(name: String, reference: Any?) {
            val r = reference as? Map<*, *> ?: return; val file = (r["m_FileID"] as? Number)?.toInt() ?: 0; val id = (r["m_PathID"] as? Number)?.toLong() ?: 0
            if (id != 0L) g.externals.getOrNull(file - 1)?.let { out += Named(name, it.path.substringAfterLast('/').lowercase(), id) }
        }
        val graphics = read(30)
        add("unidroid/pipeline", graphics["m_CustomRenderPipeline"])
        // the renderer's own settings: one asset since 2023.2, before that one for each renderer the project ever had
        add("unidroid/pipeline/settings", graphics["m_CurrentRenderPipelineGlobalSettings"] ?: ((graphics["m_SRPDefaultSettings"] as? List<*>)?.firstOrNull() as? Pair<*, *>)?.second)
        (read(47)["m_QualitySettings"] as? List<*>).orEmpty().forEachIndexed { i, q -> add("unidroid/pipeline/$i", (q as? Map<*, *>)?.get("customRenderPipeline")) }
        (read(129)["preloadedAssets"] as? List<*>).orEmpty().forEachIndexed { i, a -> add("$PRELOAD$i", a) }
        return out
    }

    /**
     * The names a game has for its keys ("Skip" for left ctrl and mouse 2), for the engine bridge: one a line, then a tab and the keys as Unity's KeyCode
     * calls them. The engine knows them, but can't be asked for a list. [managers]: the settings the engine starts with.
     */
    fun buttons(managers: ByteArray, trees: EngineTrees): List<String> {
        val l = SerializedLayout.parse(managers, managers.size.toLong()); val o = l.objects.firstOrNull { l.classOf(it) == 13 } ?: return emptyList(); val t = trees.forClass(13) ?: return emptyList()
        return buttons(TypeTree(t.map { TypeTree.Node(it.type, it.name, it.byteSize, it.level, it.meta) }).read(Bin(managers, (l.dataOffset + o.start).toInt(), false)))
    }
    fun buttons(input: Map<String, Any?>): List<String> {
        val all = LinkedHashMap<String, LinkedHashSet<String>>()
        for (a in (input["m_Axes"] as? List<*>).orEmpty()) {
            val m = a as? Map<*, *> ?: continue; val name = (m["m_Name"] as? String)?.takeIf { it.isNotBlank() && '\t' !in it && '\n' !in it } ?: continue
            val keys = listOf("negativeButton", "positiveButton", "altNegativeButton", "altPositiveButton").mapNotNull { key((m[it] as? String).orEmpty()) } +
                (if ((m["type"] as? Number)?.toInt() == 1 && (m["axis"] as? Number)?.toInt() == 2) listOf("Wheel") else emptyList())
            if (keys.isNotEmpty()) all.getOrPut(name) { LinkedHashSet() } += keys
        }
        return all.map { (n, k) -> n + "\t" + k.joinToString(" ") }
    }
    /** "left ctrl" -> "LeftControl"; null for what is on no keyboard and no mouse. */
    private fun key(name: String): String? {
        val n = name.trim().lowercase(); if (n.isEmpty() || n.startsWith("joystick")) return null
        Regex("mouse ([0-6])").matchEntire(n)?.let { return "Mouse" + it.groupValues[1] }; Regex("f1?[0-9]").matchEntire(n)?.let { return n.uppercase() }; Regex("\\[([0-9])]").matchEntire(n)?.let { return "Keypad" + it.groupValues[1] }
        if (n.length == 1) return when (n[0]) { in 'a'..'z' -> n.uppercase(); in '0'..'9' -> "Alpha$n"; '`' -> "BackQuote"; '-' -> "Minus"; '=' -> "Equals"; '[' -> "LeftBracket"; ']' -> "RightBracket"; '\\' -> "Backslash"; ';' -> "Semicolon"; '\'' -> "Quote"; ',' -> "Comma"; '.' -> "Period"; '/' -> "Slash"; else -> null }
        return when (n) { "up", "down", "left", "right" -> n.replaceFirstChar { it.uppercase() } + "Arrow"; "enter" -> "KeypadEnter"; "return", "space", "tab", "backspace", "delete", "insert", "home", "end", "escape" -> n.replaceFirstChar { it.uppercase() }
            "page up" -> "PageUp"; "page down" -> "PageDown"; "caps lock" -> "CapsLock"; "left ctrl" -> "LeftControl"; "right ctrl" -> "RightControl"; "left shift" -> "LeftShift"; "right shift" -> "RightShift"; "left alt" -> "LeftAlt"; "right alt" -> "RightAlt"; else -> null }
    }

    /** Games on the new Input System need the engine's part of it switched on; the old one stays for the runner itself. */
    private fun input(out: MutableMap<String, Any?>, game: Map<String, Any?>) {
        val new = (game["activeInputHandler"] as? Number)?.toInt()?.let { it >= 1 }
            ?: (game["enableNativePlatformBackendsForNewInputSystem"] == true)
        if (new && "activeInputHandler" in out) out["activeInputHandler"] = 2
    }

    /** [theirs] in the shape of [base]: what the game doesn't have stays as in the engine; references don't carry over. */
    @Suppress("UNCHECKED_CAST")
    private fun convert(base: Any?, theirs: Any?): Any? = when {
        base is Map<*, *> && "m_PathID" in base -> mapOf("m_FileID" to 0, "m_PathID" to 0L)
        base is Map<*, *> && theirs is Map<*, *> -> (base as Map<String, Any?>).mapValues { (k, v) -> if (k in theirs) convert(v, theirs[k]) else v }
        base is List<*> && theirs is List<*> -> { val like = base.lastOrNull(); theirs.map { if (like == null) bare(it) else convert(like, it) } }
        // Unity 2023.2 and later keep the time step as a fraction
        base is Number && theirs is Map<*, *> && "m_Count" in theirs -> {
            val rate = theirs["m_Rate"] as? Map<*, *>
            val n = (rate?.get("m_Numerator") as? Number)?.toDouble() ?: 1.0; val d = (rate?.get("m_Denominator") as? Number)?.toDouble() ?: 1.0
            ((theirs["m_Count"] as Number).toDouble() * d / n).toFloat()
        }
        (base is Number || base is Boolean) && (theirs is Number || theirs is Boolean) -> theirs
        base == null || theirs == null || base.javaClass != theirs.javaClass -> if (base is List<*> || base is ByteArray) theirs else base
        else -> theirs
    }
    private fun bare(v: Any?): Any? = when {
        v is Map<*, *> && "m_PathID" in v -> mapOf("m_FileID" to 0, "m_PathID" to 0L)
        v is Map<*, *> -> v.mapValues { bare(it.value) }
        v is List<*> -> v.map { bare(it) }
        else -> v
    }

    const val MANAGERS = "assets/bin/Data/globalgamemanagers"

    /**
     * Writes [out]: the engine's [apk] without its code (which the app has already unpacked), with [entry] replaced.
     * Everything else is copied as it is stored, so this takes a moment only. Unity opens it as its own APK.
     */
    fun writePackage(apk: File, out: File, entry: String, content: ByteArray) = writePackage(apk, out, mapOf(entry to content))
    fun writePackage(apk: File, out: File, contents: Map<String, ByteArray>) {
        class Entry(val central: ByteArray, val name: String, val offset: Long)
        RandomAccessFile(apk, "r").use { z ->
            val tail = ByteArray(minOf(z.length(), 65557L).toInt()); z.seek(z.length() - tail.size); z.readFully(tail)
            var e = tail.size - 22
            while (e >= 0 && le(tail).getInt(e) != 0x06054b50) e--
            require(e >= 0) { "not a zip file: ${apk.name}" }
            val t = le(tail); val count = t.getShort(e + 10).toInt() and 0xFFFF; val size = t.getInt(e + 12); val start = t.getInt(e + 16).toLong() and 0xFFFFFFFFL
            require(count != 0xFFFF && start != 0xFFFFFFFFL) { "zip64 is not supported" }
            val dir = ByteArray(size); z.seek(start); z.readFully(dir); val d = le(dir)
            var p = 0
            val entries = List(count) {
                require(d.getInt(p) == 0x02014b50) { "damaged zip directory" }
                val n = d.getShort(p + 28).toInt() and 0xFFFF; val len = 46 + n + (d.getShort(p + 30).toInt() and 0xFFFF) + (d.getShort(p + 32).toInt() and 0xFFFF)
                Entry(dir.copyOfRange(p, p + len), String(dir, p + 46, n, Charsets.UTF_8), d.getInt(p + 42).toLong() and 0xFFFFFFFFL).also { p += len }
            }.filterNot { it.name.startsWith("lib/") || it.name.endsWith(".dex") || it.name.startsWith("META-INF/") }
            for (entry in contents.keys) require(entries.any { it.name == entry }) { "$entry is missing in ${apk.name}" }
            val temp = File(out.parentFile, out.name + ".part"); temp.parentFile?.mkdirs()
            temp.outputStream().buffered(1 shl 16).use { o ->
                var at = 0L; val central = ByteArrayOutputStream(); val buf = ByteArray(1 shl 16)
                fun put(b: ByteArray, n: Int = b.size) { o.write(b, 0, n); at += n }
                for (x in entries) {
                    val c = le(x.central); val head = ByteArray(30); z.seek(x.offset); z.readFully(head)
                    val h = le(head); require(h.getInt(0) == 0x04034b50) { "damaged zip entry ${x.name}" }
                    val where = at; var stored = c.getInt(20).toLong() and 0xFFFFFFFFL
                    val name = x.name.toByteArray(); var body: ByteArray? = null
                    z.seek(x.offset + 30 + (h.getShort(26).toInt() and 0xFFFF) + (h.getShort(28).toInt() and 0xFFFF))
                    contents[x.name]?.let { content ->
                        val packed = deflate(content); body = packed; stored = packed.size.toLong()
                        c.putShort(10, 8); c.putInt(16, CRC32().apply { update(content) }.value.toInt()); c.putInt(20, packed.size); c.putInt(24, content.size)
                    }
                    // sizes go in the header itself, so no trailing descriptor is needed; stored files stay 4-byte aligned
                    val flags = (c.getShort(8).toInt() and 0x8.inv()).toShort(); c.putShort(8, flags)
                    val method = c.getShort(10); val pad = if (method.toInt() == 0) ((4 - (at + 30 + name.size) % 4) % 4).toInt() else 0
                    val n = ByteBuffer.allocate(30 + name.size + pad).order(ByteOrder.LITTLE_ENDIAN)
                    n.putInt(0x04034b50).putShort(h.getShort(4)).putShort(flags).putShort(method).putInt(c.getInt(12)).putInt(c.getInt(16))
                        .putInt(c.getInt(20)).putInt(c.getInt(24)).putShort(name.size.toShort()).putShort(pad.toShort()).put(name)
                    put(n.array())
                    if (body != null) put(body) else while (stored > 0) {
                        val k = z.read(buf, 0, minOf(stored, buf.size.toLong()).toInt()); require(k > 0) { "zip entry ${x.name} is cut off" }
                        put(buf, k); stored -= k
                    }
                    c.putInt(42, where.toInt()); central.write(x.central)
                }
                val cd = at; put(central.toByteArray())
                put(ByteBuffer.allocate(22).order(ByteOrder.LITTLE_ENDIAN).putInt(0x06054b50).putShort(0).putShort(0)
                    .putShort(entries.size.toShort()).putShort(entries.size.toShort()).putInt(central.size()).putInt(cd.toInt()).putShort(0).array())
            }
            check(temp.renameTo(out)) { "Cannot write ${out.name}" }
        }
    }

    private fun le(b: ByteArray) = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
    private fun deflate(b: ByteArray): ByteArray {
        val d = Deflater(6, true); d.setInput(b); d.finish(); val o = ByteArrayOutputStream(); val buf = ByteArray(1 shl 14)
        while (!d.finished()) o.write(buf, 0, d.deflate(buf))
        d.end(); return o.toByteArray()
    }
}
