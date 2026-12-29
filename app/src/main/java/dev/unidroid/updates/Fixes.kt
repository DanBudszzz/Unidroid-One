package dev.unidroid.updates

import android.content.Context
import dev.unidroid.AppLog
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.PublicKey
import java.security.Signature
import java.security.spec.X509EncodedKeySpec

/**
 * Repairs without a new app. Most of what makes a PC game run is one small library, the engine bridge, and that can be replaced by itself.
 * It lies in the public repository, with a list that says what it is and is signed: the app only takes what was signed with the
 * key that belongs to the one below. Nothing about this phone or its games is sent.
 */
object Fixes {
    const val REPO = "DanBudszzz/Unidroid-One"
    private const val PLACE = "https://raw.githubusercontent.com/$REPO/main/fixes/"
    private const val KEY = "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEVaPxnjW8/Cl2GQEK0i+llOa5NIvnKqbk95/ef5SPZ+w2aEw2FcgFZ7mtmvA+9UFIj5q/Ww7EOkARXk7opWnq7w=="
    const val LIST = "fixes.json"; const val SIGNATURE = "fixes.json.sig"
    /** What a fix can replace, and how large it may be. */
    private val PARTS = mapOf("bridge.dll" to (8 shl 20), "tested.txt" to (1 shl 20))

    class Part(val name: String, val from: String, val sha256: String)
    /** [first] to [last]: the versions of the app it is made for. */
    class Fix(val number: Int, val date: String, val first: Int, val last: Int, val repairs: List<String>, val parts: List<Part>) { fun fits(app: Int) = app in first..last }

    fun key(base64: String): PublicKey = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(unpack(base64)))
    /** Throws unless [list] was signed with the key that belongs to [key]. */
    fun read(list: ByteArray, signature: ByteArray, key: PublicKey): Fix {
        val real = runCatching { Signature.getInstance("SHA256withECDSA").run { initVerify(key); update(list); verify(unpack(signature.decodeToString().trim())) } }.getOrDefault(false)
        require(real) { "This fix was not made by Unidroid, so it was not taken." }
        val o = JSONObject(list.decodeToString()); require(o.getInt("format") == 1) { "This fix needs a newer Unidroid." }; val p = o.getJSONArray("parts"); val r = o.getJSONArray("repairs")
        return Fix(o.getInt("number"), o.getString("date"), o.getInt("firstApp"), o.getInt("lastApp"), (0 until r.length()).map { r.getString(it) }, (0 until p.length()).map { i -> p.getJSONObject(i).let { Part(it.getString("name"), it.getString("file"), it.getString("sha256")) } }.filter { it.name in PARTS }.onEach { require(Regex("[A-Za-z0-9._-]{1,80}").matches(it.from) && !it.from.startsWith(".")) { "This fix names a file it can't have." } })
    }
    /** Base64; Android has a class for it only since version 8. */
    private fun unpack(s: String): ByteArray { val o = java.io.ByteArrayOutputStream(); var bits = 0; var n = 0; for (c in s) { val v = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/".indexOf(c); if (c == '=') break; require(v >= 0) { "not Base64" }; bits = (bits shl 6 or v) and 0xffffff; n += 6; if (n >= 8) { n -= 8; o.write(bits shr n) } }; return o.toByteArray() }
    fun hash(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    // ---- on this phone ------------------------------------------------------------------------------------------------

    private fun prefs(c: Context) = c.getSharedPreferences("fixes", Context.MODE_PRIVATE)
    fun byItself(c: Context) = prefs(c).getBoolean("auto", true)
    fun byItself(c: Context, on: Boolean) = prefs(c).edit().putBoolean("auto", on).apply()
    private fun home(c: Context) = File(c.filesDir, "fixes")
    @Suppress("DEPRECATION") private fun app(c: Context) = c.packageManager.getPackageInfo(c.packageName, 0).versionCode
    @Volatile private var now: Pair<Long, Fix?>? = null
    /** The fix in use. One for another version of the app doesn't count: a new app brings everything itself. */
    fun current(c: Context): Fix? {
        val f = File(home(c), LIST); val at = f.lastModified(); now?.let { if (it.first == at) return it.second }
        return (if (!f.isFile) null else runCatching { read(f.readBytes(), File(home(c), SIGNATURE).readBytes(), key(KEY)) }.onFailure { AppLog.e("Fixes", "what is installed can't be read", it) }.getOrNull()?.takeIf { it.fits(app(c)) }).also { now = at to it }
    }
    /** A part the fix brings, null if the app's own is to be used. */
    fun part(c: Context, name: String): ByteArray? { val p = current(c)?.parts?.firstOrNull { it.name == name } ?: return null; return runCatching { File(home(c), name).readBytes() }.getOrNull()?.takeIf { hash(it) == p.sha256 } }
    /** What runs the games: the app's version and the fix. When it changes, games are tried the normal way again. */
    fun version(c: Context, app: String) = current(c)?.let { "$app, fix ${it.number}" } ?: app
    fun takeBack(c: Context) { home(c).deleteRecursively(); now = null }

    // ---- from the repository ---------------------------------------------------------------------------------------------

    private fun fetch(name: String, most: Int): ByteArray? {
        val u = URL(PLACE + name).openConnection() as HttpURLConnection; u.connectTimeout = 10_000; u.readTimeout = 20_000; u.setRequestProperty("User-Agent", "Unidroid"); u.useCaches = false
        try { if (u.responseCode == 404) return null; check(u.responseCode == 200) { "GitHub answered ${u.responseCode}. Try again later." }
            return u.inputStream.use { i -> val o = java.io.ByteArrayOutputStream(); val b = ByteArray(1 shl 15); while (true) { val n = i.read(b); if (n < 0) break; o.write(b, 0, n); check(o.size() <= most) { "The file is larger than it should be." } }; o.toByteArray() } } finally { u.disconnect() }
    }
    /** Looks for a newer fix and takes it; null: there is none for this app. Call it in the background. */
    @Synchronized fun get(c: Context): Fix? {
        val list = fetch(LIST, 1 shl 18); prefs(c).edit().putLong("looked", System.currentTimeMillis()).apply(); if (list == null) return null
        val signature = fetch(SIGNATURE, 4096) ?: error("The fix isn't signed, so it was not taken."); val f = read(list, signature, key(KEY))
        if (!f.fits(app(c)) || f.number <= maxOf(current(c)?.number ?: 0, 0)) return null
        val part = File(c.filesDir, "fixes.part"); part.deleteRecursively(); check(part.mkdirs()) { "No space for the fix." }
        try {
            for (p in f.parts) { val b = fetch(p.from, PARTS[p.name]!!) ?: error("A part of the fix is missing on GitHub."); check(hash(b) == p.sha256) { "A part of the fix arrived damaged." }; File(part, p.name).writeBytes(b) }
            File(part, SIGNATURE).writeBytes(signature); File(part, LIST).writeBytes(list)
            home(c).deleteRecursively(); check(part.renameTo(home(c))) { "The fix can't be put in place." }; now = null
        } finally { part.deleteRecursively() }
        AppLog.i("Fixes", "fix ${f.number} of ${f.date}: ${f.repairs.joinToString()}"); return f
    }
    /** Once a day, if nobody minds. */
    fun daily(c: Context): Fix? = if (!byItself(c) || System.currentTimeMillis() - prefs(c).getLong("looked", 0) < 20 * 3600_000L) null else runCatching { get(c) }.onFailure { AppLog.w("Fixes", "no look for fixes today: $it") }.getOrNull()
}
