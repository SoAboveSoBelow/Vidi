package eu.kanade.presentation.more.settings.screen

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.fragment.app.FragmentActivity
import eu.kanade.presentation.more.ForgetVaultOnDialog
import eu.kanade.presentation.more.InBackgroundOption
import eu.kanade.presentation.more.label
import eu.kanade.presentation.more.settings.Preference
import eu.kanade.tachiyomi.core.security.SecurityPreferences
import eu.kanade.tachiyomi.ui.base.delegate.SecureActivityDelegate
import eu.kanade.tachiyomi.util.system.AuthenticatorUtil.authenticate
import eu.kanade.tachiyomi.util.system.AuthenticatorUtil.isAuthenticationSupported
import kotlinx.coroutines.launch
import mihon.app.di.appGraph
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.i18n.MR
import tachiyomi.i18n.animiru.AMMR
import tachiyomi.presentation.core.i18n.pluralStringResource
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState

object SettingsSecurityScreen : SearchableSettings {

    @ReadOnlyComposable
    @Composable
    override fun getTitleRes() = MR.strings.pref_category_security

    @Composable
    override fun getPreferences(): List<Preference> {
        val context = LocalContext.current
        val securityPreferences = remember { context.appGraph.securityPreferences }
        // AM (SECURITY_SECTIONS)
        return listOf(
            getAppLockGroup(securityPreferences),
            getEncryptionGroup(securityPreferences),
            getNotificationGroup(securityPreferences),
            getScreenGroup(securityPreferences),
        )
    }

