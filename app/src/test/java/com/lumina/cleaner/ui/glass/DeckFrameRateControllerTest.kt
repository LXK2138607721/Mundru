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

    @Test
    fun disablingRequestsReleasesImmediatelyCancelsPendingResetAndRestoresActiveReasons() = runBlocking {
        val votes = mutableListOf<Boolean>()
        val controller = DeckFrameRateController(this, votes::add)
        val tokenA = Any()
        val tokenB = Any()
        controller.acquireHighRefreshRate(tokenA)
        controller.setRequestsEnabled(false)
        assertEquals(listOf(true, false), votes)

        // 禁用期间继续 acquire 只记账，不向系统申请高刷
        controller.acquireHighRefreshRate(tokenB)
        assertEquals(listOf(true, false), votes)

        // 释放 tokenA 后仍有 tokenB；重新开启应立即恢复申请高刷
        controller.releaseHighRefreshRate(tokenA)
        controller.setRequestsEnabled(true)
        assertEquals(listOf(true, false, true), votes)

        // 延迟复位窗口内再次禁用，应立刻释放并取消旧复位任务，不重复回调 false
        controller.releaseHighRefreshRate(tokenB)
        controller.setRequestsEnabled(false)
        delay(160)
        assertEquals(listOf(true, false, true, false), votes)
        controller.close()
        controller.close()
        assertEquals(listOf(true, false, true, false), votes)
    }
}
