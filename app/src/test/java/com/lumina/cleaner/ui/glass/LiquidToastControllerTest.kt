package com.lumina.cleaner.ui.glass

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiquidToastControllerTest {

    @Test
    fun `inferTone classifies success, warning and neutral messages accurately`() {
        assertEquals(LiquidToastTone.SUCCESS, LiquidToastController.inferTone("已从设备删除 3 张照片"))
        assertEquals(LiquidToastTone.SUCCESS, LiquidToastController.inferTone("已清理失效条目"))
        assertEquals(LiquidToastTone.WARNING, LiquidToastController.inferTone("删除未完成，请重试。未确认删除的照片仍保留在回收站。"))
        assertEquals(LiquidToastTone.WARNING, LiquidToastController.inferTone("无法打开媒体管理权限设置"))
        assertEquals(LiquidToastTone.WARNING, LiquidToastController.inferTone("有 2 张未纳入本次删除，已保留"))
        assertEquals(LiquidToastTone.NEUTRAL, LiquidToastController.inferTone("已取消删除"))
    }

    @Test
    fun `show replaces active message with strictly increasing id and ignores blank input`() {
        val controller = LiquidToastController()
        controller.show("   ")
        assertNull(controller.current)

        controller.show("已取消删除")
        val first = controller.current
        assertNotNull(first)
        assertEquals("已取消删除", first!!.text)
        assertEquals(LiquidToastTone.NEUTRAL, first.tone)
        assertEquals(LiquidToastMessage.DEFAULT_DURATION_MS, first.durationMs)

        controller.show("删除未完成，请重试。未确认删除的照片仍保留在回收站。")
        val second = controller.current
        assertNotNull(second)
        assertTrue(second!!.id > first.id)
        assertEquals(LiquidToastTone.WARNING, second.tone)
        assertEquals(LiquidToastMessage.LONG_DURATION_MS, second.durationMs)
    }

    @Test
    fun `dismiss with stale expectedId never clears a newer toast`() {
        val controller = LiquidToastController()
        controller.show("旧消息")
        val oldId = controller.current!!.id

        controller.show("已从设备删除 2 张照片")
        val newId = controller.current!!.id

        controller.dismiss(expectedId = oldId)
        assertEquals(newId, controller.current?.id)

        controller.dismiss(expectedId = newId)
        assertNull(controller.current)
    }
}
