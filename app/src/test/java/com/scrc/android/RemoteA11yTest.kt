package com.scrc.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteA11yTest {
    @Test
    fun parseLabelsAndEnabled() {
        val dump = """
            installed services:{
              Service[com.example.scan/.ScanService]
              Service[com.google.android.marvin.talkback/com.google.android.marvin.talkback.TalkBackService]
            }
            Service[com.example.scan/.ScanService]
              nonLocalizedLabel=扫一扫
            Service[com.google.android.marvin.talkback/com.google.android.marvin.talkback.TalkBackService]
              nonLocalizedLabel=null
        """.trimIndent()
        val items = RemoteA11y.parse(dump, "com.example.scan/.ScanService")
        assertEquals(listOf("扫一扫", "TalkBackService"), items.map { it.label })
        assertTrue(items.first { it.label == "扫一扫" }.enabled)
        assertFalse(items.first { it.label == "TalkBackService" }.enabled)
    }

    @Test
    fun keepsEnabledServiceMissingFromDump() {
        val items = RemoteA11y.parse("", "com.foo/.Bar")
        assertEquals(1, items.size)
        assertEquals("Bar", items[0].label)
        assertTrue(items[0].enabled)
    }
}
