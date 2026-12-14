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
    fun parseBriefServiceList() {
        val brief = """
            2 services found:
              Service #0:
                com.example.scan/.ScanService
              Service #1:
                com.google.android.marvin.talkback/.TalkBackService
        """.trimIndent()
        val items = RemoteA11y.parse(brief, "com.example.scan/.ScanService")
        assertEquals(listOf("ScanService", "TalkBackService"), items.map { it.label }.sorted())
        assertTrue(items.first { it.label == "ScanService" }.enabled)
    }

    @Test
    fun listReadsBriefAndEnabledInOneShell() {
        val brief = """
            2 services found:
              Service #0:
                com.example.scan/.ScanService
              Service #1:
                com.google.android.marvin.talkback/.TalkBackService
        """.trimIndent()
        val raw = "com.example.scan/.ScanService\n##A11Y##\n$brief"
        val items = RemoteA11y.list { cmd ->
            check(cmd.contains("##A11Y##"))
            raw
        }
        assertEquals(listOf("ScanService", "TalkBackService"), items.map { it.label }.sorted())
        assertTrue(items.first { it.label == "ScanService" }.enabled)
    }

    @Test
    fun keepsEnabledServiceMissingFromDump() {
        val items = RemoteA11y.parse("", "com.foo/.Bar")
        assertEquals(1, items.size)
        assertEquals("Bar", items[0].label)
        assertTrue(items[0].enabled)
    }

    @Test
    fun withAppNamesPutsThirdPartyFirst() {
        val items = listOf(
            A11yService("TalkBackService", "com.google.android.marvin.talkback", "com.google.android.marvin.talkback/.TalkBackService", false),
            A11yService("SelectToSpeakService", "li.songe.gkd", "li.songe.gkd/com.google.android.accessibility.selecttospeak.SelectToSpeakService", false),
        )
        val apps = mapOf(
            "li.songe.gkd" to DeviceApp("GKD", "li.songe.gkd", system = false),
            "com.google.android.marvin.talkback" to DeviceApp("TalkBack", "com.google.android.marvin.talkback", system = true),
        )
        val named = RemoteA11y.withAppNames(items, apps)
        assertEquals("GKD · SelectToSpeakService", named[0].label)
        assertEquals("li.songe.gkd", named[0].detail)
        assertFalse(named[0].system)
        assertTrue(named[1].system)
        assertEquals("TalkBack · TalkBackService", named[1].label)
    }
}
