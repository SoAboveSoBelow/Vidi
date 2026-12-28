package tachiyomi.data.source

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import eu.kanade.tachiyomi.network.SourceRequestBudget
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import tachiyomi.data.Database
import tachiyomi.data.subscribeToList
import tachiyomi.domain.anime.interactor.NetworkToLocalAnime
import tachiyomi.domain.source.model.StubSource
import tachiyomi.domain.source.repository.SourceCoverageRepository
import tachiyomi.domain.source.repository.SourcePagingSource
import tachiyomi.domain.source.repository.SourceRepository
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.source.model.Source as DomainSource

@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class SourceRepositoryImpl(
    private val sourceManager: SourceManager,
    private val database: Database,
    private val networkToLocalAnime: NetworkToLocalAnime,
    // AM (A_BROWSE_HAS_A_REQUEST_BUDGET)
    private val requestBudget: SourceRequestBudget,
    // AM (A_COVERAGE_IS_OBSERVED_NOT_INFERRED)
    private val coverage: SourceCoverageRepository,
) : SourceRepository {

    override fun getSources(): Flow<List<DomainSource>> {
        return sourceManager.sources.map { sources ->
            sources.map {
                mapSourceToDomainSource(it).copy(
                    supportsLatest = it.supportsLatest,
                )
            }
        }
    }

    override fun getOnlineSources(): Flow<List<DomainSource>> {
        return sourceManager.sources.map { sources ->
            sources
                .filterIsInstance<AnimeHttpSource>()
                .map(::mapSourceToDomainSource)
        }
    }

    // AM (MERGED_SOURCES)
    override fun getSourcesWithLibraryCount(): Flow<List<Pair<DomainSource, Long>>> {
        val sourceIdWithLibraryCountFlow = database.animesQueries
            .getSourceIdWithLibraryCount()
            .subscribeToList()

        return combine(sourceIdWithLibraryCountFlow, sourceManager.sources) { sourceIdWithLibraryCount, _ ->
            sourceIdWithLibraryCount
        }
            .map {
                it.map { (sourceId, count) ->
                    val source = sourceManager.getOrStub(sourceId)
                    val domainSource = mapSourceToDomainSource(source).copy(
                        isStub = source is StubSource,
                    )
                    domainSource to count
                }
            }
    }

    override fun search(
        sourceId: Long,
        query: String,
        filterList: AnimeFilterList,
        listingKey: String?,
        skipCovered: () -> Boolean,
        coveredFraction: () -> Float,
        currentEntry: () -> Long?,
        noteViewedAtLoad: (Set<Long>) -> Unit,
        // AM (BROWSE_PAGE_COUNTER)
        notePageLoaded: (page: Long, ids: List<Long>) -> Unit,
    ): SourcePagingSource {
        return SourceSearchPagingSource(
            sourceManager.getOrStub(sourceId),
            query,
            filterList,
            networkToLocalAnime,
            requestBudget,
            coverage,
            listingKey,
            skipCovered,
            coveredFraction,
            currentEntry,
            noteViewedAtLoad,
            // AM (BROWSE_PAGE_COUNTER)
            notePageLoaded,
        )
    }

    override fun getPopular(
        sourceId: Long,
        listingKey: String?,
        skipCovered: () -> Boolean,
        coveredFraction: () -> Float,
        currentEntry: () -> Long?,
        noteViewedAtLoad: (Set<Long>) -> Unit,
        // AM (BROWSE_PAGE_COUNTER)
        notePageLoaded: (page: Long, ids: List<Long>) -> Unit,
    ): SourcePagingSource {
        return SourcePopularPagingSource(
            sourceManager.getOrStub(sourceId),
            networkToLocalAnime,
            requestBudget,
            coverage,
            listingKey,
            skipCovered,
            coveredFraction,
            currentEntry,
            noteViewedAtLoad,
            // AM (BROWSE_PAGE_COUNTER)
            notePageLoaded,
        )
    }

    override fun getLatest(
        sourceId: Long,
        listingKey: String?,
        skipCovered: () -> Boolean,
        coveredFraction: () -> Float,
        currentEntry: () -> Long?,
        noteViewedAtLoad: (Set<Long>) -> Unit,
        // AM (BROWSE_PAGE_COUNTER)
        notePageLoaded: (page: Long, ids: List<Long>) -> Unit,
    ): SourcePagingSource {
        return SourceLatestPagingSource(
            sourceManager.getOrStub(sourceId),
            networkToLocalAnime,
            requestBudget,
            coverage,
            listingKey,
            skipCovered,
            coveredFraction,
            currentEntry,
            noteViewedAtLoad,
            // AM (BROWSE_PAGE_COUNTER)
            notePageLoaded,
        )
    }
}

fun mapSourceToDomainSource(source: AnimeSource): DomainSource = DomainSource(
    id = source.id,
    lang = source.lang,
    name = source.name,
    supportsLatest = false,
    isStub = false,
)
