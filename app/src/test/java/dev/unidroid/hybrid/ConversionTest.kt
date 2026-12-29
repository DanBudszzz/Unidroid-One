package dev.unidroid.hybrid

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

/** Which prepared games are converted once more after an update of the app. */
class ConversionTest {
    private fun outdated(conversion: Int?, unity: String) = HybridPrep.outdated(JSONObject().put("sourceUnity", unity).apply { conversion?.let { put("conversion", it) } })

    @Test fun onlyGamesTheChangeConcerns() {
        assertEquals(true, outdated(20, "2017.3.1f1"))      // lists of enums in a generic class were left out
        assertEquals(true, outdated(20, "2019.4.13f1"))
        assertEquals(false, outdated(20, "2020.1.0f1"))
        assertEquals(true, outdated(22, "5.5.0f3"))         // its own shaders drew nothing
        assertEquals(false, outdated(22, "5.6.1f1")); assertEquals(false, outdated(22, "2022.3.10f1"))
        assertEquals(false, outdated(20, "6000.0.48f1"))
        assertEquals(true, outdated(21, "2019.4.13f1"))      // names of a cutscene's links that are numbers
        assertEquals(true, outdated(21, "2021.3.4f1c1"))     // a sky of the edition for China
        assertEquals(false, outdated(21, "2021.3.4f1"))
        assertEquals(false, outdated(HybridPrep.CONVERSION, "2017.3.1f1"))
    }

    @Test fun olderOnesAlways() {
        assertEquals(true, outdated(19, "2021.3.18f1"))
        assertEquals(true, outdated(null, "2021.3.18f1"))
        assertEquals(true, outdated(20, ""))
    }
}
