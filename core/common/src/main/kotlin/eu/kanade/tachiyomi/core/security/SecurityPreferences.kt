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

    /**
     * For app lock. Will be set when there is a pending timed lock.
     * Otherwise this pref should be deleted.
     */
    val lastAppClosed: Preference<Long> = preferenceStore.getLong(
        Preference.appStateKey("last_app_closed"),
        0,
    )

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
