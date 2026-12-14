package com.scrc.android

import org.junit.Assert.assertEquals
import org.junit.Test

class RemoteFilesTest {
    @Test
    fun parsePmPathKeepsApkPaths() {
        val raw = """
            package:/data/app/~~a/base.apk
            package:/data/app/~~a/split_config.apk
            Failure
        """.trimIndent()
        assertEquals(
            listOf("/data/app/~~a/base.apk", "/data/app/~~a/split_config.apk"),
            RemoteFiles.parsePmPath(raw),
        )
    }
}
