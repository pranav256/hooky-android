package dev.pivocut.android.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class AnalysisSettingsTest {
    @Test
    fun modelNamesUseSupportedIdentifierCharacters() {
        for (name in listOf("gemini-3.8-flash", "Gemini_Model.1", "._-", "123")) {
            assertEquals(name, validatedModelName(name))
        }
        assertEquals("gemini-3.8-flash", validatedModelName("  gemini-3.8-flash  "))
    }

    @Test
    fun modelNamesRejectEmptyPathsAndNonAsciiCharacters() {
        val invalidNames = listOf(
            "", "   ", "models/gemini-3.8-flash", "gemini flash",
            "gemini\nflash", "gemini?key=secret", "gémīni",
        )
        for (name in invalidNames) {
            assertThrows(IllegalArgumentException::class.java) { validatedModelName(name) }
        }
    }
}
