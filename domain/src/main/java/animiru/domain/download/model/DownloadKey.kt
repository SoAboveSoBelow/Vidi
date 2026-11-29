// AM (DOWNLOAD_REGISTRY) -->
package animiru.domain.download.model

/**
 * The stored identity of a url a source hands out - an entry's or an episode's.
 *
 * What identifies a download: an episode's url within its source, which is the
 * same on every install and does not change when a title or a name does. Kept
 * as this hash rather than the url because equality is all that is ever asked
 * of it, and both the download registry in the downloads folder and the trash
 * rows in the database store it.
 *
 * FNV-1a over the url's UTF-16 units, 64 bits. Defined here rather than
 * borrowed from the platform because it is written down and has to come out
 * the same on every install and every version; over characters rather than
 * encoded bytes so a lookup allocates nothing. Never change it: every stored
 * key would stop matching.
 */
object DownloadKey {

    fun of(url: String): Long {
        var hash = -0x340d631b7bdddcdbL // 0xcbf29ce484222325, the FNV-1a 64 offset basis
        for (c in url) {
            hash = hash xor c.code.toLong()
            hash *= 0x100000001b3L
        }
        return hash
    }
}
// <-- AM (DOWNLOAD_REGISTRY)
