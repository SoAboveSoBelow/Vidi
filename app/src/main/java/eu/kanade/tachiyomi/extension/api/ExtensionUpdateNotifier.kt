package eu.kanade.tachiyomi.extension.api

import android.app.NotificationManager
import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.core.content.getSystemService
import androidx.core.os.bundleOf
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.core.security.SecurityPreferences
import eu.kanade.tachiyomi.data.notification.NotificationReceiver
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.extension.model.Extension
import eu.kanade.tachiyomi.util.system.cancelNotification
import eu.kanade.tachiyomi.util.system.notify
import tachiyomi.core.common.i18n.pluralStringResource
import tachiyomi.i18n.MR
import tachiyomi.i18n.animiru.AMMR

@Inject
@SingleIn(AppScope::class)
class ExtensionUpdateNotifier(
    private val context: Context,
    private val securityPreferences: SecurityPreferences,
) {
    // AM (ADULT_NOTIFICATIONS) -->
    // Takes the extensions rather than their names, so 18+ only can leave out
    // the ones that are 18+ by the same source rule the entry resolver uses -
    // see SecurityPreferences.isAdultSource.
    fun promptUpdates(extensions: List<Extension.Installed>) {
        notifyUpdates(
            names = extensions.map { it.name },
            nsfw = extensions.map { it.isNsfw },
            sourceIds = extensions.map { ext -> ext.sources.map { it.id } },
            silent = false,
        )
    }

    /**
     * Renders the update notification again, if it is still in the shade, from
     * what it stored: the setting or a source's 18+ mark may have changed since.
     */
    fun refreshActiveNotification() {
        val posted = context.getSystemService<NotificationManager>()?.activeNotifications
            ?.firstOrNull { it.id == Notifications.ID_UPDATES_TO_EXTS }
            ?: return
        val extras = posted.notification.extras
        val names = extras.getStringArray(EXTRA_NAMES) ?: return
        val nsfw = extras.getBooleanArray(EXTRA_NSFW) ?: return
        val sourceIds = extras.getStringArray(EXTRA_SOURCE_IDS) ?: return
        if (names.size != nsfw.size || names.size != sourceIds.size) return
        notifyUpdates(
            names = names.toList(),
            nsfw = nsfw.toList(),
            sourceIds = sourceIds.map { ids -> ids.split(',').mapNotNull { it.toLongOrNull() } },
            silent = true,
        )
    }

    private fun notifyUpdates(
        names: List<String>,
        nsfw: List<Boolean>,
        sourceIds: List<List<Long>>,
        silent: Boolean,
    ) {
        val shownNames = names.indices
            .filterNot { i ->
                securityPreferences.hidesNotificationContent {
                    sourceIds[i].any { securityPreferences.isAdultSource(it, nsfw[i]) }
                }
            }
            .map { names[it] }
        context.notify(
            Notifications.ID_UPDATES_TO_EXTS,
            Notifications.CHANNEL_EXTENSIONS_UPDATE,
        ) {
            setContentTitle(
                context.pluralStringResource(
                    MR.plurals.update_check_notification_ext_updates,
                    names.size,
                    names.size,
                ),
            )
            if (shownNames.isNotEmpty()) {
                val hiddenCount = names.size - shownNames.size
                val hiddenText = context.pluralStringResource(
                    AMMR.plurals.am_notification_more_hidden,
                    hiddenCount,
                    hiddenCount,
                )
                val extNames = shownNames.joinToString(", ") + if (hiddenCount > 0) ", $hiddenText" else ""
                setContentText(extNames)
                setStyle(NotificationCompat.BigTextStyle().bigText(extNames))
            }
            setSmallIcon(R.drawable.ic_extension_24dp)
            setContentIntent(NotificationReceiver.openExtensionsPendingActivity(context))
            setAutoCancel(true)
            setSilent(silent)
            addExtras(
                bundleOf(
                    EXTRA_NAMES to names.toTypedArray(),
                    EXTRA_NSFW to nsfw.toBooleanArray(),
                    EXTRA_SOURCE_IDS to sourceIds.map { it.joinToString(",") }.toTypedArray(),
                ),
            )
        }
    }
    // <-- AM (ADULT_NOTIFICATIONS)

    fun dismiss() {
        context.cancelNotification(Notifications.ID_UPDATES_TO_EXTS)
    }
}

// AM (ADULT_NOTIFICATIONS) -->
private const val EXTRA_NAMES = "vidi.notification.extension_names"
private const val EXTRA_NSFW = "vidi.notification.extension_nsfw"
private const val EXTRA_SOURCE_IDS = "vidi.notification.extension_source_ids"
// <-- AM (ADULT_NOTIFICATIONS)
