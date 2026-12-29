package eu.kanade.tachiyomi.core.security

import dev.icerock.moko.resources.StringResource
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.preference.getEnum
import tachiyomi.i18n.MR

@Inject
@SingleIn(AppScope::class)
class SecurityPreferences(
    preferenceStore: PreferenceStore,
) {

    val useAuthenticator: Preference<Boolean> = preferenceStore.getBoolean("use_biometric_lock", false)

    val lockAppAfter: Preference<Int> = preferenceStore.getInt("lock_app_after", 0)

    // AM (APP_PASSWORD) -->
    /**
     * With [useAuthenticator], what unlocks Vidi instead of the phone's own lock. Empty for
     * that. App state, as it is of no use on another phone - see AppPassword.
     */
    val appPasswordLock: Preference<String> =
        preferenceStore.getString(Preference.appStateKey("app_password_lock"), "")

    /** It is all digits, so they are all the keyboard has to have. */
    val appPasswordIsPin: Preference<Boolean> =
        preferenceStore.getBoolean(Preference.appStateKey("app_password_is_pin"), false)

    /** Wrong ones since the last right one, and when the last was: since which restart, and how long into it. */
    val appPasswordWrong: Preference<Int> = preferenceStore.getInt(Preference.appStateKey("app_password_wrong"), 0)
    val appPasswordWrongAt: Preference<Long> =
        preferenceStore.getLong(Preference.appStateKey("app_password_wrong_at"), 0)
    val appPasswordWrongBoot: Preference<Int> =
        preferenceStore.getInt(Preference.appStateKey("app_password_wrong_boot"), 0)
    // <-- AM (APP_PASSWORD)

    // AM (DUMMY_PASSWORD) -->
    /**
     * As [appPasswordLock], for the password that opens Vidi the other way: the dummy one,
     * or where that has opened it, the real one. See Decoy.
     */
    val appPasswordOther: Preference<String> =
        preferenceStore.getString(Preference.appStateKey("app_password_other"), "")
    val appPasswordOtherIsPin: Preference<Boolean> =
        preferenceStore.getBoolean(Preference.appStateKey("app_password_other_is_pin"), false)

    /** A dummy password chosen there. It opens the same again, so nothing tells it from any other. */
    val appPasswordSame: Preference<String> =
        preferenceStore.getString(Preference.appStateKey("app_password_same"), "")
    val appPasswordSameIsPin: Preference<Boolean> =
        preferenceStore.getBoolean(Preference.appStateKey("app_password_same_is_pin"), false)
    // <-- AM (DUMMY_PASSWORD)

    // AM (QUEUE_STAYS_OPEN) -->
    /** While locked, the player and its queue can be used; leaving them asks to unlock. */
    val keepQueueOpen: Preference<Boolean> = preferenceStore.getBoolean("lock_keep_queue_open", false)

    /** [keepQueueOpen] does not apply to a queue with anything 18+ in it (see IsAdultContent). */
    val lockAdultQueue: Preference<Boolean> = preferenceStore.getBoolean("lock_adult_queue", true)
    // <-- AM (QUEUE_STAYS_OPEN)

    // AM (ENCRYPTED_DOWNLOADS) -->
    /** New downloads are encrypted. Says nothing about ones already made. */
    val encryptDownloads: Preference<Boolean> = preferenceStore.getBoolean("encrypt_downloads", false)

    /**
     * Which names of new encrypted downloads say nothing, as [HiddenName]s. Only ever of
     * encrypted ones, which have their real names inside.
     */
    val hideDownloadNames: Preference<Set<String>> =
        preferenceStore.getStringSet("hide_download_names_of", emptySet())

    enum class HiddenName {
        /** The folder of a source. */
        SOURCE,

        /** The folder of an entry, in that. */
        ENTRY,

        /** The file of an episode, in that. */
        EPISODE,
    }

    /**
     * The key to encrypted downloads, itself encrypted with the user's password.
     * Empty until one is chosen. App state, so not in a backup: an old one would open what
     * was downloaded after it, whatever the password had been changed to since.
     */
    val vaultLock: Preference<String> =
        preferenceStore.getString(Preference.appStateKey("vault_password_lock"), "")

    init {
        // Where it was before, which a backup of private settings had in it.
        val former = preferenceStore.getString(Preference.privateKey("vault_password_lock"), "")
        if (former.isSet()) {
            if (!vaultLock.isSet()) vaultLock.set(former.get())
            former.delete()
        }
    }

    /**
     * The same key as this phone keeps it, for its own unlock to open - see DeviceSeal.
     * App state, so not in a backup: no other phone could open it.
     */
    val vaultOnDevice: Preference<String> =
        preferenceStore.getString(Preference.appStateKey("vault_master_on_device"), "")

    /** When that stops opening, or 0. The key store holds to it; this is for renewing it. */
    val vaultKeptUntil: Preference<Long> = preferenceStore.getLong(Preference.appStateKey("vault_kept_until"), 0)

    /** The phone's count of restarts when Vidi last opened the vault. */
    val vaultKeptBoot: Preference<Int> = preferenceStore.getInt(Preference.appStateKey("vault_kept_boot"), 0)

    /** What the password is forgotten on this phone for, besides being told to, as [ForgetVaultOn]s. */
    val forgetVaultOn: Preference<Set<String>> = preferenceStore.getStringSet("forget_vault_on", emptySet())

    enum class ForgetVaultOn {
        /** Vidi not having been unlocked for [forgetVaultUnusedDays]. */
        UNUSED,
        RESTART,
        NEW_FINGERPRINT,

        /** [forgetVaultWrongTries] wrong app passwords in a row. */
        WRONG_APP_PASSWORDS,
    }

    val forgetVaultWrongTries: Preference<Int> = preferenceStore.getInt("forget_vault_wrong_tries", 10)

    val forgetVaultUnusedDays: Preference<Int> = preferenceStore.getInt("forget_vault_unused_days", 30)

    fun forgetsVaultOn(event: ForgetVaultOn): Boolean = event.name in forgetVaultOn.get()

    /** The password, encrypted with that key: every new file is locked with it. */
    val vaultPassword: Preference<String> = preferenceStore.getString(Preference.appStateKey("vault_password"), "")

    // AM (ENCRYPTED_BACKUPS) -->
    /** New backups are locked with the password as well. */
    val encryptBackups: Preference<Boolean> = preferenceStore.getBoolean("encrypt_backups", false)

    /** What backups are made with - see VaultBackups - and which passwords that was made from. */
    val vaultBackupKey: Preference<String> =
        preferenceStore.getString(Preference.appStateKey("vault_backup_key"), "")
    val vaultBackupHeader: Preference<String> =
        preferenceStore.getString(Preference.appStateKey("vault_backup_header"), "")
    val vaultBackupPasswords: Preference<String> =
        preferenceStore.getString(Preference.appStateKey("vault_backup_passwords"), "")
    val vaultBackupFor: Preference<String> =
        preferenceStore.getString(Preference.appStateKey("vault_backup_for"), "")
    // <-- AM (ENCRYPTED_BACKUPS)

    /** Other passwords to try on files that one does not open, encrypted in the same way. */
    val vaultOtherPasswords: Preference<Set<String>> =
        preferenceStore.getStringSet(Preference.appStateKey("vault_other_passwords"), emptySet())

    /**
     * A download the user has unlocked with another password is locked with theirs from then
     * on. Or while [encryptDownloads] is off, one they have unlocked with any is not locked.
     */
    val overwritePasswords: Preference<Boolean> = preferenceStore.getBoolean("overwrite_passwords", false)

    /** The password was changed, and every download there was then is to be locked with the new one. */
    val vaultIsPasswordNew: Preference<Boolean> =
        preferenceStore.getBoolean(Preference.appStateKey("vault_is_password_new"), false)

    /** Every download there is is to be decrypted. */
    val vaultIsUnencrypting: Preference<Boolean> =
        preferenceStore.getBoolean(Preference.appStateKey("vault_is_unencrypting"), false)

    /** Of [vaultOtherPasswords], those that were the user's own. Kept until no download needs them. */
    val vaultOldPasswords: Preference<Set<String>> =
        preferenceStore.getStringSet(Preference.appStateKey("vault_old_passwords"), emptySet())

    /** Every download there is is to be brought in line with the settings. */
    val vaultIsUpdatingLibrary: Preference<Boolean> =
        preferenceStore.getBoolean(Preference.appStateKey("vault_is_updating_library"), false)

    // AM (LOCAL_NAMES)
    /** The names of local files there are are to follow the settings as well. */
    val vaultUpdatesLocal: Preference<Boolean> =
        preferenceStore.getBoolean(Preference.appStateKey("vault_updates_local"), false)

    /** The download being replaced with an encrypted one, and where the old one is, until it is gone. */
    val vaultReplacing: Preference<String> =
        preferenceStore.getString(Preference.appStateKey("vault_replacing"), "")

    /** Downloads that are to be locked with the current password, by their position. */
    val vaultToUpdate: Preference<Set<String>> =
        preferenceStore.getStringSet(Preference.appStateKey("vault_to_update"), emptySet())

    /** Downloads that are to be decrypted, in the same way. Turning encryption on calls it off. */
    val vaultToDecrypt: Preference<Set<String>> =
        preferenceStore.getStringSet(Preference.appStateKey("vault_to_decrypt"), emptySet())

    // AM (ENCRYPT_ONE)
    /** Episodes whose file the user has asked to have encrypted or decrypted - see EncryptionChoices. */
    val vaultChosen: Preference<Set<String>> =
        preferenceStore.getStringSet(Preference.appStateKey("vault_chosen"), emptySet())

    /** Downloads that no password there is opens, by their position. So as not to try again. */
    val vaultUnopened: Preference<Set<String>> =
        preferenceStore.getStringSet(Preference.appStateKey("vault_unopened"), emptySet())

    /**
     * How many times there has been a reason to look for encrypted downloads Vidi has no
     * record of, or no key to, and how many of those have been seen to. Two counts, so that
     * a reason that comes up during a look is not taken for the one it began with. A new
     * install is one.
     */
    val encryptedDownloadsToFind: Preference<Int> =
        preferenceStore.getInt(Preference.appStateKey("encrypted_downloads_to_find"), 1)
    val encryptedDownloadsFound: Preference<Int> =
        preferenceStore.getInt(Preference.appStateKey("encrypted_downloads_found"), 0)

    /** The user has been asked for the password to those once, without going looking for it. */
    val hasAskedForDownloads: Preference<Boolean> =
        preferenceStore.getBoolean(Preference.appStateKey("has_asked_for_downloads"), false)

    // AM (ENCRYPTED_CACHE)
    /**
     * What is kept in the cache is encrypted, as far as that is carried through. It is to be
     * whenever [encryptDownloads] is on: see CacheEncryption, which alone sets this.
     */
    val isCacheEncrypted: Preference<Boolean> =
        preferenceStore.getBoolean(Preference.appStateKey("is_cache_encrypted"), false)

    /**
     * What is kept for the password there is, and goes when that is wiped. Not [vaultLock],
     * which goes last, nor what backups are made with, which VaultBackups sees to.
     */
    val ofPassword: List<Preference<*>>
        get() = listOf(
            vaultPassword, vaultOnDevice, vaultKeptUntil, vaultOtherPasswords, vaultOldPasswords,
            vaultIsPasswordNew, vaultIsUnencrypting, vaultIsUpdatingLibrary, vaultToUpdate, vaultToDecrypt,
            vaultUnopened, vaultChosen, vaultUpdatesLocal,
        )

    // AM (DUMMY_PASSWORD)
    /** Everything there is about encryption, which would say that there is any. */
    val ofEncryption: List<Preference<*>>
        get() = listOf(
            encryptDownloads, hideDownloadNames, vaultLock, vaultOnDevice, vaultKeptUntil, vaultKeptBoot,
            forgetVaultOn, forgetVaultWrongTries, forgetVaultUnusedDays, vaultPassword, encryptBackups,
            vaultBackupKey, vaultBackupHeader, vaultBackupPasswords, vaultBackupFor, vaultOtherPasswords,
            vaultOldPasswords, overwritePasswords, vaultIsPasswordNew, vaultIsUnencrypting, vaultToUpdate, vaultToDecrypt,
            vaultIsUpdatingLibrary, vaultReplacing, vaultUnopened, encryptedDownloadsToFind, encryptedDownloadsFound, hasAskedForDownloads,
            isCacheEncrypted, vaultChosen, vaultUpdatesLocal,
        )
    // <-- AM (ENCRYPTED_DOWNLOADS)

    val secureScreen: Preference<SecureScreenMode> = preferenceStore.getEnum(
        "secure_screen_v2",
        SecureScreenMode.INCOGNITO,
    )

    val hideNotificationContent: Preference<Boolean> = preferenceStore.getBoolean("hide_notification_content", false)

    // AM (ADULT_NOTIFICATIONS) -->
    /**
     * What [hideNotificationContent] hides while it is on. A separate key rather
     * than turning the switch into a list, so the switch keeps its meaning and its
     * stored value, and an install that never touches this hides everything as it
     * always did.
     */
    val hideNotificationContentScope: Preference<HideNotificationContentScope> = preferenceStore.getEnum(
        "hide_notification_content_scope",
        HideNotificationContentScope.ALL,
    )

    /**
     * The user's per-source answer to "is everything from this source 18+",
     * overriding the extension's own NSFW flag. Stored as `"<sourceId>:1"` or
     * `"<sourceId>:0"`; a source with no entry takes the extension's flag. One
     * preference rather than an adult set and a not-adult set, so a source can
     * never be in both.
     */
    val adultSourceOverrides: Preference<Set<String>> = preferenceStore.getStringSet(
        "adult_source_overrides",
        emptySet(),
    )
    // <-- AM (ADULT_NOTIFICATIONS)

    enum class SecureScreenMode(val titleRes: StringResource) {
        ALWAYS(MR.strings.lock_always),
        INCOGNITO(MR.strings.pref_incognito_mode),
        NEVER(MR.strings.lock_never),
    }

    // AM (ADULT_NOTIFICATIONS) -->
    enum class HideNotificationContentScope {
        /** Every notification's content, as the switch always did. */
        ALL,

        /** Only what names an entry resolved as 18+ (see IsAdultContent). */
        ADULT_ONLY,
    }

    /**
     * Whether a notification hides its content. The single statement of the
     * scope rule: off hides nothing, ALL hides everything, ADULT_ONLY hides what
     * [isAdult] says is 18+. [isAdult] runs only in that last case, so a caller
     * pays for resolving a verdict only when the answer depends on it.
     */
    inline fun hidesNotificationContent(isAdult: () -> Boolean): Boolean {
        if (!hideNotificationContent.get()) return false
        return when (hideNotificationContentScope.get()) {
            HideNotificationContentScope.ALL -> true
            HideNotificationContentScope.ADULT_ONLY -> isAdult()
        }
    }

    /**
     * Whether a source counts as 18+ as a whole: the user's override, else the
     * extension's own NSFW flag. Here rather than beside the entry resolver so
     * the extension notifier, which the extension manager constructs, can apply
     * the same rule without depending on it.
     */
    fun isAdultSource(sourceId: Long, extensionIsNsfw: Boolean): Boolean {
        return adultSourceOverrideMap()[sourceId] ?: extensionIsNsfw
    }

    /** [adultSourceOverrides] as source id to verdict. */
    fun adultSourceOverrideMap(): Map<Long, Boolean> {
        return adultSourceOverrides.get().mapNotNull { entry ->
            val id = entry.substringBefore(':').toLongOrNull() ?: return@mapNotNull null
            when (entry.substringAfter(':')) {
                "1" -> id to true
                "0" -> id to false
                else -> null
            }
        }.toMap()
    }

    /** Sets [sourceId]'s override, or clears it with null so the extension's flag applies. */
    fun setAdultSourceOverride(sourceId: Long, adult: Boolean?) {
        val kept = adultSourceOverrides.get().filterNot { it.substringBefore(':') == sourceId.toString() }
        adultSourceOverrides.set(
            if (adult == null) kept.toSet() else kept.toSet() + "$sourceId:${if (adult) 1 else 0}",
        )
    }
    // <-- AM (ADULT_NOTIFICATIONS)
}
