// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.companion

/**
 * Connects Autobahn's accessibility service again after an update of Autobahn left Android waiting for it.
 *
 * Android stops an app twice while it updates it. Its accessibility manager binds the service again in between, the second stop ends that
 * binding, and the manager waits for it until the service has been out of the list of those that are turned on. Autobahn can't do that: if
 * it disables its own service, Android takes the person's permission away for good. So this takes it off the list and puts it back.
 *
 * It never turns anything on: a service that isn't on the list stays off it, and one that isn't stuck is left alone, whatever the app says.
 * Only this one entry is touched, in the list as it is right before each writing. It writes at most once in the companion's life, which
 * an update of Autobahn ends.
 */
internal class ServiceRepair(private val android: Android) {
    interface Android {
        /** `enabled_accessibility_services`, as stored. */
        fun enabled(): String?
        fun enable(services: List<String>)

        /** `dumpsys accessibility`, or null. */
        fun state(): String?
        fun sleep(ms: Long)
    }

    enum class Outcome { CONNECTED, NOT_ON, NOT_STUCK, TRIED, FAILED }

    private var tried = false

    /** [service] as `package/class`. It takes up to [WAITS] times [LOOK_MS], twice. */
    @Synchronized
    fun run(service: String): Outcome {
        val wanted = name(service) ?: return Outcome.NOT_ON
        fun entries() = split(android.enabled())
        if (entries().none { name(it) == wanted }) return Outcome.NOT_ON
        if (!waits(wanted)) return Outcome.NOT_STUCK
        if (tried) return Outcome.TRIED
        // Asking Android took a moment, in which the person may have turned it off.
        val before = entries()
        val mine = before.firstOrNull { name(it) == wanted } ?: return Outcome.NOT_ON
        tried = true
        try {
            android.enable(before.filter { name(it) != wanted })
            until { !waits(wanted) }
        } finally {
            val now = entries().filter { name(it) != wanted }
            // Where it stood, if nothing else changed.
            val at = before.indexOf(mine).takeIf { now == before - mine } ?: now.size
            android.enable(now.take(at) + mine + now.drop(at))
        }
        return if (until { bound(wanted) }) Outcome.CONNECTED else Outcome.FAILED
    }

    private fun until(done: () -> Boolean): Boolean {
        repeat(WAITS) {
            if (done()) return true
            android.sleep(LOOK_MS)
        }
        return done()
    }

    private fun waits(service: String) = line("Binding services:", service)
    private fun bound(service: String) = line("Bound services:", service)

    private fun line(start: String, service: String): Boolean = android.state().orEmpty().lineSequence()
        .any { l -> l.trimStart().startsWith(start) && NAMES.findAll(l).any { name(it.value) == service } }

    companion object {
        const val LOOK_MS = 250L
        const val WAITS = 16
        private val NAMES = Regex("[A-Za-z0-9_.]+/[A-Za-z0-9_.$]+")

        private fun split(list: String?): List<String> = list.orEmpty().split(':').filter { it.isNotBlank() && it != "null" }

        /** Both ways Android writes a component are one: `a.b/.C` and `a.b/a.b.C`. */
        fun name(service: String): String? {
            val pkg = service.substringBefore('/', "").takeIf { it.isNotEmpty() } ?: return null
            val cls = service.substringAfter('/').takeIf { it.isNotEmpty() } ?: return null
            return "$pkg/${if (cls.startsWith(".")) pkg + cls else cls}"
        }
    }
}
