package eu.kanade.tachiyomi.ui.base.delegate

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import dev.zacsweers.metro.Inject
import eu.kanade.domain.base.BasePreferences
import eu.kanade.tachiyomi.core.security.SecurityPreferences
import eu.kanade.tachiyomi.data.vault.AppPassword
import eu.kanade.tachiyomi.ui.main.MainActivity
import eu.kanade.tachiyomi.ui.security.UnlockActivity
import eu.kanade.tachiyomi.util.system.AuthenticatorUtil
import eu.kanade.tachiyomi.util.system.AuthenticatorUtil.isAuthenticationSupported
import eu.kanade.tachiyomi.util.system.powerManager
import eu.kanade.tachiyomi.util.view.setSecureScreen
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import mihon.app.di.appGraph
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

interface SecureActivityDelegate {
    fun registerSecureActivity(activity: AppCompatActivity)

    companion object {
        // AM (LOCK_FOLLOWS_USE) -->
        private val lock = AppLock { SystemClock.elapsedRealtime() }

        /**
         * Playback is running, or will be once the load in flight finishes.
         * Reported by [eu.kanade.tachiyomi.ui.player.PlayerBackgroundPlaybackService],
         * which owns the session whichever screen started it.
         */
        @Volatile
        var isPlaybackActive = false
            private set

        /** Playing where the user can be taken to be there: with the phone's screen on. */
        val isPlaybackInUse: Boolean
            get() = isPlaybackActive && Injekt.get<Context>().powerManager.isInteractive

        // AM (QUEUE_STAYS_OPEN): the lock as last decided, for the UI to follow.
        private val _isLocked = MutableStateFlow(lock.isLocked)
        val isLocked = _isLocked.asStateFlow()

        /** Whether an activity has to authenticate. Always the case in a new process. */
        val requireUnlock: Boolean
            get() = isLocked.value

        private val preferences: SecurityPreferences
            get() = Injekt.get<Context>().appGraph.securityPreferences

        /**
         * The one place the lock is decided.
         *
         * The app is in use while any of it is on screen, picture-in-picture
         * included, and while it is playing with the phone's screen on. Turning the
         * phone off starts the timer whether or not it is playing, and so does
         * pausing: a paused session's notification can stay up for hours after the
         * user has gone.
         *
         * All of it is read here, under the lock, rather than carried in by the caller,
         * so that a pause and a trip to the background landing together cannot each
         * decide on the other's old value.
         */
        @Synchronized
        private fun update() {
            if (!preferences.useAuthenticator.get()) {
                // Unlocked, and not just left alone: a new process starts out locked, and
                // that would hold from the moment the setting is turned on by something
                // other than the user, as restoring a backup does, with no prompt for it.
                lock.unlock()
                _isLocked.value = false
                return
            }
            val onScreen = ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
            // On older APIs the prompt is an activity outside the app.
            if (onScreen || isPlaybackInUse || AuthenticatorUtil.isAuthenticating) {
                lock.onUse(preferences.lockAppAfter.get(), userReturned = onScreen)
            } else {
                lock.onIdle(screenOff = !Injekt.get<Context>().powerManager.isInteractive)
            }
            _isLocked.value = lock.isLocked
        }

        /**
         * The phone's screen went off. Recorded from the event itself, since the
         * screen can already be on again by the time this runs.
         */
        @Synchronized
        fun onScreenOff() {
            // AM (ONE_PROMPT_PER_VISIT)
            AuthenticatorUtil.forgetRecentAuthentication()
            if (preferences.useAuthenticator.get()) lock.onIdle(screenOff = true)
            update()
        }

        fun onScreenOn() = update()

        fun onApplicationStopped() {
            // AM (ONE_PROMPT_PER_VISIT)
            AuthenticatorUtil.forgetRecentAuthentication()
            update()
        }

        fun onApplicationStart() = update()

        fun onPlaybackActiveChanged(active: Boolean) {
            isPlaybackActive = active
            update()
        }

        /**
         * A play or skip pressed on the notification, the lock screen or a headset.
         *
         * Settled before it is carried out: playing is use, so without this,
         * pressing play on a session left paused would unlock the app for whoever
         * pressed it.
         */
        @Synchronized
        fun onPlaybackCommand() {
            if (preferences.useAuthenticator.get()) lock.settle(preferences.lockAppAfter.get())
            _isLocked.value = lock.isLocked
        }

        /** [unlockedWith] is set if it was the app password. */
        fun unlock(unlockedWith: AppPassword.Outcome.Right? = null) {
            synchronized(this) {
                lock.unlock()
                _isLocked.value = false
            }
            // AM (ENCRYPTED_DOWNLOADS): straight after the fingerprint or PIN, which is
            // what lets the phone give the key back.
            Injekt.get<Context>().appGraph.vault.resume(unlockedWith)
            // AM (QUEUE_STAYS_OPEN)
            _unlockRequest.getAndUpdate { null }?.invoke()
        }
        // <-- AM (LOCK_FOLLOWS_USE)

        // AM (QUEUE_STAYS_OPEN) -->
        private var heldAccess: Pair<SecurityPreferences, QueueAccess>? = null

        // AM (DUMMY_PASSWORD): by the settings of the one that is open, which can change.
        internal val queueAccess: QueueAccess
            get() = synchronized(this) {
                val current = preferences
                val held = heldAccess?.takeIf { it.first === current }
                    ?: (current to QueueAccess(current)).also { heldAccess = it }
                held.second
            }

        /** The queue is live behind the lock, and 18+ entries are hidden in it. */
        val hidesAdultFlow: Flow<Boolean>
            get() = combine(
                isLocked,
                preferences.useAuthenticator.changes(),
                preferences.keepQueueOpen.changes(),
                preferences.lockAdultQueue.changes(),
            ) { locked, enabled, queueLive, lockAdult -> locked && enabled && queueLive && lockAdult }
                .distinctUntilChanged()

        /** [hidesAdultFlow] as it is now, and only where there is a screen to hide it from. */
        val hidesAdultOnScreen: Boolean
            get() = isLocked.value &&
                preferences.useAuthenticator.get() &&
                preferences.keepQueueOpen.get() &&
                preferences.lockAdultQueue.get() &&
                ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) &&
                Injekt.get<Context>().powerManager.isInteractive

