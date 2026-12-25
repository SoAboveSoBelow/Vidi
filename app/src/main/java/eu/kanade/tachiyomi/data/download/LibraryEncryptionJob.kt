// AM (ENCRYPTED_DOWNLOADS) -->
package eu.kanade.tachiyomi.data.download

import android.app.Notification
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.util.system.cancelNotification
import eu.kanade.tachiyomi.util.system.notificationBuilder
import eu.kanade.tachiyomi.util.system.notify
import eu.kanade.tachiyomi.util.system.setForegroundSafely
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import mihon.app.di.appGraph
import tachiyomi.core.common.i18n.pluralStringResource
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.i18n.MR
import tachiyomi.i18n.animiru.AMMR

/**
 * Keeps Vidi running while EncryptedDownloadFinder goes through the library, and shows how
 * far it is. Started over in another process it has nothing to do: the key to go on with was
 * only in memory, and the rest is done when Vidi is next open.
 */
class LibraryEncryptionJob(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {

    private val finder = context.appGraph.encryptedDownloadFinder
    private var most = 0

    override suspend fun getForegroundInfo(): ForegroundInfo = ForegroundInfo(
        Notifications.ID_LIBRARY_ENCRYPTION,
        notificationFor(finder.changesLeft.value),
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0,
    )

    override suspend fun doWork(): Result {
        if (!finder.isInBackground.value) return Result.success()
        setForegroundSafely()
        try {
            coroutineScope {
                val showing = launch {
                    finder.changesLeft.collect {
                        applicationContext.notify(Notifications.ID_LIBRARY_ENCRYPTION, notificationFor(it))
                    }
                }
                finder.isInBackground.first { !it }
                showing.cancel()
            }
        } finally {
            // Stopped from the notification, or by the system.
            finder.stopInBackground()
            applicationContext.cancelNotification(Notifications.ID_LIBRARY_ENCRYPTION)
        }
        return Result.success()
    }

    private fun notificationFor(left: Int): Notification {
        most = maxOf(most, left)
        return applicationContext.notificationBuilder(Notifications.CHANNEL_DOWNLOADER_PROGRESS) {
            setContentTitle(applicationContext.stringResource(AMMR.strings.am_vault_updating_library))
            if (left > 0) {
                setContentText(
                    applicationContext.pluralStringResource(AMMR.plurals.am_vault_update_library_left, left, left),
                )
            }
            setProgress(most, most - left, left == 0)
            setSmallIcon(R.drawable.ic_refresh_24dp)
            setOngoing(true)
            setOnlyAlertOnce(true)
            addAction(
                R.drawable.ic_close_24dp,
                applicationContext.stringResource(MR.strings.action_cancel),
                WorkManager.getInstance(applicationContext).createCancelPendingIntent(id),
            )
        }.build()
    }

    companion object {
        private const val TAG = "LibraryEncryption"

        fun start(context: Context) {
            WorkManager.getInstance(context).enqueueUniqueWork(
                TAG,
                // One that is there waits for the same thing.
                ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<LibraryEncryptionJob>().addTag(TAG).build(),
            )
        }
    }
}
// <-- AM (ENCRYPTED_DOWNLOADS)
