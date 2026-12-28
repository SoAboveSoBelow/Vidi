// AM (LOCK_FOLLOWS_USE) -->
package eu.kanade.tachiyomi.ui.base.delegate

/**
 * Whether the app is locked, worked out from when it stopped being used.
 *
 * What counts as use is the caller's to say - see [SecureActivityDelegate]. This
 * only measures how long it has been over, on a clock ([now], in milliseconds)
 * that keeps running while the device sleeps and that changing the time of day
 * does not move.
 */
internal class AppLock(private val now: () -> Long) {

    /** Locked until the first unlock of the process. */
    var isLocked = true
        private set

    private var idleSince: Long? = null

    /** The phone's screen has been off at some point since [idleSince]. */
    private var screenWentOff = false

    fun unlock() {
        isLocked = false
        forgetIdle()
    }

    /** Nothing is locked, or timed, while the setting is off. */
    fun forgetIdle() {
        idleSince = null
        screenWentOff = false
    }

    fun onIdle(screenOff: Boolean) {
        if (isLocked) return
        if (idleSince == null) idleSince = now()
        if (screenOff) screenWentOff = true
    }

    /**
     * Use has started again: the user is back if [userReturned], otherwise
     * playback went on by itself.
     *
     * The difference only matters to [LOCK_ALWAYS]. mpv pauses at the end of a
     * file and for the load of the next, and that moment is not the user having
     * left. The phone's screen having been off is, and so is a play command from
     * outside the app, which settles the lock first - see [settle].
     */
    fun onUse(lockAfterMinutes: Int, userReturned: Boolean) {
        if (userReturned || screenWentOff || lockAfterMinutes != LOCK_ALWAYS) settle(lockAfterMinutes)
        forgetIdle()
    }

    /** Locks if the app has been out of use for as long as the setting allows. */
    fun settle(lockAfterMinutes: Int) {
        val since = idleSince ?: return
        val elapsed = when (lockAfterMinutes) {
            LOCK_NEVER -> false
            LOCK_ALWAYS -> true
            else -> now() - since >= lockAfterMinutes * 60_000L
        }
        if (elapsed) isLocked = true
    }

    companion object {
        const val LOCK_NEVER = -1
        const val LOCK_ALWAYS = 0
    }
}
// <-- AM (LOCK_FOLLOWS_USE)
