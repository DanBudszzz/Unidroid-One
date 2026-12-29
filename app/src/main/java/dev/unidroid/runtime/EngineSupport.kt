package dev.unidroid.runtime

/** Versions describe an engine contract, not a range of compatible native ABIs. */
object EngineSupport {
    private val version = Regex("[0-9]+\\.[0-9]+\\.[0-9]+[abfp][0-9]+")

    fun exact(source: String?, engine: String?): Boolean =
        source != null && version.matches(source) && source == engine
}
