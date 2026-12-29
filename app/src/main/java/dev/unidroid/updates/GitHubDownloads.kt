package dev.unidroid.updates

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.CancellationException

/** Only the API receives credentials. Redirected asset requests never carry them. */
class GitHubDownloads(private val repo: String, private val token: String?, private val cancelled: () -> Boolean = { false }) {
    data class Catalog(val entries: List<ReleaseCatalog.Entry>, val assets: List<ReleaseCatalog.Asset>,
                       val unavailableRunners: List<ReleaseCatalog.UnavailableRunner>)

    fun catalog(): Catalog {
        val releases = JSONArray()
        for (page in 1..4) {
            checkCancelled()
            val response = JSONArray(apiText("releases?per_page=50&page=$page"))
            for (i in 0 until response.length()) releases.put(response.getJSONObject(i))
            if (response.length() < 50) break
        }
        val assets = ReleaseCatalog.assets(releases)
        fun metadata(name: String): JSONObject? = assets.singleOrNull { it.release == "runners" && it.name == name }?.let {
            require(it.size <= MAX_METADATA && ReleaseCatalog.validDownload(it)) { "Invalid download metadata" }
            val out = ByteArrayOutputStream()
            openAsset(it.id).use { stream -> VerifiedDownload.copy(stream, out, it, cancelled) }
            JSONObject(out.toString("UTF-8"))
        }
        // A malformed advertised status/catalog is an error, never a reason to show withdrawn builds.
        val status = metadata("status.json")
        val catalog = metadata("catalog.json")
        return Catalog(ReleaseCatalog.entries(assets, status, catalog), assets, ReleaseCatalog.unavailableRunners(catalog))
    }

    fun download(asset: ReleaseCatalog.Asset, directory: File, progress: (Long, Long) -> Unit): File {
        require(ReleaseCatalog.validDownload(asset)) { "This download has no valid size or SHA-256 checksum" }
        require(directory.isDirectory || directory.mkdirs()) { "Cannot create download folder" }
        require(directory.usableSpace >= asset.size + (16L shl 20)) { "Not enough free space for this download" }
        val partial = File.createTempFile("download-", ".partial", directory)
        val target = File(directory, asset.name)
        try {
            openAsset(asset.id).use { input ->
                partial.outputStream().use { output ->
                    VerifiedDownload.copy(input, output, asset, cancelled, progress)
                    output.fd.sync()
                }
            }
            checkCancelled()
            require(!target.exists() || target.delete()) { "Cannot replace cached download" }
            require(partial.renameTo(target)) { "Cannot finish the download" }
            return target
        } finally { partial.delete() }
    }

    private fun apiText(path: String): String {
        val connection = connection(URL("https://api.github.com/repos/$repo/$path"), authenticated = true)
        connection.setRequestProperty("Accept", "application/vnd.github+json")
        try {
            requireSuccess(connection)
            return connection.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(16384)
                while (true) {
                    checkCancelled()
                    val n = input.read(buffer); if (n < 0) break
                    require(out.size() + n <= MAX_METADATA) { "GitHub response is too large" }
                    out.write(buffer, 0, n)
                }
                out.toString("UTF-8")
            }
        } finally { connection.disconnect() }
    }

    private fun openAsset(id: Long): InputStream {
        require(id > 0)
        var url = URL("https://api.github.com/repos/$repo/releases/assets/$id")
        for (hop in 0..5) {
            checkCancelled()
            require(url.protocol == "https" && url.userInfo == null) { "Unsafe download redirect" }
            val c = connection(url, authenticated = hop == 0)
            c.setRequestProperty("Accept", "application/octet-stream")
            try {
                if (c.responseCode in setOf(301, 302, 303, 307, 308)) {
                    val location = c.getHeaderField("Location") ?: error("Missing download location")
                    url = URL(url, location); c.disconnect(); continue
                }
                requireSuccess(c)
                return object : FilterInputStream(c.inputStream) {
                    override fun close() { try { super.close() } finally { c.disconnect() } }
                }
            } catch (error: Exception) { c.disconnect(); throw error }
        }
        error("Too many download redirects")
    }

    private fun connection(url: URL, authenticated: Boolean): HttpURLConnection = (url.openConnection() as HttpURLConnection).apply {
        connectTimeout = 15000; readTimeout = 30000; instanceFollowRedirects = false
        setRequestProperty("User-Agent", "Unidroid")
        if (authenticated && !token.isNullOrBlank()) setRequestProperty("Authorization", "Bearer $token")
    }
    private fun requireSuccess(c: HttpURLConnection) {
        when (c.responseCode) {
            200 -> Unit
            401 -> error("GitHub sign-in has expired. Update your access token in Connection settings.")
            403, 404 -> error("GitHub access is unavailable (${c.responseCode}). This repository needs a token with Contents: read access; rate limits can also apply.")
            else -> error("GitHub returned HTTP ${c.responseCode}. Please try again.")
        }
    }
    private fun checkCancelled() { if (cancelled()) throw CancellationException("Download cancelled") }
    companion object {
        private const val MAX_METADATA = 2L shl 20
    }
}

/** Shared by APK, pack and catalog downloads; checks the complete stream before publication. */
object VerifiedDownload {
    fun copy(input: InputStream, output: java.io.OutputStream, asset: ReleaseCatalog.Asset,
             cancelled: () -> Boolean = { false }, progress: (Long, Long) -> Unit = { _, _ -> }) {
        require(ReleaseCatalog.validDownload(asset)) { "Missing download verification data" }
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(65536)
        var count = 0L; var reported = 0L
        while (true) {
            if (cancelled()) throw CancellationException("Download cancelled")
            val n = input.read(buffer); if (n < 0) break
            count += n
            require(count <= asset.size) { "Download is larger than its published size" }
            digest.update(buffer, 0, n); output.write(buffer, 0, n)
            val now = System.nanoTime()
            if (now - reported >= 200000000L) { progress(count, asset.size); reported = now }
        }
        require(count == asset.size) { "Download was incomplete" }
        val actual = digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
        require(actual.equals(asset.digest.removePrefix("sha256:"), ignoreCase = true)) { "Download checksum does not match GitHub" }
        if (cancelled()) throw CancellationException("Download cancelled")
        progress(count, count)
    }
}
