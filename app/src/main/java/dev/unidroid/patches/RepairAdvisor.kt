package dev.unidroid.patches

/** Recommendations identify supported repair classes; unknown errors never trigger code changes. */
object RepairAdvisor {
    data class Finding(val category: String, val summary: String, val action: String)
    fun analyze(text: String): List<Finding> = buildList {
        if (text.contains("Encoding 932") || text.contains("\"category\":\"encoding.cp932\""))
            add(Finding("encoding.cp932", "Old Japanese text could not be read", "Convert the game again, from the menu of its page. If that doesn't help, share the report."))
        if (text.contains("Invalid framework type scope") || (text.contains("System.Object") && text.contains("UnityEngine.CoreModule")))
            add(Finding("type.framework-scope", "Part of the game's code doesn't fit the engine", "Share the report, so that it can be fixed for every game like it."))
        if (text.contains("bundle layout") || text.contains("scene layout"))
            add(Finding("bundle.layout", "The converted data doesn't fit the engine", "Convert the game again, from the menu of its page."))
        if (text.contains("DllNotFoundException") || text.contains("EntryPointNotFoundException"))
            add(Finding("native.library", "The game asked for a part made only for PCs", "What that part does is missing here. The rest of the game can still work."))
        if (isEmpty() && text.contains("Exception")) add(Finding("unknown", "The game reported an error", "Many games do and play on. If something looked wrong, share the report."))
    }
}
