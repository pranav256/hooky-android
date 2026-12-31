package dev.pivocut.android.source

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SourceImportRulesTest {
    @Test
    fun extensionUsesFilenameOrKnownVideoMimeType() {
        assertEquals("mkv", SourceImportRules.extension("clip.MKV", "application/octet-stream"))
        assertEquals("mov", SourceImportRules.extension("clip", "video/quicktime"))
    }

    @Test
    fun metadataAcceptsMaximumDurationAndPositiveVideoDimensions() {
        SourceImportRules.validateMetadata("mp4", SourceImporter.MAX_DURATION_MS, 1920, 1080, true)
    }

    @Test
    fun metadataAcceptsTwoHourVideoAndAllSupportedFormats() {
        SourceImportRules.validateMetadata("mp4", 2 * 60 * 60 * 1000L, 3840, 2160, true)
        listOf("mp4", "mov", "mkv", "webm", "m4v").forEach(SourceImportRules::validateExtension)
    }

    @Test
    fun metadataRejectsMissingVideoDimensionsAndInvalidDurations() {
        assertThrows(SourceImportException::class.java) {
            SourceImportRules.validateMetadata("mp4", 1_000, 0, 1080, true)
        }
        assertThrows(SourceImportException::class.java) {
            SourceImportRules.validateMetadata("mp4", SourceImporter.MAX_DURATION_MS + 1, 1920, 1080, true)
        }
        assertThrows(SourceImportException::class.java) {
            SourceImportRules.validateMetadata("mp4", 0, 1920, 1080, true)
        }
    }

    @Test
    fun metadataRejectsSourcesWithoutARealVideoTrack() {
        assertThrows(SourceImportException::class.java) {
            SourceImportRules.validateMetadata("mp4", 10_000, 1920, 1080, false)
        }
    }

    @Test
    fun mimeTypeIsProbedOrInferredFromSupportedExtension() {
        assertEquals("video/webm", SourceImportRules.mimeType("webm", null))
        assertEquals("video/mp4", SourceImportRules.mimeType("mp4", "video/mp4; codecs=avc1"))
    }

    @Test
    fun unsupportedExtensionsAreRejected() {
        assertThrows(SourceImportException::class.java) { SourceImportRules.validateExtension("avi") }
    }

    @Test
    fun persistentPermissionIsNotRetakenWhenAlreadyGranted() {
        var attempted = false
        retainReadPermission(alreadyPersisted = true) { attempted = true }
        assertFalse(attempted)
    }

    @Test
    fun missingPersistablePermissionIsReportedClearly() {
        val error = assertThrows(SourceImportException::class.java) {
            retainReadPermission(alreadyPersisted = false) { throw SecurityException("No grant") }
        }
        assertTrue(error.message!!.contains("persistent access"))
        assertTrue(error.cause is SecurityException)
    }

    @Test
    fun stalePersistablePermissionIsReportedClearly() {
        val error = assertThrows(SourceImportException::class.java) {
            retainReadPermission(alreadyPersisted = false) { throw IllegalArgumentException("No grant") }
        }
        assertTrue(error.message!!.contains("persistent access"))
        assertTrue(error.cause is IllegalArgumentException)
    }

    @Test
    fun titleRemovesSupportedExtensionWithoutChangingCaseOfTheName() {
        assertEquals("My clip", SourceImportRules.title("My clip.Mp4", "mp4"))
    }
}
