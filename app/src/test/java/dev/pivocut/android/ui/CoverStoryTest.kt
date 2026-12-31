package dev.pivocut.android.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class CoverStoryTest {
    @Test fun browsingUsesClipIdsAndWrapsInBothDirections() {
        val clips = listOf("manual-7", "clip-2", "clip-9").map { HookSuggestion(it, it, "", 500, 1500) }
        assertEquals("clip-2", adjacentClip(clips, "manual-7", 1)?.id)
        assertEquals("clip-9", adjacentClip(clips, "manual-7", -1)?.id)
        assertEquals("manual-7", adjacentClip(clips, "clip-9", 1)?.id)
        assertEquals(null, adjacentClip(clips, "removed", 1))
        assertEquals(null, adjacentClip(clips.take(1), "manual-7", 1))
    }

    @Test fun defaultsUseTheActualClipAndLeaveItsVideoCropAlone() {
        val clip = HookSuggestion("id", "A".repeat(37) + "😀 end", "", 80_000, 82_000, cropX = .23f)
        val cover = clip.defaultCover()
        assertEquals("A".repeat(37) + "😀", cover.headline)
        assertEquals(.23f, cover.framing)
        assertEquals(81_000L, clip.coverTimeMs())
        assertEquals(.23f, clip.copy(cover = cover.copy(framing = 1f)).cropX)
    }
}
