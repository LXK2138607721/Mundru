package com.lumina.cleaner.ui.glass

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class DeckFrameRateControllerTest {
    @Test
    fun overlappingAndReentrantRequestsKeepTheVoteUntilFinalRelease() = runBlocking {
        val votes = mutableListOf<Boolean>()
        val controller = DeckFrameRateController(this, votes::add)
        val first = Any()
        val second = Any()
        controller.acquireHighRefreshRate(first)
        controller.acquireHighRefreshRate(first)
        controller.acquireHighRefreshRate(second)
        controller.releaseHighRefreshRate(first)
        controller.releaseHighRefreshRate(second)
        delay(150)
        assertEquals(listOf(true), votes)
        controller.releaseHighRefreshRate(first)
        controller.releaseHighRefreshRate(second)
        delay(150)
        assertEquals(listOf(true, false), votes)
    }

    @Test
    fun concurrentTokensAndRenewalUseOneVoteWithoutLeakingIt() = runBlocking {
        val votes = mutableListOf<Boolean>()
        val controller = DeckFrameRateController(this, votes::add)
        coroutineScope {
            repeat(40) {
                launch(Dispatchers.Default) {
                    val token = Any()
                    controller.acquireHighRefreshRate(token)
                    controller.releaseHighRefreshRate(token)
                }
            }
        }
        val renewed = Any()
        controller.acquireHighRefreshRate(renewed)
        delay(150)
        assertEquals(listOf(true), votes)
        controller.releaseHighRefreshRate(renewed)
        delay(150)
        assertEquals(listOf(true, false), votes)
    }

    @Test
    fun disposalReturnsTheViewToDefaultEvenWithActiveReasons() = runBlocking {
        val votes = mutableListOf<Boolean>()
        val controller = DeckFrameRateController(this, votes::add)
        val token = Any()
        controller.acquireHighRefreshRate(token)
        controller.close()
        controller.releaseHighRefreshRate(token)
        assertEquals(listOf(true, false), votes)
    }
}
