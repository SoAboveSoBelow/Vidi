// AM (ADULT_NOTIFICATIONS) -->
package eu.kanade.tachiyomi.data.notification

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.data.download.DownloadNotifier
import eu.kanade.tachiyomi.data.library.LibraryUpdateNotifier
import eu.kanade.tachiyomi.extension.api.ExtensionUpdateNotifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.collectLatest
import logcat.LogPriority
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.core.common.util.system.logcat
import kotlin.coroutines.cancellation.CancellationException

/**
 * Re-checks the notifications that stay in the shade after their work is done -
 * new episodes, extension updates, a download error - whenever what decides
 * their content changes (see [NotificationContentGate.changes]).
 *
 * The ones that are still running re-check themselves where they already run:
 * the player's holder and service, the download progress loop, and the library
 * update progress, which re-renders on its next tick.
 */
@Inject
@SingleIn(AppScope::class)
class NotificationContentRefresher(
    private val notificationContentGate: NotificationContentGate,
    private val libraryUpdateNotifier: LibraryUpdateNotifier,
    private val extensionUpdateNotifier: ExtensionUpdateNotifier,
    private val downloadNotifier: DownloadNotifier,
) {

    fun init(scope: CoroutineScope) {
        scope.launchIO {
            notificationContentGate.changes.collectLatest {
                try {
                    libraryUpdateNotifier.refreshActiveNotifications()
                    extensionUpdateNotifier.refreshActiveNotification()
                    downloadNotifier.refreshActiveErrorNotification()
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    logcat(LogPriority.ERROR, e) { "Re-checking notifications failed" }
                }
            }
        }
    }
}
// <-- AM (ADULT_NOTIFICATIONS)
