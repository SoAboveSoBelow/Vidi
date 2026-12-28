package eu.kanade.tachiyomi.data.library

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.getSystemService
import coil3.asDrawable
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.request.transformations
import coil3.transform.CircleCropTransformation
import dev.zacsweers.metro.Inject
import eu.kanade.presentation.util.formatEpisodeNumber
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.animesource.UnmeteredSource
import eu.kanade.tachiyomi.data.download.Downloader
import eu.kanade.tachiyomi.data.notification.NotificationContentGate
import eu.kanade.tachiyomi.data.notification.NotificationHandler
import eu.kanade.tachiyomi.data.notification.NotificationReceiver
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.ui.main.MainActivity
import eu.kanade.tachiyomi.util.lang.chop
import eu.kanade.tachiyomi.util.system.cancelNotification
import eu.kanade.tachiyomi.util.system.getBitmapOrNull
import eu.kanade.tachiyomi.util.system.notificationBuilder
import eu.kanade.tachiyomi.util.system.notify
import tachiyomi.core.common.Constants
import tachiyomi.core.common.i18n.pluralStringResource
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.lang.launchUI
import tachiyomi.domain.anime.interactor.GetAnime
import tachiyomi.domain.anime.model.Anime
import tachiyomi.domain.episode.interactor.GetEpisode
import tachiyomi.domain.episode.model.Episode
import tachiyomi.domain.library.model.LibraryAnime
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.i18n.MR
import tachiyomi.i18n.animiru.AMMR
import tachiyomi.i18n.aniyomi.AYMR
import java.math.RoundingMode
import java.text.NumberFormat

