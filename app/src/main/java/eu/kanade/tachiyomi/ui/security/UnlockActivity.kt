package eu.kanade.tachiyomi.ui.security

import android.os.Bundle
import androidx.activity.addCallback
import androidx.biometric.BiometricPrompt
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import eu.kanade.presentation.more.AppPasswordScreen
import eu.kanade.tachiyomi.ui.base.activity.BaseActivity
import eu.kanade.tachiyomi.ui.base.delegate.SecureActivityDelegate
import eu.kanade.tachiyomi.util.system.AuthenticatorUtil
import eu.kanade.tachiyomi.util.system.AuthenticatorUtil.startAuthentication
import eu.kanade.tachiyomi.util.view.setComposeContent
import eu.kanade.tachiyomi.util.view.setSecureScreen
import logcat.LogPriority
import mihon.app.di.appGraph
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.system.logcat
import tachiyomi.i18n.MR

/**
 * Blank activity with a BiometricPrompt.
 */
class UnlockActivity : BaseActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // AM (APP_PASSWORD) -->
        if (appGraph.vault.usesAppPassword) {
            window.setSecureScreen(true)
            onBackPressedDispatcher.addCallback(this) { onDeclined() }
            setComposeContent {
                AppPasswordScreen(
                    vault = appGraph.vault,
                    appPassword = appGraph.appPassword,
                    isPin = appGraph.appPassword.isPin,
                    onUnlocked = {
                        // AM (DUMMY_PASSWORD)
                        appGraph.decoySwitch.relax()
                        SecureActivityDelegate.unlock(it)
                        finish()
                    },
                )
            }
            // AM (DUMMY_PASSWORD) -->
            lifecycle.addObserver(
                object : DefaultLifecycleObserver {
                    override fun onStart(owner: LifecycleOwner) = appGraph.decoySwitch.prepare()

                    override fun onStop(owner: LifecycleOwner) = appGraph.decoySwitch.relax()
                },
            )
            // <-- AM (DUMMY_PASSWORD)
            return
        }
        // <-- AM (APP_PASSWORD)
        startAuthentication(
            stringResource(MR.strings.unlock_app_title, stringResource(MR.strings.app_name)),
            confirmationRequired = false,
            // AM (ENCRYPTED_DOWNLOADS)
            opensKeys = appGraph.vault.hasPassword,
            callback = object : AuthenticatorUtil.AuthenticationCallback() {
                override fun onAuthenticationError(
                    activity: FragmentActivity?,
                    errorCode: Int,
                    errString: CharSequence,
                ) {
                    super.onAuthenticationError(activity, errorCode, errString)
                    logcat(LogPriority.ERROR) { errString.toString() }
                    onDeclined()
                }

                override fun onAuthenticationSucceeded(
                    activity: FragmentActivity?,
                    result: BiometricPrompt.AuthenticationResult,
                ) {
                    super.onAuthenticationSucceeded(activity, result)
                    SecureActivityDelegate.unlock()
                    finish()
                }
            },
        )
    }

    // AM (QUEUE_STAYS_OPEN) -->
    private fun onDeclined() {
        // Declined on the way out of the queue: back to the player, on
        // what it was playing.
        SecureActivityDelegate.dropUnlockRequest()
        if (intent.getBooleanExtra(EXTRA_HOSTS_PLAYER, false) &&
            SecureActivityDelegate.queueAccess.returnToPlayer()
        ) {
            finish()
        } else {
            finishAffinity()
        }
    }
    // <-- AM (QUEUE_STAYS_OPEN)

    // AM (LOCK_PROMPT_IS_NOT_LEAVING) -->
    // A prompt torn down with its window, as reopening from the notification does,
    // is not certain to report an outcome, and the app counts as in use until one is.
    override fun onDestroy() {
        if (!isChangingConfigurations) AuthenticatorUtil.isAuthenticating = false
        super.onDestroy()
    }
    // <-- AM (LOCK_PROMPT_IS_NOT_LEAVING)

    companion object {
        // AM (QUEUE_STAYS_OPEN)
        const val EXTRA_HOSTS_PLAYER = "hosts_player"
    }
}
