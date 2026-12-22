package com.lumina.cleaner.ui.deck

import android.net.Uri
import com.lumina.cleaner.ActiveScreen
import com.lumina.cleaner.core.model.PhotoItem
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock

class DeckCardCacheTest {
    private val photo = PhotoItem(
        id = 1L, uri = mock(Uri::class.java), displayName = "test.JPG",
        dateModified = 1L, dateTaken = 1L, size = 1024L,
        width = 1200, height = 1600, bucketName = null
    )

    @Test
    fun `only ordinary stills with known dimensions can skip the drawable`() {
        assertTrue(photo.canReuseDeckBitmap())
        assertTrue(photo.copy(displayName = "test.Jpeg").canReuseDeckBitmap())
        assertTrue(photo.copy(displayName = "test.png").canReuseDeckBitmap())
        assertFalse(photo.copy(width = 0).canReuseDeckBitmap())
        assertFalse(photo.copy(height = 0).canReuseDeckBitmap())
        assertFalse(photo.copy(isLivePhoto = true).canReuseDeckBitmap())
        assertFalse(photo.copy(isHdr = true).canReuseDeckBitmap())
        assertFalse(photo.copy(displayName = "test.gif").canReuseDeckBitmap())
        assertFalse(photo.copy(displayName = "test.webp").canReuseDeckBitmap())
    }

    @Test
    fun `cache hits respect the aspect repair threshold`() {
        assertFalse(photo.needsDeckAspectCorrection(0.75f))
        assertFalse(photo.needsDeckAspectCorrection(0.779f))
        assertTrue(photo.needsDeckAspectCorrection(0.781f))
        assertTrue(photo.needsDeckAspectCorrection(4f / 3f))
        assertTrue(photo.copy(width = 0).needsDeckAspectCorrection(0.75f))
    }

    @Test
    fun `both retained slots match the original blur whenever visible`() = runBlocking {
        val controller = DeckStageMotionController(this, null)
        val motion = controller.motionFor(1L)
        for (i in 0..100) {
            val progress = i / 100f
            motion.depthProgress.snapTo(progress)
            for (slot in 2..3) {
                if (slot == 3 && DeckDepthModel.interpolateFourthLayer(progress).alpha == 0f) continue
                val original = computeDeckRoleDepthBlurDp(
                    slot, slot + 1L, 1L, 0, false, motion, controller
                ) { 1f }
                assertEquals(original, retainedDeckBlurDp, 0f)
            }
        }
        controller.dispose()
    }

    @Test
    fun `lookahead follows advances removals at the same index and vortex pause`() = runBlocking {
        val session = mutableStateOf(DeckSessionState.startBatch((1L..4L).map { photo.copy(id = it) }))
        val vortex = mutableStateOf(false)
        val updates = deckLookaheadSessions({ session.value }, { vortex.value }).produceIn(this)
        suspend fun checkFront(expected: Long?) {
            Snapshot.sendApplyNotifications()
            val next = withTimeout(2_000) { updates.receive() }
            assertEquals(expected, next?.currentPhoto?.id)
        }
        try {
            checkFront(1L)
            session.value = session.value.keepCurrent()
            checkFront(2L)
            session.value = session.value.trashPhoto(session.value.currentPhoto!!)
            checkFront(3L)
            vortex.value = true
            checkFront(null)
            vortex.value = false
            checkFront(3L)
            session.value = session.value.returnToPrevious()
            checkFront(1L)
        } finally {
            updates.cancel()
        }
    }

    @Test
    fun `trashing the head keeps the lookahead worker and advances its target`() {
        val batch = DeckSessionState.startBatch((1L..7L).map { photo.copy(id = it) })
        val next = batch.trashPhoto(batch.currentPhoto!!)
        assertEquals(0, next.currentIndex)
        assertTrue(batch.canRunLookahead(false, ActiveScreen.MAIN))
        assertTrue(next.canRunLookahead(false, ActiveScreen.MAIN))
        fun target(session: DeckSessionState): Long {
            val index = unmountedLookaheadIndices(session.visibleDeck.size, session.currentIndex) { false }.single()
            return session.visibleDeck[index].id
        }
        assertEquals(5L, target(batch))
        assertEquals(6L, target(next))
    }

    @Test
    fun `lookahead stops outside an active deck`() {
        val batch = DeckSessionState.startBatch(listOf(photo))
        assertFalse(batch.canRunLookahead(true, ActiveScreen.MAIN))
        assertFalse(batch.canRunLookahead(false, ActiveScreen.SETTINGS))
        assertFalse(batch.canRunLookahead(false, ActiveScreen.RECYCLE_BIN))
        assertFalse(batch.keepCurrent().canRunLookahead(false, ActiveScreen.MAIN))
        assertFalse(batch.trashPhoto(photo).canRunLookahead(false, ActiveScreen.MAIN))
    }

    @Test
    fun `lookahead only probes unmounted photos in the current window`() {
        val probes = mutableListOf<Int>()
        assertEquals(listOf(6), unmountedLookaheadIndices(15, 2) { probes.add(it); false })
        assertEquals(listOf(6), probes)
        assertTrue(unmountedLookaheadIndices(15, 2) { true }.isEmpty())
        assertTrue(unmountedLookaheadIndices(15, 11) { error("All cards mounted") }.isEmpty())
    }
}
