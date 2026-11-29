// AM (TRASH) -->
package animiru.domain.trash.model

/**
 * Which tree a trashed directory lives in (see trashed_items.sq).
 *
 * Stored as an ordinal, so the declaration order is persisted - append only.
 */
enum class TrashRoot {
    /** The downloads directory: [TrashedItem.path] is `<source>/<entry>/<episode>`. */
    Downloads,

    /** The local source: [TrashedItem.path] is the entry's url. */
    Local,

    ;

    companion object {
        /** Decodes a stored ordinal, treating anything unrecognised as [Downloads]. */
        fun fromOrdinal(value: Long): TrashRoot = entries.getOrElse(value.toInt()) { Downloads }
    }
}

/**
 * One deleted thing that is still on the device.
 *
 * Self-sufficient by design: [title] and [size] are copied in at deletion time
 * rather than read back through [animeId], because the point of the row is to
 * outlive whatever the app otherwise knows about the content - including the
 * entry's own database row, which removing something from the library can
 * eventually take with it. A row whose ids point at nothing still names itself
 * in the list and still knows which directory to delete.
 */
data class TrashedItem(
    val id: Long,
    val root: TrashRoot,
    /**
     * The directory this row tags, relative to [root]. A local row's identity;
     * for a download row with an [episodeKey], only where its files are.
     */
    val path: String,
    val sourceId: Long,
    val animeId: Long,
    /** The episode a download row belongs to; null for a whole local entry. */
    val episodeId: Long?,
    /** The entry's title, as it was when this was deleted. */
    val title: String,
    /** The episode's name on a download row; null for a whole local entry. */
    val subtitle: String?,
    val thumbnailUrl: String?,
    /** Bytes measured at deletion time - nothing writes into the directory after. */
    val size: Long,
    val dateTrashed: Long,
    // AM (DOWNLOAD_REGISTRY)
    /**
     * The episode a download row tags, by [animiru.domain.download.model.DownloadKey]
     * of its url - with [sourceId], what the row is matched by. Null for a local
     * row, and for a superseded copy, which shares that identity with the live
     * download that replaced it and must not hide it.
     */
    val episodeKey: Long? = null,
) {

    /** Whether the whole entry is in the trash, rather than one episode of it. */
    val isWholeEntry: Boolean get() = episodeId == null
}
// AM (DOWNLOAD_REGISTRY)
/** What [animiru.domain.trash.service.TrashIndex] is built from: one row's handles. */
data class TrashHandle(
    val root: TrashRoot,
    val path: String,
    val sourceId: Long,
    val episodeKey: Long?,
)
// <-- AM (TRASH)