        private val _unlockRequest = MutableStateFlow<(() -> Unit)?>(null)

        /** What is waiting on the user unlocking the app, if anything. */
        internal val unlockRequest = _unlockRequest.asStateFlow()

        /** The player may stay up over a locked app, with nothing waiting on an unlock. */
        internal val isQueueOpen: Boolean
            get() = queueAccess.isOpen && unlockRequest.value == null

        /** Asks to unlock although the queue is live, and runs [then] if the user does. */
        fun requestUnlock(then: () -> Unit) {
            _unlockRequest.value = then
        }

        fun dropUnlockRequest() {
            _unlockRequest.value = null
        }
        // <-- AM (QUEUE_STAYS_OPEN)

        // AM (SECURE_LOCK_BACKGROUND_PLAYBACK) -->
        // PlayerActivity's own record of having handed its session to pip or to the
        // notification. Read back by its pip registration only; the lock used to be
        // held off by these and is not any more, since nothing but another
        // PlayerActivity ever cleared them.
        private var isPipActive = false
        private var isBackgroundServiceActive = false

        internal val isBackgroundPlaybackActive: Boolean
            get() = isPipActive || isBackgroundServiceActive

        fun setPipActive(active: Boolean) {
            isPipActive = active
        }

        fun setBackgroundServiceActive(active: Boolean) {
            isBackgroundServiceActive = active
        }
        // <-- AM (SECURE_LOCK_BACKGROUND_PLAYBACK)
    }
}

class SecureActivityDelegateImpl : SecureActivityDelegate, DefaultLifecycleObserver {

    private lateinit var activity: AppCompatActivity

    @Inject private lateinit var preferences: BasePreferences

