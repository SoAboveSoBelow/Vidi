package eu.kanade.tachiyomi.data.download.model

import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import eu.kanade.tachiyomi.data.vault.EncryptedDownload
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import tachiyomi.domain.anime.model.Anime
import tachiyomi.domain.episode.model.Episode

data class Download(
    val source: AnimeHttpSource,
    val anime: Anime,
    val episode: Episode,
    // AY -->
    val changeDownloader: Boolean = false,
    var video: Video? = null,
    // <-- AY
    // AM (LOCAL_SOURCE_DOWNLOAD) -->
    /** Set when this is saved into the local source - see [LocalSourceTarget]. */
    val localSourceTarget: LocalSourceTarget? = null,
    // <-- AM (LOCAL_SOURCE_DOWNLOAD)
    // AM (REDOWNLOAD) -->
    /**
     * This download is a deliberate replacement for a copy that is already
     * here - the user picked a different quality for an episode they already
     * had, or for one they had thrown away.
     *
     * Two things turn on it: the queue stops refusing the episode for being
     * downloaded already, and the old copy is given up only once this one has
     * finished (see TrashManager.supersede). Everything in between - the
     * fetch, the retries, the notification - is an ordinary download.
     */
    val replaceExisting: Boolean = false,
    // <-- AM (REDOWNLOAD)
) {

    // AM (ENCRYPTED_DOWNLOADS)
    /** Set for each attempt at a download that will be encrypted. */
    @Transient
    var encrypted: EncryptedDownload? = null

    @Transient
    private val _statusFlow = MutableStateFlow(State.NOT_DOWNLOADED)

    @Transient
    val statusFlow = _statusFlow.asStateFlow()
    var status: State
        get() = _statusFlow.value
        set(status) {
            _statusFlow.value = status
        }

    // AY -->
    @Transient
    private val progressStateFlow = MutableStateFlow(0)

    @Transient
    val progressFlow = progressStateFlow.asStateFlow()
    var progress: Int
        get() = progressStateFlow.value
        set(value) {
            progressStateFlow.value = value
        }
    // <-- AY

    enum class State(val value: Int) {
        NOT_DOWNLOADED(0),
        QUEUE(1),
        DOWNLOADING(2),
        DOWNLOADED(3),
        ERROR(4),
    }
}
