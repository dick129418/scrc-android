package com.scrc.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenUnlockTest {
    @Test
    fun pinUnlockWakesSwipesAndTypesOnce() {
        val calls = mutableListOf<String>()
        var windows = 0
        var awake = false
        ScreenUnlock.unlock("1234", exec = { cmd ->
            calls += cmd
            when {
                cmd == "dumpsys window" -> {
                    windows += 1
                    if (windows < 4) "isKeyguardShowing=true" else "isKeyguardShowing=false"
                }
                cmd == "dumpsys power" -> if (awake) "mWakefulness=Awake" else "mWakefulness=Asleep"
                cmd == "dumpsys trust" -> "deviceLocked=1"
                cmd.contains("keyevent 224") -> {
                    awake = true
                    ""
                }
                cmd == "wm size" -> "Physical size: 1880x3008"
                else -> ""
            }
        }, pause = {})
        assertEquals(
            listOf(
                "dumpsys window",
                "dumpsys power",
                "input keyevent 224",
                "dumpsys power",
                "dumpsys window",
                "wm size",
                "input swipe 940 2586 940 842 280",
                "dumpsys window",
                "input keyevent 8; sleep 0.08; input keyevent 9; sleep 0.08; input keyevent 10; sleep 0.08; input keyevent 11",
                "dumpsys window",
            ),
            calls,
        )
    }

    @Test
    fun enterIsSentWhenStillLocked() {
        val calls = mutableListOf<String>()
        ScreenUnlock.unlock("Ab9", exec = { cmd ->
            calls += cmd
            when (cmd) {
                "dumpsys window" -> "isKeyguardShowing=true"
                "dumpsys power" -> "mWakefulness=Awake"
                "wm size" -> "Physical size: 1080x1920"
                else -> ""
            }
        }, pause = {})
        assertTrue(calls.contains("input text Ab9"))
        assertEquals("input keyevent 66", calls.last())
    }

    @Test
    fun swipeThatDismissesLockDoesNotType() {
        val calls = mutableListOf<String>()
        var windows = 0
        ScreenUnlock.unlock("1234", exec = { cmd ->
            calls += cmd
            when (cmd) {
                "dumpsys window" -> {
                    windows += 1
                    if (windows >= 3) "isKeyguardShowing=false" else "isKeyguardShowing=true"
                }
                "dumpsys power" -> "mWakefulness=Awake"
                "wm size" -> "Physical size: 1080x2400"
                else -> ""
            }
        }, pause = {})
        assertFalse(calls.any { it.startsWith("input keyevent 8") || it.startsWith("input text") })
    }

    @Test
    fun alreadyUnlockedDoesNotType() {
        val calls = mutableListOf<String>()
        ScreenUnlock.unlock("1234", exec = { cmd ->
            calls += cmd
            "isKeyguardShowing=false"
        }, pause = {})
        assertEquals(listOf("dumpsys window"), calls)
    }

    @Test
    fun parsers() {
        assertTrue(ScreenUnlock.keyguardLocked("isKeyguardShowing=true") == true)
        assertTrue(ScreenUnlock.keyguardLocked("isKeyguardShowing=false\nmDreamingLockscreen=true") == false)
        assertTrue(ScreenUnlock.screenAsleep("mWakefulness=Awake\nmWakefulness=Asleep") == false)
        assertFalse(ScreenUnlock.screenAsleep(""))
        assertEquals(720 to 1280, ScreenUnlock.parseWmSize("Physical size: 1080x2400\nOverride size: 720x1280"))
        assertEquals("input text 'a'\\''b'", ScreenUnlock.inputCommand("a'b"))
    }
}
