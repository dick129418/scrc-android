package com.scrc.android

data class A11yService(
    val label: String,
    val packageName: String,
    val serviceId: String,
    val enabled: Boolean,
    val system: Boolean = false,
    val detail: String = "",
)

object RemoteA11y {
    private val serviceRe = Regex("""Service\[([^]\s]+)]""")
    private val componentRe = Regex("""ComponentInfo\{([^}/]+/[^}]+)\}""")
    private val idRe = Regex("""[A-Za-z][\w.]*/\.?[A-Za-z$][\w.$]*""")
    private val labelRe = Regex("""nonLocalizedLabel=(?!null\b)(\S+)""")

    private val lineRe = Regex("""(?m)^\s*([A-Za-z][\w.]*/\.?[A-Za-z$][\w.$]*)\s*$""")

    fun list(shell: (String) -> String): List<A11yService> {
        val raw = shell(
            "settings get secure enabled_accessibility_services; echo '##A11Y##'; " +
                "cmd package query-services --brief -a android.accessibilityservice.AccessibilityService --user 0",
        )
        val enabled = raw.substringBefore("##A11Y##")
        val brief = raw.substringAfter("##A11Y##", "")
        val fromBrief = parse(brief, enabled)
        if (fromBrief.isNotEmpty()) return fromBrief
        return parse(shell("dumpsys accessibility"), enabled)
    }

    fun withAppNames(items: List<A11yService>, apps: Map<String, DeviceApp>): List<A11yService> =
        items.map { item ->
            val app = apps[item.packageName]
            val appName = app?.name?.trim().orEmpty()
            val system = app?.system ?: looksSystem(item.packageName)
            val serviceName = item.label
            val label = when {
                appName.isEmpty() -> serviceName
                serviceName.isEmpty() || serviceName.equals(appName, true) -> appName
                else -> "$appName · $serviceName"
            }
            item.copy(
                label = label,
                system = system,
                detail = item.packageName,
            )
        }.sortedWith(
            compareBy<A11yService> { it.system }
                .thenByDescending { it.enabled }
                .thenBy { it.label },
        )

    fun parse(dump: String, enabledRaw: String): List<A11yService> {
        val ids = linkedSetOf<String>()
        idRe.findAll(dump).forEach { addId(ids, it.value) }
        lineRe.findAll(dump).forEach { addId(ids, it.groupValues[1]) }
        serviceRe.findAll(dump).forEach { addId(ids, it.groupValues[1]) }
        componentRe.findAll(dump).forEach { addId(ids, it.groupValues[1]) }
        val enabled = parseEnabled(enabledRaw)
        enabled.forEach { addId(ids, it) }
        return ids.map { id ->
            A11yService(
                label = labelFor(dump, id),
                packageName = id.substringBefore('/'),
                serviceId = id,
                enabled = enabled.any { sameService(it, id) },
                system = looksSystem(id.substringBefore('/')),
                detail = id.substringBefore('/'),
            )
        }.sortedWith(
            compareBy<A11yService> { it.system }
                .thenByDescending { it.enabled }
                .thenBy { it.label },
        )
    }

    private fun looksSystem(pkg: String): Boolean {
        val p = pkg.lowercase()
        return p.startsWith("com.android.") ||
            p.startsWith("com.google.android.") ||
            p.startsWith("com.miui.") ||
            p.startsWith("com.xiaomi.") ||
            p.startsWith("android.") ||
            p.startsWith("miui.") ||
            p == "com.milink.service"
    }

    fun setEnabled(shell: (String) -> String, serviceId: String, enable: Boolean) {
        val ids = parseEnabled(shell("settings get secure enabled_accessibility_services")).toMutableSet()
        ids.removeAll { sameService(it, serviceId) }
        if (enable) ids.add(normalize(serviceId))
        write(shell, ids)
        val now = parseEnabled(shell("settings get secure enabled_accessibility_services"))
        val on = now.any { sameService(it, serviceId) }
        check(on == enable) { if (enable) "没有打开" else "没有关掉" }
        if (enable) keepAlive(shell, normalize(serviceId).substringBefore('/'))
    }

    internal fun parseEnabled(raw: String): Set<String> {
        val text = raw.trim()
        if (text.isEmpty() || text == "null") return emptySet()
        return text.split(':').mapNotNull { normalize(it).takeIf(::acceptable) }.toSet()
    }

    private fun write(shell: (String) -> String, ids: Set<String>) {
        val value = ids.joinToString(":")
        if (value.isEmpty()) {
            shell("settings delete secure enabled_accessibility_services")
        } else {
            shell("settings put secure enabled_accessibility_services ${shellQuote(value)}")
        }
        shell("settings put secure accessibility_enabled ${if (ids.isEmpty()) 0 else 1}")
    }

    private fun keepAlive(shell: (String) -> String, pkg: String) {
        if (pkg.isBlank()) return
        shell(
            "dumpsys deviceidle whitelist +$pkg; " +
                "cmd deviceidle whitelist +$pkg; " +
                "am set-inactive $pkg false; " +
                "cmd appops set $pkg RUN_ANY_IN_BACKGROUND allow; " +
                "cmd appops set $pkg RUN_IN_BACKGROUND allow; " +
                "cmd appops set $pkg START_FOREGROUND allow; true",
        )
    }

    private fun addId(ids: MutableSet<String>, raw: String) {
        val id = normalize(raw)
        if (acceptable(id)) ids.add(id)
    }

    private fun acceptable(id: String) = idRe.matches(id)

    private fun normalize(id: String): String {
        val trimmed = id.trim().removePrefix("{").removeSuffix("}")
        return idRe.find(trimmed)?.value ?: trimmed
    }

    private fun labelFor(dump: String, id: String): String {
        var from = 0
        while (from < dump.length) {
            val idx = dump.indexOf(id, from)
            if (idx < 0) break
            val next = dump.indexOf("Service[", idx + id.length)
            val end = if (next < 0) dump.length else next
            val found = labelRe.find(dump.substring(idx, end))
            if (found != null) return found.groupValues[1]
            from = idx + id.length
        }
        return id.substringAfter('/').substringAfterLast('.').ifBlank { id.substringBefore('/') }
    }

    private fun sameService(a: String, b: String): Boolean {
        if (a.equals(b, true)) return true
        val ap = a.substringBefore('/')
        val bp = b.substringBefore('/')
        if (!ap.equals(bp, true)) return false
        val ac = a.substringAfter('/').removePrefix("$ap.")
        val bc = b.substringAfter('/').removePrefix("$bp.")
        return ac.equals(bc, true)
    }
}
