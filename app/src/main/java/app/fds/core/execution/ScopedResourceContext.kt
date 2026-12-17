package app.fds.core.execution

/**
 * Worker-local resource check for the experimental proof path.
 * This is not a process sandbox. No implicit propagation to another thread.
 */
internal object ScopedResourceContext {
    private class State(val screenAllowed: ((String) -> Boolean)?)
    private val current = ThreadLocal<State>()
    fun active(): Boolean = current.get() != null
    fun allowsScreen(packageName: String): Boolean {
        val state = current.get() ?: return false
        if (packageName.isBlank()) return false
        return try { state.screenAllowed?.invoke(packageName) == true } catch (_: Exception) { false }
    }
    fun <T> withScope(screenAllowed: ((String) -> Boolean)?, block: () -> T): T {
        check(current.get() == null) { "nested scope requires explicit delegation" }
        current.set(State(screenAllowed))
        return try { block() } finally { current.remove() }
    }
}
