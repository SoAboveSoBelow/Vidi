// AM (ENCRYPTED_DOWNLOADS) -->
package eu.kanade.tachiyomi.data.download

import android.content.Context
import android.net.Uri
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.Level
import com.hippo.unifile.UniFile
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.data.coil.VideoFrameReader
import eu.kanade.tachiyomi.data.vault.AgeFile
import eu.kanade.tachiyomi.data.vault.EncryptedDownload
import eu.kanade.tachiyomi.data.vault.EpisodeDetails
import eu.kanade.tachiyomi.data.vault.ScratchCipher
import eu.kanade.tachiyomi.data.vault.VaultFiles
import eu.kanade.tachiyomi.util.storage.toFFmpegString
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Makes one encrypted file of a video, and of its audio where that is apart, with what it
 * is and a picture of it inside. For a download that has just finished, and for one that
 * was there before.
 */
@Inject
@SingleIn(AppScope::class)
class DownloadEncrypter(
    private val context: Context,
    private val vaultFiles: VaultFiles,
) {

    /** A file to go in, and what it is written with if it is a scratch file. */
    class Input(val file: UniFile, val cipher: ScratchCipher?)

    private val workNamesInUse: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** To be followed by [end], whatever comes of it. */
    fun begin(encrypted: EncryptedDownload) {
        workNamesInUse += encrypted.name
    }

    // AM (ENCRYPT_ONE) -->
    /**
     * Has [write] fill a file in [dir] under a name not yet final, that [sweepLeftovers] knows
     * for one of its own. Null if it says it did not, and there is nothing left of it then.
     */
    internal suspend fun workOn(dir: UniFile, name: String, write: suspend (UniFile) -> Boolean): UniFile? {
        workNamesInUse += name
        var isDone = false
        try {
            sweepLeftovers(dir)
            val file = dir.createFile(name + ENCRYPTING_SUFFIX) ?: throw IOException("Could not create a file")
            isDone = write(file)
            return file.takeIf { isDone }
        } finally {
            if (!isDone) dir.findFile(name + ENCRYPTING_SUFFIX)?.delete()
            workNamesInUse -= name
        }
    }

    /** As [encrypt], but of one file as it is. */
    internal suspend fun encryptAsItIs(
        encrypted: EncryptedDownload,
        file: UniFile,
        dir: UniFile,
        onBytes: (Long) -> Unit,
    ): UniFile? {
        try {
            return workOn(dir, encrypted.name) { target ->
                vaultFiles.encryptAsItIs(target, encrypted, file, thumbnailOf(file.uri), onBytes)
                true
            }
        } finally {
            encrypted.keys.wipe()
        }
    }

    /** The file is worth having without its picture. */
    private suspend fun thumbnailOf(video: Uri): ByteArray? = try {
        videoFrameReader.read(video)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        logcat(LogPriority.WARN, e) { "ENCRYPTED_DOWNLOADS no thumbnail" }
        null
    }
    // <-- AM (ENCRYPT_ONE)

    /** Clears up after [encrypted] in [animeDir]. */
    fun end(encrypted: EncryptedDownload, animeDir: UniFile, isDone: Boolean) {
        vaultFiles.forget(encrypted.ciphers)
        encrypted.keys.wipe()
        if (!isDone) {
            animeDir.findFile(encrypted.name + Downloader.TMP_DIR_SUFFIX)?.delete()
            animeDir.findFile(encrypted.name + ENCRYPTING_SUFFIX)?.delete()
        }
        workNamesInUse -= encrypted.name
    }

    /**
     * Deletes what was left in [animeDir] by one that was cut short, other than those still
     * going. The folder can also hold downloads that are not encrypted, which are never
     * worked on under such a name.
     */
    fun sweepLeftovers(animeDir: UniFile) {
        animeDir.listFiles().orEmpty().forEach { file ->
            val name = file.name.orEmpty()
            val workName = when {
                name.endsWith(Downloader.TMP_DIR_SUFFIX) -> name.removeSuffix(Downloader.TMP_DIR_SUFFIX)
                name.endsWith(ENCRYPTING_SUFFIX) -> name.removeSuffix(ENCRYPTING_SUFFIX)
                else -> return@forEach
            }
            if (VaultFiles.isHidden(workName) && workName !in workNamesInUse) file.delete()
        }
    }

    /**
     * Writes [video] and [audio] as one encrypted file in [animeDir], under a name not yet
     * final, by way of [tmpDir]. [onMuxed] is when they are not needed any more, should
     * there be no need for them otherwise. With [isOnlyCopy] they are not to be given up for
     * less than all of what they are: ffmpeg can stop early and say that it is done.
     * [onBytes] is told of all that is gone through, which is three times the video.
     */
    suspend fun encrypt(
        encrypted: EncryptedDownload,
        video: Input,
        audio: Input?,
        details: EpisodeDetails,
        animeDir: UniFile,
        tmpDir: UniFile,
        isOnlyCopy: Boolean = false,
        onMuxed: () -> Unit = {},
        // AM (ENCRYPT_ONE)
        onBytes: (Long) -> Unit = {},
    ): UniFile {
        val thumbnail = thumbnailOf(addressOf(video))
        val cover = thumbnail?.let { bytes ->
            val cipher = encrypted.newCipher()
            Input(scratchFile(tmpDir, "cover"), cipher).also { vaultFiles.writeScratch(it.file, cipher, bytes) }
        }
        val cipher = encrypted.newCipher()
        val whole = Input(scratchFile(tmpDir, "whole"), cipher)
        runMux(
            vaultFiles.muxArguments(
                video = video.file to video.cipher,
                videoPath = pathOf(video),
                audioPath = audio?.let(::pathOf),
                coverPath = cover?.let(::pathOf),
                details = details,
                output = pathOf(whole),
            ),
            onBytes,
        )
        if (isOnlyCopy) {
            val expected = listOfNotNull(video, audio).maxOf { lengthOf(it) }
            val length = lengthOf(whole)
            if (abs(length - expected) > maxOf(MAX_LENGTH_OFF, expected * 0.01)) {
                throw IOException("It came to $length s of $expected s")
            }
        }
        onMuxed()

        val target = animeDir.createFile(encrypted.name + ENCRYPTING_SUFFIX)
            ?: throw IOException("Could not create the encrypted file")
        vaultFiles.encrypt(target, encrypted, whole.file to cipher, thumbnail, onBytes)
        return target
    }

    private suspend fun lengthOf(input: Input): Double =
        probeDuration(pathOf(input))?.toDouble() ?: throw IOException("Could not tell how long it is")

    private fun scratchFile(tmpDir: UniFile, name: String): UniFile =
        tmpDir.createFile("$name.scratch") ?: throw IOException("Could not create a scratch file")

    private fun addressOf(input: Input): Uri =
        input.cipher?.let { vaultFiles.scratchAddress(input.file, it) } ?: input.file.uri

    private fun pathOf(input: Input): String =
        if (input.cipher != null) addressOf(input).toFFmpegString(context) else input.file.toFFmpegString(context)

    private suspend fun runMux(
        arguments: Array<String>,
        // AM (ENCRYPT_ONE)
        onBytes: (Long) -> Unit,
    ) = suspendCancellableCoroutine { continuation ->
        var written = 0L
        val stopped = AtomicReference<EncryptionChoices.Stopped>()
        val session = FFmpegKit.executeWithArgumentsAsync(
            arguments,
            {
                // AM (ENCRYPT_ONE)
                if (stopped.get() != null) {
                    continuation.resumeWithException(stopped.get())
                } else if (it.returnCode.isValueSuccess) {
                    continuation.resume(Unit)
                } else {
                    continuation.resumeWithException(IOException("Error in ffmpeg: " + it.output))
                }
            },
            { log ->
                if (log.level <= Level.AV_LOG_WARNING) {
                    log.message?.let { logcat(LogPriority.WARN) { it } }
                }
            },
            { statistics ->
                // AM (ENCRYPT_ONE): how much there is of it by now.
                val size = statistics.size.toLong()
                if (size > written && stopped.get() == null) {
                    try {
                        onBytes(size - written)
                    } catch (e: EncryptionChoices.Stopped) {
                        stopped.set(e)
                        FFmpegKit.cancel(statistics.sessionId)
                    }
                    written = size
                }
            },
        )
        continuation.invokeOnCancellation { session.cancel() }
    }

    private val videoFrameReader = VideoFrameReader(context)

    private companion object {
        /** In seconds: containers differ in what they count as the end. */
        const val MAX_LENGTH_OFF = 2.0
        const val ENCRYPTING_SUFFIX = ".${AgeFile.EXTENSION}.tmp"
    }
}
// <-- AM (ENCRYPTED_DOWNLOADS)
