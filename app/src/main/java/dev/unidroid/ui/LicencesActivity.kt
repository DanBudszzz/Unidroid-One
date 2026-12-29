package dev.unidroid.ui

import android.app.Activity
import android.os.Bundle
import dev.unidroid.R
import dev.unidroid.ui.Look.column
import dev.unidroid.ui.Look.icon
import dev.unidroid.ui.Look.muted
import dev.unidroid.ui.Look.pad
import dev.unidroid.ui.Look.page
import dev.unidroid.ui.Look.row

/** Parts made by others: what each does here, and its licence. */
class LicencesActivity : Screen() {
    private class Part(val name: String, val does: String, val licence: String, val file: String)
    private val parts = listOf(
        Part("HybridCLR", "Runs the game's C# code on the phone", "MIT", "HybridCLR.txt"), Part("Mono.Cecil", "Reads and changes the game's code files", "MIT", "Mono.Cecil.txt"),
        Part("Mono class libraries", "Old Asian text encodings", "MIT", "Mono-class-libraries.txt"), Part("HLSLcc", "Translates the game's shaders", "MIT", "HLSLcc.txt"), Part("PurismCore", "Moving Live2D characters", "MIT", "PurismCore.txt"), Part("GeMote", "How files of moving E-mote characters are built", "MIT", "GeMote.txt"), Part("etcpak and bcdec", "Pack pictures in low-end mode", "BSD 3-clause, MIT", "etcpak.txt"), Part("libarchive", "Opens RAR and 7z files", "BSD 2-clause", "libarchive.txt"), Part("XZ Utils", "Compressed parts of 7z files", "0BSD", "XZ-Utils.txt"),
        Part("libwebp", "Pictures in WebP format", "BSD 3-clause", "libwebp.txt"),
        Part("vgmstream", "Reads the sounds of FMOD, Wwise and CRIWARE", "ISC", "vgmstream.txt"), Part("Vorbis and Ogg", "Compressed sound", "BSD 3-clause", "Vorbis-and-Ogg.txt"),
        Part("wwiser", "Taught Unidroid how Wwise's banks are laid out", "ISC", "wwiser.txt"), Part("FModBankParser", "Taught Unidroid how FMOD's banks are laid out", "Apache 2.0", "FModBankParser.txt"),
        Part("MoonSharp", "Fixes written in Lua", "BSD 3-clause", "MoonSharp.txt"), Part("XZ for Java", "Compressed game data", "0BSD", "XZ-for-Java.txt"),
        Part("Kotlin, AndroidX Annotation, libc++", "What the app itself is made with", "Apache 2.0", "Apache-2.0.txt"))
    private var open: String? = null

    override fun onCreate(savedInstanceState: Bundle?) { super.onCreate(savedInstanceState); open = savedInstanceState?.getString("open"); build() }
    override fun onSaveInstanceState(outState: Bundle) { outState.putString("open", open); super.onSaveInstanceState(outState) }
    @Deprecated("Deprecated in Java") override fun onBackPressed() { if (open != null) { open = null; build() } else @Suppress("DEPRECATION") super.onBackPressed() }

    private fun build() {
        val part = parts.firstOrNull { it.file == open }
        if (part != null) page(part.name, column(muted(runCatching { assets.open("licenses/${part.file}").use { it.readBytes().decodeToString() } }.getOrDefault("This licence text is missing.")).apply { setTextIsSelectable(true) }.pad(20, 8, 20, 8)))
        else page("Licences", column().apply { parts.forEach { p -> addView(row(0, p.name, "${p.does}. ${p.licence}", icon(R.drawable.ic_next, getColor(R.color.muted))) { open = p.file; build() }) }; addView(muted("The Unity engine inside belongs to Unity Technologies.").pad(20, 16, 20, 0)) })
    }
}
