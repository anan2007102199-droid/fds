package app.fds.relay

import java.util.concurrent.Executors

/** One lease per WebSocket. A new connection can never revive this object. */
internal class LegacyRelaySession {
    @Volatile private var open = true
    @Volatile var task: DevTask? = null
    private val grants = HashSet<String>()
    private val queue = Executors.newSingleThreadExecutor { r ->
        Thread(r, "fds-relay").apply { isDaemon = true }
    }

    fun live() = open

    @Synchronized fun enqueue(action: () -> Unit) {
        if (open) queue.execute { if (live()) action() }
    }

    @Synchronized fun needsApproval(mode: RelayLogic.Ask, id: String): Boolean =
        !open || mode == RelayLogic.Ask.EACH ||
            (mode == RelayLogic.Ask.SESSION && id !in grants)

    /** For nonblocking publication only. Never hold this lock across approval or tool execution. */
    @Synchronized fun publish(action: () -> Unit): Boolean {
        if (!open) return false
        action()
        return true
    }

    fun remember(id: String, persist: () -> Unit) = publish {
        grants.add(id)
        persist()
    }

    @Synchronized fun revoke() {
        if (!open) return
        open = false
        task = null
        grants.clear()
        queue.shutdownNow()
    }

    companion object {
        // V2 tokens belong to the server. Forget them locally without silently changing protocols.
        fun replacement(old: String, generate: () -> String): String? {
            if (old.isBlank()) return "wss://"+RelayLogic.DEFAULT_HOST+"/phone/"+generate()
            val u = runCatching { java.net.URI(old) }.getOrNull() ?: return null
            if (u.scheme != "wss" || u.host.isNullOrEmpty() || u.rawUserInfo != null ||
                u.rawQuery != null || u.rawFragment != null || !u.rawPath.startsWith("/phone/")) return null
            return "wss://" + u.rawAuthority + "/phone/" + generate()
        }
    }
}
