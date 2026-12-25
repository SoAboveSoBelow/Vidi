// AM (ONE_PROMPT_PER_VISIT) -->
package eu.kanade.tachiyomi.util.system

/**
 * That the user has just authenticated to change a setting, so the next change
 * need not ask again.
 *
 * Counted from the prompt, not from the last change it covered: a run of changes
 * cannot keep it alive. [now] is in milliseconds.
 */
internal class RecentAuthentication(private val now: () -> Long) {

    private var authenticatedAt: Long? = null

    val isValid: Boolean
        get() = authenticatedAt?.let { now() - it < VALID_FOR_MS } == true

    fun record() {
        authenticatedAt = now()
    }

    fun forget() {
        authenticatedAt = null
    }

    private companion object {
        const val VALID_FOR_MS = 60_000L
    }
}
// <-- AM (ONE_PROMPT_PER_VISIT)
