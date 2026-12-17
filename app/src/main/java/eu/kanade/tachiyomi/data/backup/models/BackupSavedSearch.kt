// AM (KOMIKKU_BROWSE) -->
package eu.kanade.tachiyomi.data.backup.models

import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoNumber
import tachiyomi.domain.source.model.SavedSearch

/**
 * A saved source search. Backed up with the source settings, which it belongs to; a feed-only one
 * is backed up only inside the feed row it belongs to.
 */
@Serializable
class BackupSavedSearch(
    @ProtoNumber(1) val name: String,
    @ProtoNumber(2) val query: String = "",
    @ProtoNumber(3) val filtersJson: String = "",
    @ProtoNumber(4) val source: Long = 0,
    @ProtoNumber(5) val feedOnly: Boolean = false,
)

val backupSavedSearchMapper = { search: SavedSearch ->
    BackupSavedSearch(
        name = search.name,
        query = search.query.orEmpty(),
        filtersJson = search.filtersJson.orEmpty(),
        source = search.source,
        feedOnly = search.feedOnly,
    )
}
// <-- AM (KOMIKKU_BROWSE)
