// AM (A_A_WHAT_QUALITY_IS_ON_DISK_IS_PART_OF_THE_RECORD) -->
package eu.kanade.tachiyomi.data.download

import android.content.Context
import android.media.MediaMetadataRetriever
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.data.media.RenditionTimeline
import kotlinx.coroutines.CancellationException
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat

/**
 * What quality a downloaded file actually is, read from the file.
 *
 * The label a download is recorded with comes from the source - what it called
 * the rendition when it was fetched - and there are two cases that label cannot
 * cover. A copy downloaded before the label was kept has none, and a copy the
 * index adopted off the disk has none either, because adoption matches folder
 * and episode names and never opens anything. Both read back as "not known",
 * which is honest and useless.
 *
 * This answers for those. It also answers more truthfully than the label does:
 * the label is what a source called a rendition, and a source that mislabels
 * one is not corrected by anything downstream, while the container says what
 * was actually written.
 *
 * NOT ScrollerAspectProbe, which does the same read for a different question.
 * That one lives in the browse feed's package, takes a url with headers and an
 * http client, and answers with a width-over-height ratio for sizing a card.
 * This takes a file and answers with a quality. Sharing an implementation would
 * mean one of them carrying arguments it has no use for.
 */
object DownloadQualityProbe {

    /**
     * The quality label for [file], spelled the way a source would spell it, or
     * null where the container says nothing readable.
     *
     * AM (A_A_A_QUALITY_IS_A_RUNG_NOT_A_PIXEL_COUNT): the frame is handed whole
     * to RenditionTimeline.qualityLabelOf, which snaps it onto the ladder
     * sources publish on. Reading a dimension off it here and calling that the
     * quality is what produced labels like 804p and 1072p - one per crop, which
     * is no use to anything choosing a quality or filtering by one.
     *
     * Rotation is not read, and does not need to be: the snap compares areas,
     * and a 90 degree swap leaves the area alone.
     */
    fun label(context: Context, file: UniFile): String? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, file.uri)
            val width = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                ?.toIntOrNull()
                ?: return null
            val height = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                ?.toIntOrNull()
                ?: return null
            RenditionTimeline.qualityLabelOf(width, height)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // A file the platform cannot open is not an error worth surfacing -
            // it is one download that stays unlabelled.
            logcat(LogPriority.VERBOSE, e) { "Download quality probe failed for ${file.name}" }
            null
        } finally {
            try {
                retriever.release()
            } catch (_: Exception) {
            }
        }
    }
}
// <-- AM (A_A_WHAT_QUALITY_IS_ON_DISK_IS_PART_OF_THE_RECORD)
