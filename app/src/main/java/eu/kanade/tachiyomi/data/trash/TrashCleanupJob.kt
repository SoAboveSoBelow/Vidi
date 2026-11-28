// AM (TRASH) -->
package eu.kanade.tachiyomi.data.trash

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkerParameters
import dev.zacsweers.metro.Inject
import eu.kanade.tachiyomi.util.system.workManager
import logcat.LogPriority
import mihon.app.di.AppGraph
import mihon.core.metro.metroGraph
import tachiyomi.core.common.util.system.logcat
import java.util.concurrent.TimeUnit
import kotlin.time.Clock

/**
 * Deletes trashed content once its retention has run out.
 *
 * A one-shot job rescheduled to the next expiry, rather than a periodic sweep.
 * The retention list runs from a month down to two hours, and a period coarse
 * enough to be cheap at the month end would be hours late at the two-hour end,
 * while a period fine enough for two hours would wake the device all month for
 * nothing. The next expiry is a time this already knows - the oldest row plus
 * the retention - so it is asked for directly, and every change to the trash or
 * to the setting reschedules against the new answer.
 */
class TrashCleanupJob(private val context: Context, workerParams: WorkerParameters) :
    CoroutineWorker(context, workerParams) {

    private val graph: AppGraph = context.metroGraph()

    @Inject
    private lateinit var trashManager: TrashManager

    override suspend fun doWork(): Result {
        graph.inject(this)

        return try {
            val purged = trashManager.purgeExpired()
            if (purged > 0) {
                logcat(LogPriority.INFO) { "Trash: purged $purged expired item(s)" }
            }
            // purgeExpired reschedules for whatever is left, so a job that
            // deletes the oldest of several rows does not have to be told to
            // come back for the next one.
            Result.success()
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Trash: cleanup failed" }
            Result.failure()
        }
    }

    companion object {
        /**
         * Queues the next sweep for [nextAt], or cancels it when that is null
         * because nothing can expire.
         *
         * The time is passed in rather than read here: working it out needs the
         * database, and every caller is already in a coroutine that has just
         * finished writing to it - computing it here would mean blocking that
         * thread on a query whose answer the caller could hand over.
         *
         * REPLACE, not KEEP: the point of calling this after every change is
         * that the previously computed time may now be wrong - something older
         * was deleted, or the retention was shortened.
         */
        fun setupTask(context: Context, nextAt: Long?) {
            if (nextAt == null) {
                context.workManager.cancelUniqueWork(TAG)
                return
            }

            val delay = (nextAt - Clock.System.now().toEpochMilliseconds()).coerceAtLeast(0)
            val request = OneTimeWorkRequestBuilder<TrashCleanupJob>()
                .addTag(TAG)
                .setInitialDelay(delay, TimeUnit.MILLISECONDS)
                .build()

            context.workManager.enqueueUniqueWork(TAG, ExistingWorkPolicy.REPLACE, request)
        }
    }
}

private const val TAG = "TrashCleanup"
// <-- AM (TRASH)
