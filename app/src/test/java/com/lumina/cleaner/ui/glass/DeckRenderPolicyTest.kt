package com.lumina.cleaner.ui.glass

import com.lumina.cleaner.core.model.PhotoItem
import com.lumina.cleaner.domain.album.ColdStartDeckLoad
import com.lumina.cleaner.ui.deck.ColdStartLoadPolicy.DecodeState
import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock

class DeckRenderPolicyTest {

    @Test
    fun lowPowerShortCircuitsAllHeavyFeaturesAcrossAllTiersAndSdks() {
        for (tier in DevicePerformanceTier.entries) {
            for (sdk in listOf(28, 30, 31, 32, 33, 35)) {
                val p = resolveDeckRenderPolicy(lowPower = true, tier = tier, sdk = sdk)
                assertEquals(MotionStyle.SIMPLE, p.style)
                assertFalse(p.highRefresh)
                assertFalse(p.allowGlass)
                assertFalse(p.allowDepthBlur)
                assertFalse(p.allowAmbient)
                assertFalse(p.allowVortexShader)
                assertFalse(p.allowCurl)
                assertEquals(2, p.warmCardCount)
            }
        }
    }

    @Test
    fun normalModePreservesExistingTierAndApiRules() {
        val low28 = resolveDeckRenderPolicy(false, DevicePerformanceTier.LOW, 28)
        assertEquals(MotionStyle.NORMAL, low28.style)
        assertTrue(low28.highRefresh)
        assertTrue(low28.allowGlass)
        assertFalse(low28.allowDepthBlur)
        assertTrue(low28.allowAmbient)
        assertFalse(low28.allowVortexShader)
        assertTrue(low28.allowCurl)
        assertEquals(3, low28.warmCardCount)

        val low35 = resolveDeckRenderPolicy(false, DevicePerformanceTier.LOW, 35)
        assertTrue(low35.allowDepthBlur)
        assertFalse(low35.allowVortexShader)

        val mid33 = resolveDeckRenderPolicy(false, DevicePerformanceTier.MEDIUM, 33)
        assertTrue(mid33.allowDepthBlur)
        assertTrue(mid33.allowVortexShader)

        val high35 = resolveDeckRenderPolicy(false, DevicePerformanceTier.HIGH, 35)
        assertTrue(high35.highRefresh)
        assertTrue(high35.allowGlass)
        assertTrue(high35.allowDepthBlur)
        assertTrue(high35.allowAmbient)
        assertTrue(high35.allowVortexShader)
        assertTrue(high35.allowCurl)
        assertEquals(3, high35.warmCardCount)
    }

    @Test
    fun shrinkPlaceholdersDropsExtraWaitingCardsWithoutResettingFrontState() {
        val uri = mock(Uri::class.java)
        val batch = (1L..5L).map { id ->
            PhotoItem(id, uri, "p$id.jpg", 100L, 100L, 1024L, 1000, 1000, "Test")
        }
        val load = ColdStartDeckLoad(batch, usedCachedFastStart = true, warmCardCount = 3)
        assertEquals(setOf(1L, 2L, 3L), load.placeholderIds)
        assertEquals(DecodeState.PENDING, load.frontState)

        load.shrinkPlaceholdersTo(batch, maxWarmCount = 2)
        assertEquals(setOf(1L, 2L), load.placeholderIds)
        assertEquals(DecodeState.PENDING, load.frontState)

        load.recordResult(1L, succeeded = true)
        load.shrinkPlaceholdersTo(batch, maxWarmCount = 1)
        assertEquals(emptySet<Long>(), load.placeholderIds)
        assertEquals(DecodeState.READY, load.frontState)
    }
}
