// AM (APP_PASSWORD) -->
package eu.kanade.tachiyomi.data.vault

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import android.util.Base64
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.core.security.SecurityPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.security.SecureRandom
import tachiyomi.core.common.decoy.Decoy
import tachiyomi.core.common.preference.Preference

/**
 * A password that unlocks Vidi in place of the phone's own lock.
 *
 * Meant to be short enough to type at every visit, so it is not what anything outside this
 * phone is locked with. Guesses can only be made here: checking one takes a key that does
 * not leave the phone's key store, and there is a wait after a few.
 *
 * What a right one gives is a key, which the vault keeps its master key with. So the
 * downloads are behind it too, rather than behind a yes or no.
 */
@Inject
@SingleIn(AppScope::class)
class AppPassword(
    private val context: Context,
    private val device: DeviceSeal,
    private val preferences: SecurityPreferences,
) {

    sealed interface Outcome {
        /** [key] is null where it was the password downloads are encrypted with. */
        class Right internal constructor(
            internal val key: MasterKey?,
            // AM (DUMMY_PASSWORD)
            /** It is not this Vidi that it opens, but the other - see Decoy. */
            val isOther: Boolean = false,
        ) : Outcome

        /** [tries] is how many wrong ones there have been since the last right one. */
        class Wrong(val tries: Int) : Outcome

        /** Not looked at: it is too soon after the last. */
        data object TooSoon : Outcome
    }

    private val checking = Mutex()

    val isSet: Boolean get() = preferences.appPasswordLock.get().isNotEmpty()

    // AM (DUMMY_PASSWORD) -->
    private val isDecoy = Decoy.isActive(context)

    /** Whether digits are all it takes to type any that can be asked for. */
    val isPin: Boolean
        get() = listOf(
            preferences.appPasswordLock to preferences.appPasswordIsPin,
            preferences.appPasswordOther to preferences.appPasswordOtherIsPin,
            preferences.appPasswordSame to preferences.appPasswordSameIsPin,
        ).all { (lock, isPin) -> lock.get().isEmpty() || isPin.get() }
    // <-- AM (DUMMY_PASSWORD)

    /**
     * The new key, or null if the phone cannot keep one. Or if it is what opens the other
     * Vidi, which would never be opened again.
     */
    internal suspend fun set(password: String): MasterKey? = withContext(Dispatchers.Default) {
        checking.withLock {
            if (!isDecoy && open(preferences.appPasswordOther, password) != null) return@withLock null
            val key = lock(preferences.appPasswordLock, preferences.appPasswordIsPin, password)
            // Tries at the real one are counted on: this is no way to more of them.
            if (key != null && !isDecoy) forgetWrong()
            key
        }
    }

    private fun lock(lock: Preference<String>, isPin: Preference<Boolean>, password: String): MasterKey? {
        val salt = ByteArray(SALT_SIZE).also(SecureRandom()::nextBytes)
        val lockKey = keyFrom(password, salt) ?: return null
        val key = MasterKey.generate()
        val sealed = key.use { seal(lockKey, it) }
        lockKey.fill(0)
        lock.set(Base64.encodeToString(salt + sealed, Base64.NO_WRAP))
        isPin.set(password.all { it in '0'..'9' })
        return key
    }

    fun clear() {
        preferences.appPasswordLock.delete()
        preferences.appPasswordIsPin.delete()
        // AM (DUMMY_PASSWORD) -->
        preferences.appPasswordSame.delete()
        preferences.appPasswordSameIsPin.delete()
        // Not the way out of the decoy, which it does not offer to remove.
        if (isDecoy) return
        preferences.appPasswordOther.delete()
        preferences.appPasswordOtherIsPin.delete()
        // <-- AM (DUMMY_PASSWORD)
        forgetWrong()
    }

    // AM (DUMMY_PASSWORD) -->
    /**
     * Chooses the dummy password, or has none if [password] is empty. In the decoy that is
     * one that opens the decoy, so that it can be tried out there like anywhere.
     */
    internal suspend fun setDummy(password: String): Boolean = withContext(Dispatchers.Default) {
        checking.withLock {
            val (lock, isPin) = if (isDecoy) {
                preferences.appPasswordSame to preferences.appPasswordSameIsPin
            } else {
                preferences.appPasswordOther to preferences.appPasswordOtherIsPin
            }
            if (password.isEmpty()) {
                lock.delete()
                isPin.delete()
                true
            } else {
                lock(lock, isPin, password)?.wipe() != null
            }
        }
    }

    /** Whether [password] opens the other Vidi, as a try like any. */
    internal suspend fun checkOther(password: String): Outcome =
        attempt { openOther(password) }

    private fun openOther(password: String): Outcome.Right? =
        open(preferences.appPasswordOther, password)?.let { Outcome.Right(it, isOther = true) }
    // <-- AM (DUMMY_PASSWORD)

    /** [mayBeOther] is for unlocking, and not for confirming something in this Vidi. */
    internal suspend fun check(password: String, mayBeOther: Boolean = false): Outcome = attempt {
        // AM (DUMMY_PASSWORD): the way out first, whatever has been chosen in the decoy since.
        openOther(password).takeIf { mayBeOther && isDecoy }
            ?: (open(preferences.appPasswordLock, password) ?: open(preferences.appPasswordSame, password))
                ?.let { Outcome.Right(it) }
            ?: if (mayBeOther && !isDecoy) openOther(password) else null
    }

    /** One try, whatever it is that is tried with [open]: they are all counted together. */
    internal suspend fun attempt(open: () -> Outcome.Right?): Outcome = withContext(Dispatchers.Default) {
        checking.withLock {
            if (waitMillis() > 0) return@withLock Outcome.TooSoon
            // Counted before it is looked at, so that stopping Vidi at the right moment does
            // not make it free.
            val tries = preferences.appPasswordWrong.get() + 1
            preferences.appPasswordWrong.set(tries)
            preferences.appPasswordWrongAt.set(SystemClock.elapsedRealtime())
            preferences.appPasswordWrongBoot.set(bootCount())
            val right = open() ?: return@withLock Outcome.Wrong(tries)
            forgetWrong()
            right
        }
    }

    private fun open(from: Preference<String>, password: String): MasterKey? {
        val lock = Base64.decode(from.get(), Base64.NO_WRAP)
        if (lock.size <= SALT_SIZE) return null
        val lockKey = keyFrom(password, lock.copyOf(SALT_SIZE)) ?: return null
        return unseal(lockKey, lock.copyOfRange(SALT_SIZE, lock.size))?.let(::MasterKey).also { lockKey.fill(0) }
    }

    private fun keyFrom(password: String, salt: ByteArray): ByteArray? {
        val bytes = password.toByteArray()
        val derived = Scrypt().derive(bytes, salt, LOG_N)
        bytes.fill(0)
        return device.bind(derived).also { derived.fill(0) }
    }

    /** The user got in some other way that shows it is them. */
    internal fun forgetWrong() {
        preferences.appPasswordWrong.delete()
        preferences.appPasswordWrongAt.delete()
        preferences.appPasswordWrongBoot.delete()
    }

    /**
     * How long until the next can be tried. On a clock that changing the time does not
     * move, and that starts over with the phone: so does the wait.
     */
    fun waitMillis(): Long {
        val wait = when (preferences.appPasswordWrong.get()) {
            in 0..4 -> return 0
            in 5..9 -> 30_000L
            in 10..14 -> 60_000L
            else -> 300_000L
        }
        val now = SystemClock.elapsedRealtime()
        val since = if (preferences.appPasswordWrongBoot.get() == bootCount()) {
            now - preferences.appPasswordWrongAt.get()
        } else {
            now
        }
        return (wait - since).coerceIn(0, wait)
    }

    private fun bootCount(): Int =
        Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, 0)

    companion object {
        const val MIN_LENGTH = 4

        /** 16 MiB: a moment, at every unlock. */
        private const val LOG_N = 14
        private const val SALT_SIZE = 16
    }
}
// <-- AM (APP_PASSWORD)
