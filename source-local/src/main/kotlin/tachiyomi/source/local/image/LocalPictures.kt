// AM (ENCRYPT_ONE) -->
package tachiyomi.source.local.image

import com.hippo.unifile.UniFile
import java.io.InputStream

/**
 * Writes the pictures kept next to local videos. One of a video that is encrypted is as well,
 * as it shows what is in it.
 */
interface LocalPictures {

    /**
     * Writes [picture] to [directory] as [name], or in place of [existing]. It is for the
     * episode at [episodeUrl], or for all of the entry without one.
     */
    fun write(
        directory: UniFile,
        name: String,
        existing: UniFile?,
        episodeUrl: String?,
        picture: InputStream,
    ): UniFile
}
// <-- AM (ENCRYPT_ONE)