@Inject
class LibraryUpdateNotifier(
    private val context: Context,
    private val sourceManager: SourceManager,
    // AM (ADULT_NOTIFICATIONS) -->
    private val notificationContentGate: NotificationContentGate,
    private val getAnime: GetAnime,
    private val getEpisode: GetEpisode,
    // <-- AM (ADULT_NOTIFICATIONS)
) {

    private val percentFormatter = NumberFormat.getPercentInstance().apply {
        roundingMode = RoundingMode.DOWN
        maximumFractionDigits = 0
    }

    /**
     * Pending intent of action that cancels the library update
     */
    private val cancelIntent by lazy {
        NotificationReceiver.cancelLibraryUpdatePendingBroadcast(context)
    }

    /**
     * Bitmap of the app for notifications.
     */
    private val notificationBitmap by lazy {
        BitmapFactory.decodeResource(context.resources, R.mipmap.ic_launcher)
    }

    /**
     * Cached progress notification to avoid creating a lot.
     */
    val progressNotificationBuilder by lazy {
        context.notificationBuilder(Notifications.CHANNEL_LIBRARY_PROGRESS) {
            setContentTitle(context.stringResource(MR.strings.app_name))
            setSmallIcon(R.drawable.ic_refresh_24dp)
            setLargeIcon(notificationBitmap)
            setOngoing(true)
            setOnlyAlertOnce(true)
            addAction(R.drawable.ic_close_24dp, context.stringResource(MR.strings.action_cancel), cancelIntent)
        }
    }

    /**
     * Shows the notification containing the currently updating anime and the progress.
     *
     * @param anime the anime that are being updated.
     * @param current the current progress.
     * @param total the total progress.
     */
    suspend fun showProgressNotification(anime: List<Anime>, current: Int, total: Int) {
        progressNotificationBuilder
            .setContentTitle(
                context.stringResource(
                    MR.strings.notification_updating_progress,
                    percentFormatter.format(current.toFloat() / total),
                ),
            )

        // AM (ADULT_NOTIFICATIONS) -->
        // Per title now, and the style is cleared when nothing is shown: the
        // builder is cached across ticks, so a list left from an earlier tick
        // would otherwise keep showing titles that are hidden in this one.
        val shownAnime = anime.filterNot { notificationContentGate.hides(it.id) }
        if (shownAnime.isNotEmpty()) {
            val updatingText = shownAnime.joinToString("\n") { it.title.chop(40) }
            progressNotificationBuilder.setStyle(NotificationCompat.BigTextStyle().bigText(updatingText))
        } else {
            progressNotificationBuilder.setStyle(null)
        }
        // <-- AM (ADULT_NOTIFICATIONS)

        context.notify(
            Notifications.ID_LIBRARY_PROGRESS,
            progressNotificationBuilder
                .setProgress(total, current, false)
                .build(),
        )
    }

    /**
     * Warn when excessively checking any single source.
     */
    fun showQueueSizeWarningNotificationIfNeeded(animeToUpdate: List<LibraryAnime>) {
        val maxUpdatesFromSource = animeToUpdate
            .groupBy { it.anime.source }
            .filterKeys { sourceManager.get(it) !is UnmeteredSource }
            .maxOfOrNull { it.value.size } ?: 0

        if (maxUpdatesFromSource <= ANIME_PER_SOURCE_QUEUE_WARNING_THRESHOLD) {
            return
        }

        context.notify(
            Notifications.ID_LIBRARY_SIZE_WARNING,
            Notifications.CHANNEL_LIBRARY_PROGRESS,
        ) {
            setContentTitle(context.stringResource(MR.strings.label_warning))
            setStyle(
                NotificationCompat.BigTextStyle().bigText(context.stringResource(MR.strings.notification_size_warning)),
            )
            setSmallIcon(R.drawable.ic_warning_white_24dp)
            setTimeoutAfter(Downloader.WARNING_NOTIF_TIMEOUT_MS)
            setContentIntent(NotificationHandler.openUrl(context, HELP_WARNING_URL))
        }
    }

    /**
     * Shows notification containing update entries that failed with action to open full log.
     *
     * @param failed Number of entries that failed to update.
     * @param uri Uri for error log file containing all titles that failed.
     */
    fun showUpdateErrorNotification(failed: Int, uri: Uri) {
        if (failed == 0) {
            return
        }

        context.notify(
            Notifications.ID_LIBRARY_ERROR,
            Notifications.CHANNEL_LIBRARY_ERROR,
        ) {
            setContentTitle(context.pluralStringResource(MR.plurals.notification_update_error, failed, failed))
            setContentText(context.stringResource(MR.strings.action_show_errors))
            setSmallIcon(R.drawable.ic_ani)

            setContentIntent(NotificationReceiver.openErrorLogPendingActivity(context, uri))
        }
    }

    /**
     * Shows the notification containing the result of the update done by the service.
     *
     * @param updates a list of anime with new updates.
     */
    suspend fun showUpdateNotifications(updates: List<Pair<Anime, Array<Episode>>>) {
        // AM (ADULT_NOTIFICATIONS) -->
        // Which entries may be named, decided once for the summary and the
        // per-entry notifications alike. A hidden entry's notification is not
        // posted but held on the summary, so it can be posted later if it stops
        // being hidden - see refreshActiveNotifications().
        val hiddenIds = updates
            .filter { (anime, _) -> notificationContentGate.hides(anime.id) }
            .mapTo(HashSet()) { it.first.id }
        val shownUpdates = updates.filterNot { it.first.id in hiddenIds }
        val runEntries = updates.map { (anime, episodes) ->
            NewEpisodesEntry(anime.id, anime.title, episodes.map { it.id })
        }
        // A new run replaces the summary, as it always did, but must not drop
        // what the old one was still holding back. An entry in this run is
        // decided by this run, as its notification is replaced by this run's.
        val runIds = runEntries.mapTo(HashSet()) { it.animeId }
        val carried = activeSummaryRecord()?.held?.filterNot { it.animeId in runIds }.orEmpty()
        // Re-decided like everything else in this run: one that has stopped
        // being hidden since it was held is posted now rather than held on.
        val carriedHiddenIds = carried
            .filter { notificationContentGate.hides(it.animeId) }
            .mapTo(HashSet()) { it.animeId }
        // Parent group notification
        notifyNewEpisodesSummary(
            record = NewEpisodesRecord(
                entries = runEntries + carried,
                held = runEntries.filter { it.animeId in hiddenIds } +
                    carried.filter { it.animeId in carriedHiddenIds },
            ),
            hides = { it in hiddenIds || it in carriedHiddenIds },
            silent = false,
        )
        postHeldEntries(carried.filterNot { it.animeId in carriedHiddenIds })
        // <-- AM (ADULT_NOTIFICATIONS)

        // Per-anime notification
        // AM (ADULT_NOTIFICATIONS): only the entries that may be named.
        if (shownUpdates.isNotEmpty()) {
            launchUI {
                context.notify(
                    shownUpdates.map { (anime, episodes) ->
                        NotificationManagerCompat.NotificationWithIdAndTag(
                            anime.id.hashCode(),
                            createNewEpisodesNotification(anime, episodes),
                        )
                    },
                )
            }
        }
    }

    // AM (ADULT_NOTIFICATIONS) -->
    /** One updated entry as the new-episode notifications store it. */
    private data class NewEpisodesEntry(
        val animeId: Long,
        val title: String,
        val episodeIds: List<Long>,
    )

    /**
     * What the summary stores: every entry it covers, and the ones among them
     * whose own notification is being held back because they are hidden.
     */
    private data class NewEpisodesRecord(
        val entries: List<NewEpisodesEntry>,
        val held: List<NewEpisodesEntry>,
    )

    private fun activeSummaryRecord(): NewEpisodesRecord? {
        val summary = context.getSystemService<NotificationManager>()?.activeNotifications
            ?.firstOrNull { it.id == Notifications.ID_NEW_EPISODES }
            ?: return null
        val extras = summary.notification.extras
        return NewEpisodesRecord(
            entries = extras.readEntries(EXTRA_ENTRY_PREFIX) ?: return null,
            held = extras.readEntries(EXTRA_HELD_PREFIX).orEmpty(),
        )
    }

    /**
     * The group summary. Lists [record]'s entries, naming those [hides] allows,
     * and stores the record so [refreshActiveNotifications] can render it again
     * and post a held entry's notification without the update that found it.
     */
    private fun notifyNewEpisodesSummary(
        record: NewEpisodesRecord,
        hides: (Long) -> Boolean,
        silent: Boolean,
    ) {
        val entries = record.entries
        val shownTitles = entries.filterNot { hides(it.animeId) }.map { it.title }
        context.notify(
            Notifications.ID_NEW_EPISODES,
            Notifications.CHANNEL_NEW_EPISODES,
        ) {
            setContentTitle(context.stringResource(AYMR.strings.notification_new_episodes))
            if (entries.size == 1 && shownTitles.size == 1) {
                setContentText(shownTitles.first().chop(NOTIF_TITLE_MAX_LEN))
            } else {
                setContentText(
                    context.pluralStringResource(
                        MR.plurals.notification_new_chapters_summary,
                        entries.size,
                        entries.size,
                    ),
                )
                if (shownTitles.isNotEmpty()) {
                    val hiddenCount = entries.size - shownTitles.size
                    val lines = shownTitles.map { it.chop(NOTIF_TITLE_MAX_LEN) } +
                        listOfNotNull(
                            context.pluralStringResource(
                                AMMR.plurals.am_notification_more_hidden,
                                hiddenCount,
                                hiddenCount,
                            ).takeIf { hiddenCount > 0 },
                        )
                    setStyle(NotificationCompat.BigTextStyle().bigText(lines.joinToString("\n")))
                }
            }

            setSmallIcon(R.drawable.ic_ani)
            setLargeIcon(notificationBitmap)

            setGroup(Notifications.GROUP_NEW_EPISODES)
            setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_SUMMARY)
            setGroupSummary(true)
            priority = NotificationCompat.PRIORITY_HIGH
            // A re-render of one already in the shade, not news.
            setSilent(silent)

            setContentIntent(getNotificationIntent())
            setAutoCancel(true)

            addExtras(
                Bundle().apply {
                    writeEntries(EXTRA_ENTRY_PREFIX, entries)
                    writeEntries(EXTRA_HELD_PREFIX, record.held)
                },
            )
        }
    }

    /**
     * Re-checks the new-episode notifications in the shade against the setting
     * as it is now, in both directions:
     * - an entry's notification that should now be hidden is removed and held
     *   on the summary;
     * - a held entry that no longer should be is posted again, from the episode
     *   ids it was held with, cover and actions included.
     * An entry whose notification the user dismissed while it was shown is in
     * neither state and is left alone, so dismissing still means dismissed.
     * The summary is rendered again either way, naming what may be named.
     */
    suspend fun refreshActiveNotifications() {
        val active = context.getSystemService<NotificationManager>()?.activeNotifications ?: return
        val record = activeSummaryRecord()

        val toHold = active
            .filter { it.notification.group == Notifications.GROUP_NEW_EPISODES }
            .filter { it.id != Notifications.ID_NEW_EPISODES }
            .mapNotNull { posted ->
                val entry = posted.notification.extras.readEntry() ?: return@mapNotNull null
                if (!notificationContentGate.hides(entry.animeId)) return@mapNotNull null
                context.cancelNotification(posted.id)
                entry
            }

        val wasHeld = record?.held.orEmpty()
        val toRelease = wasHeld.filterNot { notificationContentGate.hides(it.animeId) }
        if (record == null && toHold.isEmpty()) return

        val releasedIds = toRelease.mapTo(HashSet()) { it.animeId }
        val heldIds = toHold.mapTo(HashSet()) { it.animeId }
        val held = wasHeld.filterNot { it.animeId in releasedIds || it.animeId in heldIds } + toHold
        // A summary already tapped away still has to carry a hold, or the entry
        // could not come back; it returns silently, listing what it holds.
        val entries = record?.entries.orEmpty().let { kept ->
            val keptIds = kept.mapTo(HashSet()) { it.animeId }
            kept + toHold.filterNot { it.animeId in keptIds }
        }
        val hiddenIds = entries
            .filter { notificationContentGate.hides(it.animeId) }
            .mapTo(HashSet()) { it.animeId }
        notifyNewEpisodesSummary(
            record = NewEpisodesRecord(entries = entries, held = held),
            hides = { it in hiddenIds },
            silent = true,
        )

        postHeldEntries(toRelease)
    }

    /**
     * Posts the notifications of entries that were held back, from their stored
     * episode ids, silently - they are not news. An entry or episode deleted in
     * the meantime is skipped rather than posted half-empty.
     */
    private suspend fun postHeldEntries(entries: List<NewEpisodesEntry>) {
        val notifications = entries.mapNotNull { entry ->
            val anime = getAnime.await(entry.animeId) ?: return@mapNotNull null
            val episodes = entry.episodeIds.mapNotNull { getEpisode.await(it) }
            if (episodes.isEmpty()) return@mapNotNull null
            NotificationManagerCompat.NotificationWithIdAndTag(
                anime.id.hashCode(),
                createNewEpisodesNotification(anime, episodes.toTypedArray(), silent = true),
            )
        }
        if (notifications.isNotEmpty()) context.notify(notifications)
    }

    // A list of entries in a notification's extras, as parallel arrays under one
    // key prefix: ids, titles, how many episodes each has, and the episode ids
    // flattened in the same order. A single entry is a list of one.

    private fun Bundle.writeEntries(prefix: String, entries: List<NewEpisodesEntry>) {
        putLongArray("$prefix.ids", entries.map { it.animeId }.toLongArray())
        putStringArray("$prefix.titles", entries.map { it.title }.toTypedArray())
        putIntArray("$prefix.counts", entries.map { it.episodeIds.size }.toIntArray())
        putLongArray("$prefix.episodes", entries.flatMap { it.episodeIds }.toLongArray())
    }

    private fun Bundle.readEntries(prefix: String): List<NewEpisodesEntry>? {
        val ids = getLongArray("$prefix.ids") ?: return null
        val titles = getStringArray("$prefix.titles") ?: return null
        val counts = getIntArray("$prefix.counts") ?: return null
        val episodes = getLongArray("$prefix.episodes") ?: return null
        if (ids.size != titles.size || ids.size != counts.size || counts.sum() != episodes.size) return null
        var offset = 0
        return ids.indices.map { i ->
            val episodeIds = episodes.slice(offset until offset + counts[i])
            offset += counts[i]
            NewEpisodesEntry(ids[i], titles[i], episodeIds)
        }
    }

    private fun Bundle.writeEntry(entry: NewEpisodesEntry) = writeEntries(EXTRA_ENTRY, listOf(entry))

    private fun Bundle.readEntry(): NewEpisodesEntry? = readEntries(EXTRA_ENTRY)?.singleOrNull()
    // <-- AM (ADULT_NOTIFICATIONS)

    private suspend fun createNewEpisodesNotification(
        anime: Anime,
        episodes: Array<Episode>,
        // AM (ADULT_NOTIFICATIONS): true when posted again by a refresh.
        silent: Boolean = false,
    ): Notification {
        val icon = getAnimeIcon(anime)
        return context.notificationBuilder(Notifications.CHANNEL_NEW_EPISODES) {
            setContentTitle(anime.title)
            // AM (ADULT_NOTIFICATIONS) -->
            // What this names, so refreshActiveNotifications() can hold it and
            // post it again; silent when it is being posted again.
            addExtras(
                Bundle().apply {
                    writeEntry(NewEpisodesEntry(anime.id, anime.title, episodes.map { it.id }))
                },
            )
            setSilent(silent)
            // <-- AM (ADULT_NOTIFICATIONS)

            val description = getNewEpisodesDescription(episodes)
            setContentText(description)
            setStyle(NotificationCompat.BigTextStyle().bigText(description))

            setSmallIcon(R.drawable.ic_ani)

            if (icon != null) {
                setLargeIcon(icon)
            }

            setGroup(Notifications.GROUP_NEW_EPISODES)
            setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_SUMMARY)
            priority = NotificationCompat.PRIORITY_HIGH

            // Open first episode on tap
            setContentIntent(NotificationReceiver.openEpisodePendingActivity(context, anime, episodes.first()))
            setAutoCancel(true)

            // Mark episodes as seen action
            addAction(
                R.drawable.ic_done_24dp,
                context.stringResource(AMMR.strings.am_action_mark_as_seen),
                NotificationReceiver.markAsSeenPendingBroadcast(
                    context,
                    anime,
                    episodes,
                    Notifications.ID_NEW_EPISODES,
                ),
            )
            // View episodes action
            addAction(
                R.drawable.ic_book_24dp,
                context.stringResource(AYMR.strings.action_view_episodes),
                NotificationReceiver.openEpisodePendingActivity(
                    context,
                    anime,
                    Notifications.ID_NEW_EPISODES,
                ),
            )
            // Download episodes action
            // Only add the action when episodes is within threshold
            if (episodes.size <= Downloader.EPISODES_PER_SOURCE_QUEUE_WARNING_THRESHOLD) {
                addAction(
                    android.R.drawable.stat_sys_download_done,
                    context.stringResource(MR.strings.action_download),
                    NotificationReceiver.downloadEpisodesPendingBroadcast(
                        context,
                        anime,
                        episodes,
                        Notifications.ID_NEW_EPISODES,
                    ),
                )
            }
        }.build()
    }

    /**
     * Cancels the progress notification.
     */
    fun cancelProgressNotification() {
        context.cancelNotification(Notifications.ID_LIBRARY_PROGRESS)
    }

    private suspend fun getAnimeIcon(anime: Anime): Bitmap? {
        val request = ImageRequest.Builder(context)
            .data(anime)
            .transformations(CircleCropTransformation())
            .size(NOTIF_ICON_SIZE)
            .build()
        val drawable = context.imageLoader.execute(request).image?.asDrawable(context.resources)
        return drawable?.getBitmapOrNull()
    }

    private fun getNewEpisodesDescription(episodes: Array<Episode>): String {
        val displayableEpisodeNumbers = episodes
            .filter { it.isRecognizedNumber }
            .sortedBy { it.episodeNumber }
            .map { formatEpisodeNumber(it.episodeNumber) }
            .toSet()

        return when (displayableEpisodeNumbers.size) {
            // No sensible episode numbers to show (i.e. no episodes have parsed episode number)
            0 -> {
                // "1 new episode" or "5 new episodes"
                context.pluralStringResource(
                    AMMR.plurals.notification_episodes_generic,
                    episodes.size,
                    episodes.size,
                )
            }
            // Only 1 episode has a parsed episode number
            1 -> {
                val remaining = episodes.size - displayableEpisodeNumbers.size
                if (remaining == 0) {
                    // "Episode 2.5"
                    context.stringResource(
                        AYMR.strings.notification_episodes_single,
                        displayableEpisodeNumbers.first(),
                    )
                } else {
                    // "Episode 2.5 and 10 more"
                    context.stringResource(
                        AYMR.strings.notification_episodes_single_and_more,
                        displayableEpisodeNumbers.first(),
                        remaining,
                    )
                }
            }
            // Everything else (i.e. multiple parsed episode numbers)
            else -> {
                val shouldTruncate = displayableEpisodeNumbers.size > NOTIF_MAX_EPISODES
                if (shouldTruncate) {
                    // "Episodes 1, 2.5, 3, 4, 5 and 10 more"
                    val remaining = displayableEpisodeNumbers.size - NOTIF_MAX_EPISODES
                    val joinedEpisodeNumbers = displayableEpisodeNumbers
                        .take(NOTIF_MAX_EPISODES)
                        .joinToString(", ")
                    context.pluralStringResource(
                        AMMR.plurals.notification_episodes_multiple_and_more,
                        remaining,
                        joinedEpisodeNumbers,
                        remaining,
                    )
                } else {
                    // "Episodes 1, 2.5, 3"
                    context.stringResource(
                        AYMR.strings.notification_episodes_multiple,
                        displayableEpisodeNumbers.joinToString(", "),
                    )
                }
            }
        }
    }

    /**
     * Returns an intent to open the main activity.
     */
    private fun getNotificationIntent(): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            action = Constants.SHORTCUT_UPDATES
        }
        return PendingIntent.getActivity(
            context,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    companion object {
        const val HELP_WARNING_URL =
            "https://aniyomi.org/docs/faq/library#why-am-i-warned-about-large-bulk-updates-and-downloads"
    }
}

private const val NOTIF_MAX_EPISODES = 5
// AM (ADULT_NOTIFICATIONS) -->
private const val EXTRA_ENTRY_PREFIX = "vidi.notification.entries"
private const val EXTRA_HELD_PREFIX = "vidi.notification.held"
private const val EXTRA_ENTRY = "vidi.notification.entry"
// <-- AM (ADULT_NOTIFICATIONS)
private const val NOTIF_TITLE_MAX_LEN = 45
private const val NOTIF_ICON_SIZE = 192
private const val ANIME_PER_SOURCE_QUEUE_WARNING_THRESHOLD = 60
