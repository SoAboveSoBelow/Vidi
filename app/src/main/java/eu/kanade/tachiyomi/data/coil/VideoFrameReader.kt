// AM (THUMBNAIL_ON_DEMAND) -->
package eu.kanade.tachiyomi.data.coil

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.FFprobeKit
import eu.kanade.tachiyomi.util.storage.toFFmpegString
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.coroutines.resume
import kotlin.math.roundToInt

/** Reads the frame halfway through a video, as a JPEG small enough to keep. */
class VideoFrameReader(private val context: Context) {

    /** Null where nothing here can read [video]. */
    suspend fun read(video: Uri): ByteArray? {
        return platformFrame(video) ?: run {
            currentCoroutineContext().ensureActive()
            ffmpegFrame(video)
        }
    }

    /** The platform's own reader: in-process, and seeks straight to the frame. */
    private fun platformFrame(video: Uri): ByteArray? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, video)
            val durationMs = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()
                ?: 0L
            val middleUs = durationMs * 1000L / 2L
            val bitmap = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                retriever.getScaledFrameAtTime(
                    middleUs,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                    MAX_SIDE_PX,
                    MAX_SIDE_PX,
                )
            } else {
                retriever.getFrameAtTime(middleUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)?.let(::scaleDown)
            }
            bitmap?.let(::encode)
        } catch (e: Exception) {
            // A container or codec the platform does not read; ffmpeg gets it.
            logcat(LogPriority.VERBOSE, e) { "Platform could not read a frame of $video" }
            null
        } finally {
            try {
                retriever.release()
            } catch (_: Exception) {
            }
        }
    }

    private fun scaleDown(bitmap: Bitmap): Bitmap {
        val scale = MAX_SIDE_PX.toFloat() / maxOf(bitmap.width, bitmap.height)
        if (scale >= 1f) return bitmap
        return Bitmap.createScaledBitmap(
            bitmap,
            (bitmap.width * scale).roundToInt().coerceAtLeast(1),
            (bitmap.height * scale).roundToInt().coerceAtLeast(1),
            true,
        )
    }

    private fun encode(bitmap: Bitmap): ByteArray? {
        val output = ByteArrayOutputStream()
        if (!bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, output)) return null
        return output.toByteArray()
    }

    /** For what the platform cannot open: the containers and codecs ffmpeg adds. */
    private suspend fun ffmpegFrame(video: Uri): ByteArray? {
        val directory = File(context.cacheDir, SCRATCH_DIR).apply { mkdirs() }
        val output = File.createTempFile("frame_", ".jpg", directory)
        try {
            val durationSeconds = FFprobeKit.execute(
                "-v error -show_entries format=duration -of default=noprint_wrappers=1:nokey=1 " +
                    "\"${video.toFFmpegString(context)}\"",
            ).allLogsAsString.trim().toFloatOrNull() ?: 0f
            currentCoroutineContext().ensureActive()

            val command = "-ss ${durationSeconds.toInt() / 2} -i \"${video.toFFmpegString(context)}\" " +
                "-frames:v 1 -vf scale=$MAX_SIDE_PX:$MAX_SIDE_PX:force_original_aspect_ratio=decrease " +
                "-update true \"${output.path}\" -y"
            suspendCancellableCoroutine<Unit> { continuation ->
                val session = FFmpegKit.executeAsync(command) { continuation.resume(Unit) }
                continuation.invokeOnCancellation { session.cancel() }
            }
            return output.takeIf { it.length() > 0L }?.readBytes()
        } finally {
            output.delete()
        }
    }

    private companion object {
        /** Enough for a full-width card; a row draws it at well under half that. */
        const val MAX_SIDE_PX = 960
        const val JPEG_QUALITY = 80
        const val SCRATCH_DIR = "video_frame_scratch"
    }
}
// <-- AM (THUMBNAIL_ON_DEMAND)
