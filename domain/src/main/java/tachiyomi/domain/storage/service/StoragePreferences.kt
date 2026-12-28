package tachiyomi.domain.storage.service

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.storage.FolderProvider

@Inject
@SingleIn(AppScope::class)
class StoragePreferences(
    folderProvider: FolderProvider,
    preferenceStore: PreferenceStore,
) {

    val baseStorageDirectory: Preference<String> = preferenceStore.getString(
        Preference.appStateKey("storage_dir"),
        folderProvider.path(),
    )

    // AM (EXTRA_LOCAL_FOLDERS) -->
    /**
     * Folders outside [baseStorageDirectory] whose contents the local source also
     * covers, as persisted SAF tree URIs.
     *
     * These come from a user granting a folder - see PlayerViewModel's folder
     * grant for an externally-opened video. A granted folder's videos become
     * ordinary local source entries, so the episode list, next/previous, resume
     * position and history are the existing ones rather than anything parallel.
     *
     * The grant itself is persisted with the system (takePersistableUriPermission);
     * this is the record of which granted folders the local source should scan.
     */
    val extraLocalFolders: Preference<Set<String>> = preferenceStore.getStringSet(
        "pref_extra_local_folders",
        emptySet(),
    )
    // <-- AM (EXTRA_LOCAL_FOLDERS)

    // AM (FILE_SIZE) -->
    val showEpisodeFileSize: Preference<Boolean> = preferenceStore.getBoolean("pref_show_downloaded_episode_size", true)
    // <-- AM (FILE_SIZE)

    // AM (THUMBNAIL_ON_DEMAND) -->
    /**
     * Disk allowance, in bytes, for thumbnails read out of local and downloaded
     * videos. Past it the ones used longest ago go, and are read again when drawn.
     * Zero keeps none on disk.
     */
    val videoFrameCacheMaxBytes: Preference<Long> = preferenceStore.getLong(
        "pref_video_frame_cache_max_bytes",
        50L * 1024 * 1024,
    )
    // <-- AM (THUMBNAIL_ON_DEMAND)
}
