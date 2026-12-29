// AM (LOCAL_NAMES) -->
package tachiyomi.source.local.io

import com.hippo.unifile.UniFile

/**
 * What the files and folders of the local source are called that have a random name on storage,
 * so that it does not say what is in them.
 *
 * Everything goes by the name on storage, urls included. Only what is shown, and what is looked
 * for by name, goes by this.
 */
interface LocalNames {

    /** What the file or folder called [fileName] is called where names are shown, if that is another. */
    fun realNameOf(fileName: String): String

    /** Whether [fileName] is a random one, with or without what it ends in. */
    fun isHidden(fileName: String): Boolean

    /**
     * Looks up in [directory] what it and its [children] are called, if any of that is not known.
     * It stays unknown while there is no key to that.
     */
    fun learn(directory: UniFile, children: List<UniFile> = emptyList())

    /** What the entry or episode that was at [url] is at now. */
    fun currentUrlOf(url: String): String

    companion object {
        /** Where a folder keeps them, encrypted as well. */
        const val FILE_NAME = ".names.age"
    }
}
// <-- AM (LOCAL_NAMES)
