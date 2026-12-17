// AM (KOMIKKU_BROWSE) -->
package eu.kanade.tachiyomi.data.backup.models

import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoNumber

/**
 * A feed row. The saved search it shows travels with it, because a saved search's id is only
 * meaningful on the device it was made on; restore finds (or adds) the same search and points
 * the row at that. Rows are backed up in feed order, which restore keeps.
 */
@Serializable
class BackupFeed(
    @ProtoNumber(1) val source: Long = 0,
    @ProtoNumber(2) val global: Boolean = true,
    @ProtoNumber(3) val savedSearch: BackupSavedSearch? = null,
)
// <-- AM (KOMIKKU_BROWSE)
