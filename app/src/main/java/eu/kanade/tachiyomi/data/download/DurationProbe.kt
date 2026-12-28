package eu.kanade.tachiyomi.data.download

import com.arthenica.ffmpegkit.AbstractSession
import com.arthenica.ffmpegkit.FFprobeKit
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** How long [videoUrl] is in seconds, as ffmpeg takes it, or null where it does not say. */
internal suspend fun probeDuration(videoUrl: String, headerOptions: String = ""): Float? {
    // AM (A_PROBE_SAYS_WHY) -->
    // Through ffmpeg-kit's media information session, which reads ffprobe's
    // JSON from the session itself, rather than ffprobe's -o into a file.
    //
    // -o is what failed. ffmpeg-kit runs each async probe on one of a fixed
    // pool of threads and resets ffprobe's per-thread globals at the start
    // of every run, but output_filename is not among them (fftools_ffprobe.c,
    // ffprobe_execute's reset block, jmir1/ffmpeg-kit 1.18). So the first
    // probe on each pool thread worked and every later one on that thread
    // refused its -o - "provided as output filename, but '...' was already
    // specified", the '...' being a pointer into the previous run's freed
    // arguments. Which probes failed depended only on which thread they
    // landed on: early downloads worked, later ones failed on every retry,
    // and under -v quiet they failed with no reason at all.
    //
    // Errors only: the reason a probe fails is thrown with it, and the JSON
    // is read from the session's stderr-level output, which -v error leaves
    // as the only thing there.
    val command = listOf(
        headerOptions,
        "-v error -hide_banner -print_format json -show_format",
        "-i \"$videoUrl\"",
    ).joinToString(" ")

    return suspendCancellableCoroutine<String?> { continuation ->
        val session = FFprobeKit.getMediaInformationFromCommandAsync(
            command,
            {
                if (it.returnCode.isValueSuccess) {
                    continuation.resume(it.mediaInformation?.duration)
                } else {
                    val reason = it.output?.trim().orEmpty().ifEmpty { "return code ${it.returnCode}" }
                    continuation.resumeWithException(Exception("Duration probe failed: $reason"))
                }
            },
            null,
            AbstractSession.DEFAULT_TIMEOUT_FOR_ASYNCHRONOUS_MESSAGES_IN_TRANSMIT,
        )
        continuation.invokeOnCancellation { session.cancel() }
    }?.toFloatOrNull()
    // <-- AM (A_PROBE_SAYS_WHY)
}
