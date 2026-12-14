package com.scrc.android

object ScreenUnlock {
    fun unlock(
        password: String,
        pause: (Long) -> Unit = { Thread.sleep(it) },
        exec: (String) -> String,
    ) {
        val secret = password.trim()
        if (secret.isEmpty() || secret.length > 64 || secret.any { it.code < 32 }) return
        if (locked(exec) != true) return
        if (screenAsleep(exec("dumpsys power"))) {
            exec("input keyevent 224")
            pause(600)
            if (screenAsleep(exec("dumpsys power"))) {
                exec("input keyevent 26")
                pause(600)
            }
        }
        if (locked(exec) != true) return
        val (width, height) = parseWmSize(exec("wm size"))
        val x = width / 2
        val y1 = (height * 0.86).toInt()
        val y2 = (height * 0.28).toInt()
        exec("input swipe $x $y1 $x $y2 280")
        pause(450)
        if (locked(exec) != true) return
        exec(inputCommand(secret))
        pause(550)
        if (locked(exec) == true) exec("input keyevent 66")
    }

    fun keyguardLocked(windowDump: String): Boolean? {
        if ("isKeyguardShowing=true" in windowDump) return true
        if ("isKeyguardShowing=false" in windowDump) return false
        for (key in listOf("mShowingLockscreen", "mDreamingLockscreen", "isStatusBarKeyguard")) {
            if ("$key=true" in windowDump) return true
            if ("$key=false" in windowDump) return false
        }
        return null
    }

    fun screenAsleep(powerDump: String): Boolean {
        if ("mWakefulness=Awake" in powerDump) return false
        return "mWakefulness=Asleep" in powerDump || "mWakefulness=Dozing" in powerDump
    }

    fun parseWmSize(text: String): Pair<Int, Int> {
        val override = Regex("""Override size:\s*(\d+)x(\d+)""").find(text)
        val physical = Regex("""Physical size:\s*(\d+)x(\d+)""").find(text)
        val found = override ?: physical ?: return 1080 to 1920
        return found.groupValues[1].toInt() to found.groupValues[2].toInt()
    }

    fun inputCommand(secret: String): String {
        if (secret.all { it.isDigit() }) {
            return secret.toCharArray().joinToString("; sleep 0.08; ") { ch ->
                "input keyevent ${7 + ch.digitToInt()}"
            }
        }
        if (secret.all { it.isLetterOrDigit() }) return "input text $secret"
        val encoded = buildString {
            for (ch in secret) {
                if (ch == ' ') append("%s") else append(ch)
            }
        }
        return "input text ${shellQuote(encoded)}"
    }

    private fun locked(exec: (String) -> String): Boolean? {
        val state = keyguardLocked(exec("dumpsys window"))
        if (state != null) return state
        val trust = exec("dumpsys trust")
        if (Regex("""deviceLocked=1\b""").containsMatchIn(trust)) return true
        return false
    }

    private fun shellQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"
}
