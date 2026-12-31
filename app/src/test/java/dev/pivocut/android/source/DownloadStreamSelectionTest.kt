package dev.pivocut.android.source

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class DownloadStreamSelectionTest {
    @Test fun acceptsA240pStreamWhenLowerResolutionsAreUnavailable() {
        assertEquals(240, listOf(240).selectDownloadStream { it })
    }

    @Test fun acceptsA360pStreamWhenLowerResolutionsAreUnavailable() {
        assertEquals(360, listOf(360).selectDownloadStream { it })
    }

    @Test fun fallsBackToTheSmallestSupportedHigherResolution() {
        assertEquals(240, listOf(1080, 360, 240, 720).selectDownloadStream { it })
    }

    @Test fun keepsTheHighestResolutionAtOrBelow144pWhenAvailable() {
        assertEquals(144, listOf(360, 72, 240, 144).selectDownloadStream { it })
        assertEquals(72, listOf(360, 72, 240).selectDownloadStream { it })
    }

    @Test fun ignoresMissingAndInvalidHeights() {
        assertEquals(144, listOf(0, -1, 144).selectDownloadStream { it })
        assertEquals(240, listOf(0, -1, 360, 240).selectDownloadStream { it })
        assertNull(listOf(0, -1, Int.MIN_VALUE).selectDownloadStream { it })
    }

    @Test fun anEmptySupportedStreamListHasNoSelection() {
        assertNull(emptyList<Int>().selectDownloadStream { it })
    }

    @Test fun equalPreferredResolutionsKeepTheProvidersOrder() {
        val first = Stream("first", 144)
        val second = Stream("second", 144)
        assertSame(first, listOf(first, second).selectDownloadStream { it.height })
    }

    @Test fun equalFallbackResolutionsKeepTheProvidersOrder() {
        val first = Stream("first", 240)
        val second = Stream("second", 240)
        assertSame(first, listOf(first, second).selectDownloadStream { it.height })
    }

    private data class Stream(val id: String, val height: Int)
}
