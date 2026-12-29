// AM (ENCRYPT_ONE) -->
package eu.kanade.tachiyomi.data.download

import android.content.Context
import animiru.domain.trash.service.TrashIndex
import aniyomi.domain.merge.model.MERGED_SOURCE_ID
import aniyomi.domain.merge.repository.MergeChildRepository
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.animesource.model.FetchType
import eu.kanade.tachiyomi.core.security.SecurityPreferences
import eu.kanade.tachiyomi.data.vault.Vault
import eu.kanade.tachiyomi.data.vault.VaultFiles
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tachiyomi.core.common.decoy.Decoy
import tachiyomi.domain.anime.model.Anime
import tachiyomi.domain.anime.repository.AnimeRepository
import tachiyomi.domain.episode.model.Episode
import tachiyomi.domain.episode.repository.EpisodeRepository
import tachiyomi.source.local.LocalSource
import tachiyomi.source.local.isLocal
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * What the user has asked to have encrypted or decrypted, an episode at a time or all of some
 * entries. EncryptedDownloadFinder does it, as it does all that changes those files.
 *
 * By episode and not by file, as the file is another one after.
 */
@Inject
@SingleIn(AppScope::class)
class EncryptionChoices(
    private val context: Context,
    private val preferences: SecurityPreferences,
    private val vault: Vault,
    private val vaultFiles: VaultFiles,
    private val registry: DownloadRegistry,
    private val provider: DownloadProvider,
    private val trashIndex: TrashIndex,
    private val localFiles: LocalFileEncrypter,
    private val animeRepository: AnimeRepository,
    private val episodeRepository: EpisodeRepository,
    private val mergeChildRepository: MergeChildRepository,
) {

    /** What there is to choose for some entries. */
    data class Options(
        val canEncrypt: Boolean,
        val canDecrypt: Boolean,
        /** What is being done to any of them: true is encrypting, and null is nothing. */
        val isEncrypting: Boolean?,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Episodes still to be done, and whether they are to be encrypted. */
    val chosen: StateFlow<Map<Long, Boolean>> = preferences.vaultChosen.changes()
        .map(::read)
        .stateIn(scope, SharingStarted.Eagerly, read(preferences.vaultChosen.get()))

    /** How far the one being done is. The others still wait their turn. */
    data class Progress(val episodeId: Long, val isToEncrypt: Boolean, val percent: Int)

    /** The user does not want it any more. */
    internal class Stopped : IOException()

    private val _progress = MutableStateFlow<Progress?>(null)

    /** Null while nothing is being done. */
    val progress = _progress.asStateFlow()

    /**
     * Has [progress] follow [work], which tells of the bytes it has gone through, about [total]
     * in all. It is thrown [Stopped] there once this is not chosen any more.
     */
    internal suspend fun <T> following(
        episodeId: Long,
        isToEncrypt: Boolean,
        total: Long,
        work: suspend (onBytes: (Long) -> Unit) -> T,
    ): T {
        val done = AtomicLong()
        val shown = AtomicInteger()
        _progress.value = Progress(episodeId, isToEncrypt, 0)
        return work { bytes ->
            val percent = (done.addAndGet(bytes) * 100 / maxOf(total, 1)).coerceAtMost(100).toInt()
            if (shown.getAndSet(percent) != percent) {
                // Not by reading all of them, which for a long list takes longer than the work.
                if (noteOf(episodeId, isToEncrypt) !in preferences.vaultChosen.get()) throw Stopped()
                _progress.value = Progress(episodeId, isToEncrypt, percent)
            }
        }
    }

    internal fun finished() {
        _progress.value = null
    }

    /** Whether to offer any of it. */
    val isAvailable: Boolean get() = vault.hasPassword && !Decoy.isActive(context)

    /** For the entries in [animeIds], or null if there is nothing to choose. */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun optionsFor(animeIds: Flow<Collection<Long>>): Flow<Options?> = combine(
        animeIds.distinctUntilChanged(),
        registry.changes.onStart { emit(Unit) },
        preferences.vaultLock.changes(),
        chosen,
    ) { ids, _, _, chosen -> ids to chosen }
        .mapLatest { (ids, chosen) ->
            if (!isAvailable || ids.isEmpty()) return@mapLatest null
            val states = statesIn(ids)
            Options(
                canEncrypt = states.containsValue(false),
                canDecrypt = states.containsValue(true),
                isEncrypting = states.keys.firstNotNullOfOrNull(chosen::get),
            ).takeIf { states.isNotEmpty() }
        }
        .distinctUntilChanged()
        .flowOn(Dispatchers.IO)

    /** For the episodes in [episodeIds], or null if there is nothing to choose. */
    suspend fun optionsOf(episodeIds: Collection<Long>): Options? {
        if (!isAvailable) return null
        val states = withContext(Dispatchers.IO) {
            val animes = HashMap<Long, Anime>()
            episodeIds.mapNotNull { id ->
                val episode = episodeRepository.getEpisodeById(id) ?: return@mapNotNull null
                stateOf(animes.getOrPut(episode.animeId) { animeRepository.getAnimeById(episode.animeId) }, episode)
            }
        }
        if (states.isEmpty()) return null
        val chosen = chosen.value
        return Options(
            canEncrypt = false in states,
            canDecrypt = true in states,
            isEncrypting = episodeIds.firstNotNullOfOrNull(chosen::get),
        )
    }

    /** Whether the file of an episode is encrypted, or null if it has none that can be. */
    private fun stateOf(anime: Anime, episode: Episode): Boolean? {
        if (anime.isLocal()) {
            if (trashIndex.isLocalTrashed(episode.url) || trashIndex.isLocalTrashed(anime.url)) return null
            return LocalFileEncrypter.isEncrypted(episode.url).takeIf { LocalFileEncrypter.canChange(episode.url) }
        }
        val location = registry.snapshot.locate(anime.source, episode.url) ?: return null
        val isTrashed = trashIndex.isDownloadKeyTrashed(location.sourceId, location.episodeKey) ||
            trashIndex.isDownloadTrashed(location.sourceDirName, location.folderName, location.name)
        return location.isEncrypted.takeUnless { isTrashed }
    }

    /** [stateOf] every episode there is one for, of what the entries in [animeIds] are made of too. */
    private suspend fun statesIn(animeIds: Collection<Long>): Map<Long, Boolean> {
        val states = HashMap<Long, Boolean>()
        val seen = HashSet<Long>()
        val left = ArrayDeque(animeIds.map { animeRepository.getAnimeById(it) })
        while (left.isNotEmpty()) {
            val anime = left.removeFirst()
            if (!seen.add(anime.id)) continue
            if (anime.source == MERGED_SOURCE_ID) left += mergeChildRepository.getChildrenByMergeParentId(anime.id)
            if (anime.fetchType == FetchType.Seasons) left += animeRepository.getChildrenByParentId(anime.id)
            // Most have none, and need not be asked what episodes they have.
            if (!anime.isLocal() && registry.snapshot.ofAnime(anime.source, anime.url).isEmpty()) continue
            episodeRepository.getEpisodeByAnimeId(anime.id).forEach { episode ->
                stateOf(anime, episode)?.let { states[episode.id] = it }
            }
        }
        return states
    }

    /** Has what is not yet as [isToEncrypt] says made so, of all episodes of the entries in [animeIds]. */
    private suspend fun chooseAll(animeIds: Collection<Long>, isToEncrypt: Boolean) {
        val ids = withContext(Dispatchers.IO) { statesIn(animeIds).filterValues { it != isToEncrypt }.keys }
        choose(ids, isToEncrypt)
    }

    /**
     * What a menu says to do with some episodes: encrypt or decrypt them, or if [isToEncrypt] is
     * null, stop doing that. Goes on without the screen it was on.
     */
    fun apply(episodeIds: Collection<Long>, isToEncrypt: Boolean?) {
        scope.launch { if (isToEncrypt == null) stop(episodeIds) else choose(episodeIds, isToEncrypt) }
    }

    /** [apply], to all episodes of the entries in [animeIds]. */
    fun applyToEntries(animeIds: Collection<Long>, isToEncrypt: Boolean?) {
        scope.launch { if (isToEncrypt == null) stopAll(animeIds) else chooseAll(animeIds, isToEncrypt) }
    }

    // AM (LOCAL_NAMES)
    /** [apply], to all there is in the local source. */
    fun applyToLocal(isToEncrypt: Boolean) {
        scope.launch {
            val ids = withContext(Dispatchers.IO) { animeRepository.getAllBySourceId(LocalSource.ID).map { it.id } }
            chooseAll(ids, isToEncrypt)
        }
    }

    /** Asks for the pass key first if it takes that, and does nothing if there is none given. */
    private suspend fun choose(episodeIds: Collection<Long>, isToEncrypt: Boolean) {
        if (!isAvailable || episodeIds.isEmpty() || !vault.awaitOpen()) return
        val ids = if (isToEncrypt) episodeIds else withContext(Dispatchers.IO) { readable(episodeIds) }
        change { chosen -> chosen + ids.associateWith { isToEncrypt } }
    }

    /** Those with a file there is a key to, having asked for others' until the user does not know one. */
    private suspend fun readable(episodeIds: Collection<Long>): List<Long> {
        var mayAsk = true
        return episodeIds.filter { id ->
            val episode = episodeRepository.getEpisodeById(id) ?: return@filter false
            val anime = animeRepository.getAnimeById(episode.animeId)
            val file = if (anime.source == LocalSource.ID) {
                localFiles.fileOf(episode.url)
            } else {
                registry.snapshot.locate(anime.source, episode.url)?.let(provider::resolve)
            }
            if (file == null || !VaultFiles.isEncrypted(file)) return@filter false
            vaultFiles.awaitReadable(file.uri, episode.name, isDownload = true, mayAsk = mayAsk)
                .also { if (!it) mayAsk = false }
        }
    }

    fun stopEverything() = change { emptyMap() }

    /** One that has begun is left as it was. */
    private fun stop(episodeIds: Collection<Long>) = change { it - episodeIds.toSet() }

    private suspend fun stopAll(animeIds: Collection<Long>) =
        withContext(Dispatchers.IO) { stop(statesIn(animeIds).keys) }

    // AM (KEYS_SET_ASIDE)
    /** How many of [chosen] there are, which can be a moment behind. */
    internal val left: Int get() = preferences.vaultChosen.get().size

    /** The first there is that [isReady], by its [noteOf]. */
    internal fun next(isReady: (String) -> Boolean = { true }): Pair<Long, Boolean>? =
        read(preferences.vaultChosen.get()).entries
            .firstOrNull { (id, isToEncrypt) -> isReady(noteOf(id, isToEncrypt)) }?.toPair()

    /** Not if the user has chosen the other way since. */
    internal fun done(episodeId: Long, isToEncrypt: Boolean) =
        change { if (it[episodeId] == isToEncrypt) it - episodeId else it }

    @Synchronized
    private fun change(transform: (Map<Long, Boolean>) -> Map<Long, Boolean>) {
        val before = read(preferences.vaultChosen.get())
        val after = transform(before)
        if (after == before) return
        preferences.vaultChosen.set(after.mapTo(HashSet()) { (id, isToEncrypt) -> noteOf(id, isToEncrypt) })
    }

    internal fun noteOf(episodeId: Long, isToEncrypt: Boolean): String = "$episodeId:$isToEncrypt"

    private fun read(chosen: Set<String>): Map<Long, Boolean> =
        chosen.associate { it.substringBefore(':').toLong() to it.substringAfter(':').toBoolean() }
}
// <-- AM (ENCRYPT_ONE)
