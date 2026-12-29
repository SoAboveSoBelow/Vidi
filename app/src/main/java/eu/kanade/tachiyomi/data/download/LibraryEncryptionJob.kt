// AM (ENCRYPTED_DOWNLOADS) -->
package eu.kanade.tachiyomi.data.download

import android.app.Notification
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.notification.NotificationHandler
import eu.kanade.tachiyomi.data.notification.NotificationReceiver
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.util.system.cancelNotification
import eu.kanade.tachiyomi.util.system.notificationBuilder
import eu.kanade.tachiyomi.util.system.notify
import eu.kanade.tachiyomi.util.system.setForegroundSafely
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import mihon.app.di.appGraph
import tachiyomi.core.common.i18n.pluralStringResource
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.i18n.MR
import tachiyomi.i18n.animiru.AMMR
import kotlin.time.Duration.Companion.milliseconds

/**
 * Keeps Vidi running while EncryptedDownloadFinder goes through the library, or through what
 * the user has chosen of it, and shows how far it is. Started over in another process it has
 * nothing to do: the keys to go on with were only in memory, and the rest is done when Vidi is
 * next open.
 */
class LibraryEncryptionJob(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {

    private val finder = context.appGraph.encryptedDownloadFinder
    private var most = 0

    // AM (ENCRYPT_ONE) -->
    private val choices = context.appGraph.downloadManager.encryption
    private var mostChosen = 0
    private val isBusy = combine(finder.isUpdating, choices.progress) { isUpdating, progress ->
        isUpdating || progress != null
    }
    // <-- AM (ENCRYPT_ONE)

    override suspend fun getForegroundInfo(): ForegroundInfo = ForegroundInfo(
        Notifications.ID_LIBRARY_ENCRYPTION,
        currentNotification(),
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0,
    )

    override suspend fun doWork(): Result {
        if (!isBusy.first()) return Result.success()
        setForegroundSafely()
        try {
            coroutineScope {
                val showing = launch {
                    // AM (ENCRYPT_ONE): no more often than is let through.
                    combine(finder.changesLeft, choices.progress, choices.chosen) { _, _, _ -> }.conflate().collect {
                        applicationContext.notify(Notifications.ID_LIBRARY_ENCRYPTION, currentNotification())
                        delay(300.milliseconds)
                    }
                }
                isBusy.first { !it }
                showing.cancel()
            }
            // AM (KEYS_SET_ASIDE)
            if (finder.isWaiting) {
                applicationContext.notify(Notifications.ID_LIBRARY_ENCRYPTION_WAITING, waitingNotification())
            }
        } finally {
            applicationContext.cancelNotification(Notifications.ID_LIBRARY_ENCRYPTION)
        }
        return Result.success()
    }

    // AM (ENCRYPT_ONE) -->
    private fun currentNotification(): Notification =
        choices.progress.value?.let(::notificationFor) ?: notificationFor(finder.changesLeft.value)

    /** Names no episode, as it is there to see for anyone. */
    private fun notificationFor(progress: EncryptionChoices.Progress): Notification {
        val left = choices.chosen.value.size.coerceAtLeast(1)
        mostChosen = maxOf(mostChosen, left)
        val title = if (progress.isToEncrypt) AMMR.strings.am_encrypting else AMMR.strings.am_decrypting
        return applicationContext.notificationBuilder(Notifications.CHANNEL_DOWNLOADER_PROGRESS) {
            setContentTitle(applicationContext.stringResource(title))
            if (mostChosen > 1) {
                setContentText(
                    applicationContext.pluralStringResource(AMMR.plurals.am_vault_update_library_left, left, left),
                )
            }
            setProgress(mostChosen * 100, (mostChosen - left) * 100 + progress.percent, false)
            setSmallIcon(R.drawable.ic_refresh_24dp)
            setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            setOngoing(true)
            setOnlyAlertOnce(true)
            addAction(
                R.drawable.ic_close_24dp,
                applicationContext.stringResource(MR.strings.action_cancel),
                NotificationReceiver.stopEncryptingPendingBroadcast(applicationContext),
            )
        }.build()
    }
    // <-- AM (ENCRYPT_ONE)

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
            setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            setOngoing(true)
            setOnlyAlertOnce(true)
            if (finder.canCancel) {
                addAction(
                    R.drawable.ic_close_24dp,
                    applicationContext.stringResource(MR.strings.action_cancel),
                    NotificationReceiver.stopEncryptingPendingBroadcast(applicationContext),
                )
            }
        }.build()
    }

    // AM (KEYS_SET_ASIDE)
    /** There were no keys to the rest yet when the user left. */
    private fun waitingNotification(): Notification {
        val left = choices.left + finder.changesLeft.value
        return applicationContext.notificationBuilder(Notifications.CHANNEL_DOWNLOADER_PROGRESS) {
            setContentTitle(applicationContext.stringResource(AMMR.strings.am_vault_waiting))
            if (left > 0) {
                setContentText(
                    applicationContext.pluralStringResource(AMMR.plurals.am_vault_update_library_left, left, left),
                )
            }
            setSmallIcon(R.drawable.ic_refresh_24dp)
            setAutoCancel(true)
            setContentIntent(NotificationHandler.openAppPendingActivity(applicationContext))
        }.build()
    }

    companion object {
        private const val TAG = "LibraryEncryption"

        // AM (ENCRYPT_ONE): one that is there may be about to end. If it is not, it waits
        // for the same thing, and this has nothing left to do after it.
        fun start(context: Context) = enqueue(context, ExistingWorkPolicy.APPEND_OR_REPLACE)

        /** [start], if it was stopped while there is still something to do. */
        fun keepRunning(context: Context) = enqueue(context, ExistingWorkPolicy.KEEP)

        private fun enqueue(context: Context, policy: ExistingWorkPolicy) {
            WorkManager.getInstance(context).enqueueUniqueWork(
                TAG,
                policy,
                OneTimeWorkRequestBuilder<LibraryEncryptionJob>().addTag(TAG).build(),
            )
        }
    }
}
// <-- AM (ENCRYPTED_DOWNLOADS)