    @Inject private lateinit var securityPreferences: SecurityPreferences

    override fun registerSecureActivity(activity: AppCompatActivity) {
        this.activity = activity
        Injekt.get<Context>().appGraph.inject(this)
        activity.lifecycle.addObserver(this)
    }

    override fun onCreate(owner: LifecycleOwner) {
        setSecureScreen()
        // AM (QUEUE_STAYS_OPEN) -->
        // Resuming has asked for whatever was closed by then - see onResume. This is
        // for what closes afterwards, so it acts on the closing and not on finding it
        // closed: that would be a second prompt over the first, which the system does
        // not merge while the first is still being created.
        if (activity is MainActivity) {
            activity.lifecycleScope.launch {
                activity.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                    var wasOpen = SecureActivityDelegate.isQueueOpen
                    combine(
                        SecureActivityDelegate.queueAccess.changes,
                        SecureActivityDelegate.unlockRequest,
                    ) { _, _ -> SecureActivityDelegate.isQueueOpen }
                        .collect { isOpen ->
                            val hasClosed = wasOpen && !isOpen
                            wasOpen = isOpen
                            if (hasClosed) setAppLock()
                        }
                }
            }
        }
        // <-- AM (QUEUE_STAYS_OPEN)
        // AM (NO_PROMPT_FROM_PIP): the resume of an expanding window can come before
        // it has stopped being picture-in-picture, and this always comes after.
        activity.addOnPictureInPictureModeChangedListener { info ->
            val isResumed = activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            if (!info.isInPictureInPictureMode && isResumed) setAppLock()
        }
    }

    override fun onResume(owner: LifecycleOwner) {
        setAppLock()
    }

    private fun setSecureScreen() {
        val secureScreenFlow = securityPreferences.secureScreen.changes()
        val incognitoModeFlow = preferences.incognitoMode.changes()
        combine(secureScreenFlow, incognitoModeFlow) { secureScreen, incognitoMode ->
            secureScreen == SecurityPreferences.SecureScreenMode.ALWAYS ||
                (secureScreen == SecurityPreferences.SecureScreenMode.INCOGNITO && incognitoMode)
        }
            .onEach(activity.window::setSecureScreen)
            .launchIn(activity.lifecycleScope)
    }

    private fun setAppLock() {
        if (!securityPreferences.useAuthenticator.get()) return
        // AM (APP_PASSWORD): which needs nothing of the phone.
        if (activity.appGraph.vault.usesAppPassword || activity.isAuthenticationSupported()) {
            if (!SecureActivityDelegate.requireUnlock) return
            // AM (NO_PROMPT_FROM_PIP): turning the phone on resumes a pinned window. A
            // prompt opened from there takes the window with it when it closes, and
            // the app is then opened, and locked, all over again. Expanding asks.
            if (activity.isInPictureInPictureMode) return
            // AM (QUEUE_STAYS_OPEN): the player is hosted by MainActivity alone.
            val hostsPlayer = activity is MainActivity
            if (hostsPlayer && SecureActivityDelegate.isQueueOpen) return
            // AM (LOCK_PROMPT_IS_NOT_LEAVING) -->
            // Opened by the app over itself, so not the user leaving. Without the flag
            // the system tells the activity underneath that they have, and acts on its
            // auto-enter registration too: a player still playing went into
            // picture-in-picture, in a task of its own, in front of the prompt.
            activity.startActivity(
                Intent(activity, UnlockActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NO_USER_ACTION)
                    .putExtra(UnlockActivity.EXTRA_HOSTS_PLAYER, hostsPlayer),
            )
            // <-- AM (LOCK_PROMPT_IS_NOT_LEAVING)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                activity.overrideActivityTransition(Activity.OVERRIDE_TRANSITION_OPEN, 0, 0)
            } else {
                @Suppress("DEPRECATION")
                activity.overridePendingTransition(0, 0)
            }
        } else {
            securityPreferences.useAuthenticator.set(false)
        }
    }
}
