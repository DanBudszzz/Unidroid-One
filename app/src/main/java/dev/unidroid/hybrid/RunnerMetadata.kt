package dev.unidroid.hybrid

import dev.unidroid.assets.Bin
import dev.unidroid.assets.UnityBundle
import java.io.File
import java.util.zip.ZipFile

/** Reads the engine version without assuming an older SerializedFile header size. */
object RunnerMetadata {
    fun unityVersion(apk: File): String? = runCatching {
        ZipFile(apk).use { z ->
            val e = z.getEntry("assets/bin/Data/globalgamemanagers")
                ?: z.getEntry("assets/bin/Data/data.unity3d") ?: return null
            versionFromHeader(z.getInputStream(e).use { UnityBundle.readUpTo(it, 256) })
        }
    }.getOrNull()

    fun versionFromHeader(head: ByteArray): String? = runCatching {
        val b = Bin(head, 0, true)
        val version = if (UnityBundle.isBundle(head)) {
            b.cstr(); b.i32(); b.cstr(); b.cstr()
        } else {
            require(head.size >= 20)
            b.pos = 8; val format = b.i32()
            require(format in 17..dev.unidroid.assets.SerializedLayout.NEWEST)
            b.pos = if (format >= 22) 48 else 20
            require(head.size > b.pos)
            b.cstr()
        }
        normal(version)
    }.getOrNull()

    /** Unity's builds for China add a suffix to the same version: 2023.2.20f1c1 is 2023.2.20f1. */
    fun normal(version: String?): String? = Regex("^(\\d+\\.\\d+\\.\\d+[abfp]\\d+)(c\\d+)?$").find(version ?: "")?.groupValues?.get(1)
}