    @Composable
    private fun getAppLockGroup(
        securityPreferences: SecurityPreferences,
    ): Preference.PreferenceGroup {
        val context = LocalContext.current
        val authSupported = remember { context.isAuthenticationSupported() }
        val useAuthPref = securityPreferences.useAuthenticator
        val useAuth by useAuthPref.collectAsState()
        // AM (APP_PASSWORD)
        val appPasswordLock by securityPreferences.appPasswordLock.collectAsState()
        val vault = context.appGraph.vault
        val scope = rememberCoroutineScope()
        // AM (QUEUE_STAYS_OPEN)
        val keepQueueOpen by securityPreferences.keepQueueOpen.collectAsState()
        val lockAdultQueue by securityPreferences.lockAdultQueue.collectAsState()

        return Preference.PreferenceGroup(
            title = stringResource(AMMR.strings.am_pref_group_app_lock),
            preferenceItems = listOf(
                // AM (APP_PASSWORD) -->
                Preference.PreferenceItem.BasicListPreference(
                    value = when {
                        !useAuth -> LOCK_NONE
                        appPasswordLock.isNotEmpty() -> LOCK_PASSWORD
                        else -> LOCK_PHONE
                    },
                    entries = buildMap {
                        put(LOCK_NONE, stringResource(MR.strings.off))
                        if (authSupported) put(LOCK_PHONE, stringResource(AMMR.strings.am_lock_with_phone))
                        put(LOCK_PASSWORD, stringResource(AMMR.strings.am_lock_with_password))
                    },
                    title = stringResource(MR.strings.lock_with_biometrics),
                    onValueChanged = { value ->
                        val isAllowed = (context as FragmentActivity).authenticate(
                            title = context.stringResource(MR.strings.lock_with_biometrics),
                        )
                        // Nothing changes until there is a new password for it to change to.
                        val isChosen = isAllowed && (value != LOCK_PASSWORD || vault.awaitAppPassword())
                        if (isChosen) {
                            if (value != LOCK_PASSWORD) vault.clearAppPassword()
                            // AM (QUEUE_STAYS_OPEN): the lock turned on by someone who
                            // has just authenticated starts unlocked.
                            SecureActivityDelegate.unlock()
                            useAuthPref.set(value != LOCK_NONE)
                        }
                    },
                ),
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(AMMR.strings.am_app_password_change),
                    // AM (DUMMY_PASSWORD): which does not say whether there is one.
                    subtitle = stringResource(AMMR.strings.am_app_password_change_summary),
                    enabled = useAuth && appPasswordLock.isNotEmpty(),
                    onClick = { scope.launch { vault.awaitAppPasswords() } },
                ),
                // <-- AM (APP_PASSWORD)
                Preference.PreferenceItem.ListPreference(
                    preference = securityPreferences.lockAppAfter,
                    entries = LockAfterValues
                        .associateWith {
                            when (it) {
                                -1 -> stringResource(MR.strings.lock_never)
                                0 -> stringResource(MR.strings.lock_always)
                                else -> pluralStringResource(MR.plurals.lock_after_mins, count = it, it)
                            }
                        },
                    title = stringResource(MR.strings.lock_when_idle),
                    enabled = useAuth,
                    onValueChanged = {
                        (context as FragmentActivity).authenticate(
                            title = context.stringResource(MR.strings.lock_when_idle),
                        )
                    },
                ),
                // AM (QUEUE_STAYS_OPEN) -->
                // One choice over the two preferences, the second being an exception to the first.
                Preference.PreferenceItem.BasicListPreference(
                    value = when {
                        !keepQueueOpen -> KEEP_NOTHING
                        lockAdultQueue -> KEEP_UNLESS_ADULT
                        else -> KEEP_ANYTHING
                    },
                    entries = mapOf(
                        KEEP_NOTHING to stringResource(MR.strings.off),
                        KEEP_UNLESS_ADULT to stringResource(AMMR.strings.am_lock_keep_queue_open_unless_adult),
                        KEEP_ANYTHING to stringResource(AMMR.strings.am_lock_keep_queue_open_anything),
                    ),
                    title = stringResource(AMMR.strings.am_lock_keep_queue_open),
                    subtitleProvider = { value, entries ->
                        val chosen = entries[value]
                        when (value) {
                            KEEP_NOTHING -> chosen
                            KEEP_UNLESS_ADULT ->
                                "$chosen\n" + stringResource(AMMR.strings.am_lock_adult_queue_summary)
                            else -> "$chosen\n" + stringResource(AMMR.strings.am_lock_keep_queue_open_summary)
                        }
                    },
                    enabled = useAuth,
                    onValueChanged = { value ->
                        val isAllowed = (context as FragmentActivity).authenticate(
                            title = context.stringResource(AMMR.strings.am_lock_keep_queue_open),
                        )
                        if (isAllowed) {
                            // The exception first, so that the queue is never open without it.
                            if (value != KEEP_NOTHING) {
                                securityPreferences.lockAdultQueue.set(value == KEEP_UNLESS_ADULT)
                            }
                            securityPreferences.keepQueueOpen.set(value != KEEP_NOTHING)
                        }
                    },
                ),
                // <-- AM (QUEUE_STAYS_OPEN)
            ),
        )
    }

    // AM (ENCRYPTED_DOWNLOADS) -->
    @Composable
    private fun getEncryptionGroup(
        securityPreferences: SecurityPreferences,
    ): Preference.PreferenceGroup {
        val context = LocalContext.current
        val vault = context.appGraph.vault
        val finder = context.appGraph.encryptedDownloadFinder
        val changesLeft by finder.changesLeft.collectAsState()
        val lockedCount by finder.lockedCount.collectAsState()
        val scope = rememberCoroutineScope()
        val onDevice by securityPreferences.vaultOnDevice.collectAsState()
        val isOpen by vault.isOpen.collectAsState()
        val encryptsDownloads by securityPreferences.encryptDownloads.collectAsState()
        val hasPassword = securityPreferences.vaultLock.collectAsState().value.isNotEmpty()
        val forgetOn by securityPreferences.forgetVaultOn.collectAsState()
        val forgetUnusedDays by securityPreferences.forgetVaultUnusedDays.collectAsState()
        val forgetWrongTries by securityPreferences.forgetVaultWrongTries.collectAsState()
        var isChoosingForgetOn by rememberSaveable { mutableStateOf(false) }
        var isUpdatingLibrary by rememberSaveable { mutableStateOf(false) }
        var updatesInBackground by rememberSaveable { mutableStateOf(false) }

        if (isUpdatingLibrary) {
            AlertDialog(
                onDismissRequest = { isUpdatingLibrary = false },
                title = { Text(stringResource(AMMR.strings.am_vault_update_library)) },
                text = {
                    Column {
                        Text(stringResource(AMMR.strings.am_vault_update_library_confirm))
                        InBackgroundOption(updatesInBackground, onChange = { updatesInBackground = it })
                    }
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            isUpdatingLibrary = false
                            scope.launch { finder.updateLibrary(updatesInBackground) }
                        },
                    ) {
                        Text(stringResource(MR.strings.action_ok))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { isUpdatingLibrary = false }) {
                        Text(stringResource(MR.strings.action_cancel))
                    }
                },
            )
        }

        if (isChoosingForgetOn) {
            ForgetVaultOnDialog(
                offered = SecurityPreferences.ForgetVaultOn.entries.filter {
                    it != SecurityPreferences.ForgetVaultOn.WRONG_APP_PASSWORDS || vault.usesAppPassword
                },
                chosen = SecurityPreferences.ForgetVaultOn.entries.filter { it.name in forgetOn },
                unusedDays = forgetUnusedDays,
                wrongTries = forgetWrongTries,
                onDismissRequest = { isChoosingForgetOn = false },
                onConfirm = { chosen, days, tries ->
                    isChoosingForgetOn = false
                    scope.launch {
                        val event = SecurityPreferences.ForgetVaultOn.NEW_FINGERPRINT
                        if (event in chosen && !securityPreferences.forgetsVaultOn(event)) vault.noteFingerprints()
                        securityPreferences.forgetVaultUnusedDays.set(days)
                        securityPreferences.forgetVaultWrongTries.set(tries)
                        securityPreferences.forgetVaultOn.set(chosen.mapTo(HashSet()) { it.name })
                    }
                },
            )
        }

        val isOnPhone = onDevice.isNotEmpty() || isOpen

        return Preference.PreferenceGroup(
            title = stringResource(AMMR.strings.am_pref_group_encryption),
            preferenceItems = listOf(
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(AMMR.strings.am_vault_set_up_title),
                    subtitle = stringResource(
                        when {
                            !hasPassword -> AMMR.strings.am_vault_password_not_set
                            isOnPhone -> AMMR.strings.am_vault_password_set
                            else -> AMMR.strings.am_vault_password_wiped
                        },
                    ),
                    onClick = {
                        scope.launch { if (hasPassword) vault.awaitChange() else vault.awaitSetUp() }
                    },
                ),
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(AMMR.strings.am_vault_forget_after),
                    subtitle = SecurityPreferences.ForgetVaultOn.entries
                        .filter { it.name in forgetOn }
                        .map { it.label(forgetUnusedDays, forgetWrongTries) }
                        .joinToString()
                        .ifEmpty { stringResource(MR.strings.none) },
                    enabled = hasPassword,
                    onClick = { isChoosingForgetOn = true },
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = securityPreferences.encryptDownloads,
                    title = stringResource(AMMR.strings.am_encrypt_downloads),
                    subtitle = stringResource(AMMR.strings.am_encrypt_downloads_summary),
                    onValueChanged = { isOn -> !isOn || vault.awaitSetUp() },
                ),
                Preference.PreferenceItem.MultiSelectListPreference(
                    preference = securityPreferences.hideDownloadNames,
                    entries = SecurityPreferences.HiddenName.entries.associate {
                        it.name to when (it) {
                            SecurityPreferences.HiddenName.SOURCE ->
                                stringResource(AMMR.strings.am_hide_download_names_source)
                            SecurityPreferences.HiddenName.ENTRY ->
                                stringResource(AMMR.strings.am_hide_download_names_entry)
                            SecurityPreferences.HiddenName.EPISODE ->
                                stringResource(AMMR.strings.am_hide_download_names_episode)
                        }
                    },
                    title = stringResource(AMMR.strings.am_hide_download_names),
                    enabled = encryptsDownloads,
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = securityPreferences.overwritePasswords,
                    title = stringResource(AMMR.strings.am_overwrite_passwords),
                    subtitle = stringResource(AMMR.strings.am_overwrite_passwords_summary),
                ),
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(AMMR.strings.am_vault_update_library),
                    subtitle = if (changesLeft > 0) {
                        pluralStringResource(AMMR.plurals.am_vault_update_library_left, changesLeft, changesLeft)
                    } else {
                        stringResource(AMMR.strings.am_vault_update_library_summary)
                    },
                    enabled = hasPassword,
                    onClick = {
                        // Decrypting asks for the pass key, and says what it does there.
                        if (encryptsDownloads) {
                            isUpdatingLibrary = true
                        } else {
                            scope.launch { finder.updateLibrary(inBackground = false) }
                        }
                    },
                ),
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(AMMR.strings.am_vault_downloads_title),
                    subtitle = pluralStringResource(
                        AMMR.plurals.am_vault_downloads_locked,
                        count = lockedCount,
                        lockedCount,
                    ),
                    enabled = lockedCount > 0,
                    onClick = { scope.launch { finder.unlock() } },
                ),
            ),
        )
    }
    // <-- AM (ENCRYPTED_DOWNLOADS)

    @Composable
    private fun getNotificationGroup(
        securityPreferences: SecurityPreferences,
    ): Preference.PreferenceGroup {
        // AM (ADULT_NOTIFICATIONS)
        val hideNotificationContent by securityPreferences.hideNotificationContent.collectAsState()

        val hideContentScope by securityPreferences.hideNotificationContentScope.collectAsState()
        val scopeNames = SecurityPreferences.HideNotificationContentScope.entries.associate {
            it.name to when (it) {
                SecurityPreferences.HideNotificationContentScope.ALL ->
                    stringResource(AMMR.strings.am_hide_notification_content_scope_all)
                SecurityPreferences.HideNotificationContentScope.ADULT_ONLY ->
                    stringResource(AMMR.strings.am_hide_notification_content_scope_adult)
            }
        }

        return Preference.PreferenceGroup(
            title = stringResource(AMMR.strings.am_pref_group_notifications),
            preferenceItems = listOf(
                // AM (ADULT_NOTIFICATIONS): whether and of what, as one choice.
                Preference.PreferenceItem.BasicListPreference(
                    value = if (hideNotificationContent) hideContentScope.name else HIDE_NOTHING,
                    entries = mapOf(HIDE_NOTHING to stringResource(MR.strings.off)) + scopeNames,
                    title = stringResource(MR.strings.hide_notification_content),
                    onValueChanged = { value ->
                        SecurityPreferences.HideNotificationContentScope.entries
                            .firstOrNull { it.name == value }
                            ?.let(securityPreferences.hideNotificationContentScope::set)
                        securityPreferences.hideNotificationContent.set(value != HIDE_NOTHING)
                    },
                ),
            ),
        )
    }

    @Composable
    private fun getScreenGroup(
        securityPreferences: SecurityPreferences,
    ): Preference.PreferenceGroup {
        return Preference.PreferenceGroup(
            title = stringResource(AMMR.strings.am_pref_group_screen),
            preferenceItems = listOf(
                Preference.PreferenceItem.ListPreference(
                    preference = securityPreferences.secureScreen,
                    entries = SecurityPreferences.SecureScreenMode.entries
                        .associateWith { stringResource(it.titleRes) },
                    title = stringResource(MR.strings.secure_screen),
                ),
                Preference.PreferenceItem.InfoPreference(stringResource(MR.strings.secure_screen_summary)),
            ),
        )
    }
}

// AM (APP_PASSWORD): what unlocks Vidi.
private const val LOCK_NONE = "none"
private const val LOCK_PHONE = "phone"
private const val LOCK_PASSWORD = "password"

// AM (QUEUE_STAYS_OPEN): what stays usable while locked.
private const val KEEP_NOTHING = "nothing"
private const val KEEP_UNLESS_ADULT = "unless_adult"
private const val KEEP_ANYTHING = "anything"

// AM (ADULT_NOTIFICATIONS): beside the names of HideNotificationContentScope.
private const val HIDE_NOTHING = "NOTHING"

private val LockAfterValues = listOf(
    0, // Always
    1,
    2,
    5,
    10,
    -1, // Never
)
