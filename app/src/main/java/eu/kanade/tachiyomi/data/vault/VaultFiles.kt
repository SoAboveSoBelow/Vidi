// AM (ENCRYPTED_DOWNLOADS) -->
package eu.kanade.tachiyomi.data.vault

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.os.storage.StorageManager
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import androidx.core.content.getSystemService
import com.hippo.unifile.UniFile
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.security.DigestInputStream
import java.security.MessageDigest
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import java.io.EOFException
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.SequenceInputStream
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** What a downloaded episode is, kept as a tag of its own MKV. */
@Serializable
class EpisodeDetails(
    val sourceId: Long,
    val sourceName: String,
    val animeTitle: String,
    val animeUrl: String,
    val episodeName: String,
    val episodeNumber: Double,
    val episodeUrl: String,
    val scanlator: String?,
    val quality: String,
    /** Stored from two streams that are to be played as two: see Downloader's SEPARATE_AUDIO_DOWNLOAD. */
    val separateAudio: Boolean = false,
)

/**
 * Encrypted files as everything else in the app sees them: content addresses, which
 * the player, the feed, ffmpeg and the platform's own readers all open already.
 *
 * So there is one place that decrypts, [VaultProvider], and nothing that plays or
 * reads a video knows whether it was encrypted.
 */
@Inject
@SingleIn(AppScope::class)
class VaultFiles(
    private val context: Context,
    private val vault: Vault,
) {

    private class Scratch(val file: Uri, val cipher: ScratchCipher)

    private val scratches = ConcurrentHashMap<String, Scratch>()

    private val authority = "${context.packageName}.vault"

    // --- Reading --------------------------------------------------------------

    enum class Part {
        Video,
        Audio,

        /** Everything in it, for what plays one file whatever is in it. */
        Whole,
    }

    /** The address [part] of [file] can be read at, in the clear. */
    fun addressOf(file: UniFile, part: Part): Uri = addressOf(file.uri, part)

    private fun addressOf(file: Uri, part: Part): Uri = Uri.Builder()
        .scheme("content")
        .authority(authority)
        .appendPath(part.name)
        .appendQueryParameter(FILE, file.toString())
        .build()

    // AM (OPEN_ENCRYPTED_FILE) -->
    /** The file that [address], one [addressOf] gave, is for. Null for any other. */
    fun fileAt(address: Uri): Uri? =
        address.takeIf { it.scheme == "content" && it.authority == authority }?.getQueryParameter(FILE)
            // AM (LOCAL_NAMES)
            ?.let { nowAt(Uri.parse(it)) }

    /** What another app has just opened with Vidi, and Vidi may not be let open again. */
    @Volatile
    private var handedOver: Pair<String, ParcelFileDescriptor>? = null

    /**
     * The address to play [file] at, from another app, or null if it is not encrypted. Goes
     * by what is in it: a name can be anything by the time it gets here.
     *
     * Vidi is let read it for as long as the activity it was sent to is there, which is over
     * before a password has been entered. So it is opened here, and that is kept.
     */
    fun takeOver(file: Uri): Uri? {
        val descriptor = try {
            context.contentResolver.openFileDescriptor(file, "r") ?: return null
        } catch (e: Exception) {
            logcat(LogPriority.INFO, e) { "OPEN_ENCRYPTED_FILE could not open it" }
            return null
        }
        val isEncrypted = try {
            PositionedChannel(descriptor).use(AgeFile::isOne)
        } catch (e: IOException) {
            // A pipe, say, which nothing can be played from the middle of.
            logcat(LogPriority.INFO, e) { "OPEN_ENCRYPTED_FILE could not look into it" }
            false
        }
        if (!isEncrypted) {
            descriptor.close()
            return null
        }
        val replaced = handedOver
        handedOver = file.toString() to descriptor
        replaced?.second?.close()
        return addressOf(file, Part.Whole)
    }

    /** The descriptor kept by [takeOver], for finding out where the file is. Not to be closed. */
    fun descriptorHandedOver(file: Uri): Int? = handedOver?.takeIf { it.first == file.toString() }?.second?.fd
    // <-- AM (OPEN_ENCRYPTED_FILE)

    /** Whether [file] is to be played as a video and an audio. False if it cannot be opened now. */
    fun hasSeparateAudio(file: UniFile): Boolean = try {
        contentsOf(file.uri)?.use { detailsIn(it)?.separateAudio } ?: false
    } catch (e: Exception) {
        logcat(LogPriority.WARN, e) { "ENCRYPTED_DOWNLOADS could not read the details" }
        false
    }

    /**
     * Whether [file] can be opened, having asked for whatever that takes if [mayAsk]. See
     * [Vault.awaitKeyTo].
     */
    suspend fun awaitReadable(file: Uri, name: String, isDownload: Boolean, mayAsk: Boolean): Boolean =
        headerOf(file)?.let { vault.awaitKeyTo(it, name, isDownload, mayAsk) } == true

    /** Whether no password opens [file], because it was made to be opened with something else. */
    fun needsMoreThanPassword(file: Uri): Boolean = headerOf(file)?.let { !it.hasPassword } == true

    /** What Vidi noted in [file] when it was made, or null if it did not make it or cannot open it now. */
    fun detailsOf(file: UniFile): EpisodeDetails? = detailsOf(file.uri)

    fun detailsOf(file: Uri): EpisodeDetails? = contentsOf(file)?.use(::detailsIn)

    fun keepForPlayback(file: UniFile) {
        headerOf(file)?.let(vault::keepForPlayback)
    }

    /**
     * The picture stored with [file], or null where there is none or the vault is closed.
     *
     * A copy of each is kept on this phone, encrypted with a key that opens it and
     * nothing else: a list shows many at once, and opening every one's video for its
     * picture is what the master key is sealed to avoid.
     */
    fun thumbnailOf(file: UniFile): ByteArray? = pictureOf(file, ::coverIn)

    // AM (ENCRYPT_ONE) -->
    /**
     * The picture at [address], or null if it is not encrypted. Throws if it cannot be opened
     * now. [address] can be from before it was encrypted, or decrypted.
     */
    fun pictureAt(address: Uri): ByteArray? {
        val current = currentAddressOf(address)
        val file = fileAt(current)
            ?: current.takeIf { it.lastPathSegment.orEmpty().endsWith(".${AgeFile.EXTENSION}") }
            ?: return null
        decrypted[file.toString()]?.let { (now, _) ->
            return ParcelFileDescriptor.AutoCloseInputStream(descriptorOf(now, "r")).use { it.readBytes() }
        }
        return UniFile.fromUri(context, file)?.let { pictureOf(it, ::allOf) }
            ?: throw IOException("The vault is closed, or there is no picture at $file")
    }

    private fun allOf(file: UniFile): ByteArray? = contentsOf(file.uri)?.use { contents ->
        val bytes = ByteBuffer.allocate(Math.toIntExact(contents.size()))
        contents.position(0)
        while (bytes.hasRemaining()) if (contents.read(bytes) < 0) throw EOFException()
        bytes.array()
    }
    // <-- AM (ENCRYPT_ONE)

    private fun pictureOf(file: UniFile, coverIn: (UniFile) -> ByteArray?): ByteArray? = try {
        channelOf(file.uri).use(AgeFile::read).let { age ->
            val key = vault.detailsKey(age) ?: return@let coverIn(file)
            erasing(key) {
                val copy = coverFileOf(age.position)
                copy.takeIf { it.exists() }?.readBytes()?.let { unseal(key, it) }
                    ?: coverIn(file)?.also { keepCover(copy, key, it) }
            }
        }
    } catch (e: Exception) {
        logcat(LogPriority.WARN, e) { "ENCRYPTED_DOWNLOADS could not read a thumbnail" }
        null
    }

    private fun coverIn(file: UniFile): ByteArray? = contentsOf(file.uri)?.use { contents ->
        val video = Matroska.read(contents)
        video.attachments.firstOrNull { it.name == COVER_NAME }?.let { video.read(contents, it) }
    }

    private fun coverFileOf(position: KeyPosition): File =
        File(coverDir, position.toByteArray().joinToString("") { "%02x".format(it) })

    /** By way of another name, so that one cut short is never read as whole. */
    private fun keepCover(copy: File, key: ByteArray, cover: ByteArray) {
        coverDir.mkdirs()
        val part = File.createTempFile("cover", null, coverDir)
        part.writeBytes(seal(key, cover))
        if (!part.renameTo(copy)) part.delete()
    }

    private val coverDir = File(context.cacheDir, "encrypted_covers")

    private fun detailsIn(video: Matroska): EpisodeDetails? = video.tag(DETAILS_TAG)?.let(json::decodeFromString)

    /** Null for what Vidi did not make, which can be anything. */
    private fun detailsIn(contents: SeekableByteChannel): EpisodeDetails? = try {
        detailsIn(Matroska.read(contents))
    } catch (e: IOException) {
        logcat(LogPriority.INFO) { "ENCRYPTED_DOWNLOADS not a video of Vidi's: ${e.message}" }
        null
    }

    /** [file] decrypted, or null if there is no key to it now. */
    private fun contentsOf(file: Uri, onDamage: (() -> Unit)? = null): SeekableByteChannel? {
        val channel = channelOf(file)
        return try {
            val age = AgeFile.read(channel)
            val contents = vault.contentKey(age)?.let { key -> erasing(key) { age.open(channel, key, onDamage) } }
            if (contents == null) channel.close()
            contents
        } catch (e: Throwable) {
            channel.close()
            throw e
        }
    }

    /** Runs [block] and erases [key], which what decrypts with it has copied by then. */
    private inline fun <T> erasing(key: ByteArray, block: () -> T): T = try {
        block()
    } finally {
        key.fill(0)
    }

    internal fun headerOf(file: UniFile): AgeFile? = headerOf(file.uri)

    private fun headerOf(file: Uri): AgeFile? = try {
        channelOf(file).use(AgeFile::read)
    } catch (e: Exception) {
        logcat(LogPriority.WARN, e) { "ENCRYPTED_DOWNLOADS could not read a header" }
        null
    }

    private fun channelOf(file: Uri): SeekableByteChannel =
        // AM (OPEN_ENCRYPTED_FILE)
        handedOver?.takeIf { it.first == file.toString() }?.let { PositionedChannel(it.second) }
            ?: ParcelFileDescriptor.AutoCloseInputStream(descriptorOf(file, "r")).channel

    private fun descriptorOf(file: Uri, mode: String): ParcelFileDescriptor {
        val descriptor = try {
            context.contentResolver.openFileDescriptor(file, mode)
        } catch (e: Exception) {
            // AM (LOCAL_NAMES): from before it was renamed.
            val now = nowAt(file)
            if (now == file) throw e
            context.contentResolver.openFileDescriptor(now, mode)
        }
        return descriptor ?: throw FileNotFoundException("Nothing at $file")
    }

    // AM (LOCAL_NAMES) -->
    /** Files that were renamed while Vidi is open. */
    private val moved = ConcurrentHashMap<String, Uri>()

    private fun nowAt(file: Uri): Uri = moved[file.toString()] ?: file

    /** Has whoever was given where the files in [places] were find them where they are now. */
    internal fun moved(places: Map<Uri, Uri>) {
        val byName = places.filter { (old, new) -> old != new }.mapKeys { (old, _) -> old.toString() }
        if (byName.isEmpty()) return
        moved.replaceAll { _, at -> byName[at.toString()] ?: at }
        moved += byName
        moved -= byName.values.mapTo(HashSet()) { it.toString() }
    }

    /** All that is in [file], or null if there is no key to it now. */
    internal fun readAll(file: UniFile): ByteArray? = allOf(file)

    /** Writes [target] with [bytes] in it, which are no picture. */
    internal fun encryptBytes(target: UniFile, download: EncryptedDownload, bytes: ByteArray) =
        writeAndReadBack(target, download, bytes.inputStream(), cover = null, onBytes = {})
    // <-- AM (LOCAL_NAMES)

    // --- Writing --------------------------------------------------------------

    /**
     * An address that encrypts whatever is written to it on the way to [file], and
     * decrypts whatever is read back. Good until [forget].
     */
    fun scratchAddress(file: UniFile, cipher: ScratchCipher): Uri {
        val id = UUID.randomUUID().toString()
        scratches[id] = Scratch(file.uri, cipher)
        return Uri.Builder().scheme("content").authority(authority).appendPath(SCRATCH).appendPath(id).build()
    }

    fun forget(ciphers: Collection<ScratchCipher>) {
        scratches.values.removeAll { it.cipher in ciphers }
    }

    /** Writes [bytes] to [file] as [cipher] would have them. */
    fun writeScratch(file: UniFile, cipher: ScratchCipher, bytes: ByteArray) {
        val encrypted = bytes.copyOf()
        cipher.apply(0, encrypted)
        file.openOutputStream().use { it.write(encrypted) }
    }

    /**
     * What ffmpeg is to do to make one MKV of [video], and of [audio] if there is one, with
     * [details] and [cover] in it. All of them scratch addresses, as ffmpeg takes them.
     */
    fun muxArguments(
        video: Pair<UniFile, ScratchCipher?>,
        videoPath: String,
        audioPath: String?,
        coverPath: String?,
        details: EpisodeDetails,
        output: String,
    ): Array<String> = buildList {
        val isMkv = audioPath != null || isMatroska(video)
        add("-y")
        add("-i")
        add(videoPath)
        if (audioPath != null) {
            add("-i")
            add(audioPath)
            addAll(listOf("-map", "0:v", "-map", "1:a"))
        } else {
            // Of an MKV everything. Others can hold what an MKV cannot, as they do pictures.
            addAll(if (isMkv) listOf("-map", "0") else listOf("-map", "0:V", "-map", "0:a?", "-map", "0:s?"))
        }
        addAll(listOf("-c", "copy"))
        if (!isMkv) addAll(listOf("-c:s", "srt"))
        if (coverPath != null) {
            // Counted after those it has: fonts, for its subtitles.
            val index = if (audioPath == null && isMkv) attachmentCountOf(video) else 0
            addAll(listOf("-attach", coverPath))
            addAll(listOf("-metadata:s:t:$index", "mimetype=image/jpeg"))
            addAll(listOf("-metadata:s:t:$index", "filename=$COVER_NAME"))
        }
        addAll(listOf("-metadata", "title=${details.animeTitle} - ${details.episodeName}"))
        addAll(listOf("-metadata", "$DETAILS_TAG=${json.encodeToString(details)}"))
        addAll(listOf("-f", "matroska", output))
    }.toTypedArray()

    private fun attachmentCountOf(video: Pair<UniFile, ScratchCipher?>): Int =
        inputChannel(video).use { Matroska.read(it).attachments.size }

    private fun isMatroska(video: Pair<UniFile, ScratchCipher?>): Boolean = inputChannel(video).use { channel ->
        val beginning = ByteBuffer.allocate(4)
        while (beginning.hasRemaining()) if (channel.read(beginning) < 0) break
        beginning.getInt(0) == MATROSKA
    }

    private fun inputChannel(input: Pair<UniFile, ScratchCipher?>): SeekableByteChannel {
        val (file, cipher) = input
        return if (cipher != null) scratchChannel(file, cipher) else channelOf(file.uri)
    }

    /**
     * Writes [target] from [video], a finished MKV, and keeps a copy of its cover. Reads it
     * back before it returns, as what it was made from is deleted next.
     */
    fun encrypt(
        target: UniFile,
        download: EncryptedDownload,
        video: Pair<UniFile, ScratchCipher>,
        cover: ByteArray?,
        // AM (ENCRYPT_ONE)
        onBytes: (Long) -> Unit = {},
    ) {
        val (file, cipher) = video
        val size = descriptorOf(file.uri, "r").use { it.statSize }
        if (size <= 0) throw IOException("${file.name} is empty")
        val padded = SequenceInputStream(
            Decrypting(ParcelFileDescriptor.AutoCloseInputStream(descriptorOf(file.uri, "r")), cipher),
            paddingFor(size),
        )
        writeAndReadBack(target, download, padded, cover, onBytes)
    }

    // AM (ENCRYPT_ONE) -->
    /**
     * Writes [target] from [file] byte for byte, so that decrypting it gives back the file it
     * was. For one of the user's own, which is not to come out as another kind of video.
     * [onBytes] is told of all that is gone through, which is twice the file.
     */
    fun encryptAsItIs(
        target: UniFile,
        download: EncryptedDownload,
        file: UniFile,
        cover: ByteArray?,
        onBytes: (Long) -> Unit,
    ) {
        val input = ParcelFileDescriptor.AutoCloseInputStream(descriptorOf(file.uri, "r"))
        val size = descriptorOf(file.uri, "r").use { it.statSize }
        writeAndReadBack(target, download, input, cover, onBytes)
        val inside = channelOf(target.uri).use { AgeFile.read(it).open(it, download.keys.content).size() }
        if (inside != size) throw IOException("Not all of ${file.name} was read")
    }

    /** Writes [target] with [picture] in it. */
    fun encryptPicture(target: UniFile, download: EncryptedDownload, picture: ByteArray) =
        writeAndReadBack(target, download, picture.inputStream(), cover = picture, onBytes = {})

    /** Whether [plain] is what is in [encrypted]. Reads all of both. */
    internal fun holds(encrypted: UniFile, plain: UniFile): Boolean {
        val inside = contentsOf(encrypted.uri)?.use(::digestOf) ?: return false
        return channelOf(plain.uri).use(::digestOf).contentEquals(inside)
    }

    /** Whether there is a key to [file] now. */
    fun canOpen(file: UniFile): Boolean = headerOf(file)?.let(vault::canOpen) == true

    /** Keeps [cover] as the picture of [file], which has none in it. */
    internal fun keepThumbnail(file: UniFile, cover: ByteArray) {
        val age = headerOf(file) ?: return
        val key = vault.detailsKey(age) ?: return
        erasing(key) { keepCover(coverFileOf(age.position), key, cover) }
    }
    // <-- AM (ENCRYPT_ONE)

    private fun writeAndReadBack(
        target: UniFile,
        download: EncryptedDownload,
        input: InputStream,
        cover: ByteArray?,
        onBytes: (Long) -> Unit,
    ) {
        val keys = download.keys
        val written = MessageDigest.getInstance(DIGEST)
        DigestInputStream(Counted(input, onBytes), written).use { contents ->
            target.openOutputStream().use { output ->
                AgeFile.write(output, download.header, keys.content, keys.position, contents)
            }
        }
        val read = channelOf(target.uri).let { channel ->
            AgeFile.read(channel).open(channel, keys.content).use { digestOf(it, onBytes) }
        }
        if (!read.contentEquals(written.digest())) throw IOException("What was written is not what is there")
        if (cover != null) {
            try {
                keepCover(coverFileOf(keys.position), keys.details, cover)
            } catch (e: IOException) {
                // It is in the file as well, or can be made again.
                logcat(LogPriority.WARN, e) { "ENCRYPTED_DOWNLOADS could not keep a cover" }
            }
        }
    }

    // AM (ENCRYPT_ONE)
    /** Tells [onBytes] of what is read of it. */
    private class Counted(input: InputStream, private val onBytes: (Long) -> Unit) : FilterInputStream(input) {
        override fun read(): Int = super.read().also { if (it >= 0) onBytes(1) }

        override fun read(b: ByteArray, off: Int, len: Int): Int =
            super.read(b, off, len).also { if (it > 0) onBytes(it.toLong()) }
    }

    private fun digestOf(contents: SeekableByteChannel): ByteArray = digestOf(contents, onBytes = {})

    private fun digestOf(contents: SeekableByteChannel, onBytes: (Long) -> Unit): ByteArray {
        val digest = MessageDigest.getInstance(DIGEST)
        val buffer = ByteBuffer.allocate(COPY_SIZE)
        while (true) {
            buffer.clear()
            val count = contents.read(buffer)
            if (count < 0) return digest.digest()
            digest.update(buffer.array(), 0, count)
            onBytes(count.toLong())
        }
    }

    /**
     * Something every MKV reader passes over, to bring [size] up to one that many videos
     * share: at most a thousandth more, past the smallest.
     */
    private fun paddingFor(size: Long): InputStream {
        val least = size + Matroska.VOID_HEADER_SIZE
        val step = maxOf(MIN_PADDING_STEP, (least / 1024).takeHighestOneBit())
        val padding = (least + step - 1) / step * step - least
        return SequenceInputStream(Matroska.voidHeader(padding).inputStream(), Zeros(padding))
    }

    private class Zeros(private var left: Long) : InputStream() {
        override fun read(): Int = if (left > 0) 0.also { left-- } else -1

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (left <= 0) return -1
            val count = minOf(left, len.toLong()).toInt()
            b.fill(0, off, off + count)
            left -= count
            return count
        }
    }

    private fun scratchChannel(file: UniFile, cipher: ScratchCipher): SeekableByteChannel {
        val channel = channelOf(file.uri)
        return object : SeekableByteChannel by channel {
            override fun position(newPosition: Long): SeekableByteChannel = apply { channel.position(newPosition) }

            override fun read(target: ByteBuffer): Int {
                val at = channel.position()
                val bytes = ByteBuffer.allocate(target.remaining())
                val count = channel.read(bytes)
                if (count > 0) {
                    cipher.apply(at, bytes.array(), 0, count)
                    target.put(bytes.array(), 0, count)
                }
                return count
            }
        }
    }

    private class Decrypting(private val input: InputStream, private val cipher: ScratchCipher) : InputStream() {
        private var at = 0L

        override fun read(): Int {
            val one = ByteArray(1)
            return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xff
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val count = input.read(b, off, len)
            if (count > 0) {
                cipher.apply(at, b, off, count)
                at += count
            }
            return count
        }

        override fun close() = input.close()
    }

    // --- Another password ---------------------------------------------------------

    private val relockDir = File(context.filesDir, "encrypted-headers")

    /**
     * Locks [file] with the current password, by writing over the little that comes before
     * its contents. False if it cannot be, for want of room: what other programs make can
     * begin with something of another length.
     *
     * The new beginning is kept until it is on the disk, so that one cut short partway is
     * finished by [finishRelocking].
     */
    internal fun relock(file: UniFile, scrypt: Scrypt): Boolean {
        val age = headerOf(file) ?: throw IOException("Could not read the beginning of the file")
        if (age.headerSize != AgeFile.HEADER_SIZE) return false
        // Shows that the key is the one to what is in it, before the old way in is gone.
        contentsOf(file.uri)?.close() ?: throw IOException("There is no key to the file now")
        val header = vault.headerFor(age, scrypt) ?: throw IOException("The vault is locked")
        relockDir.mkdirs()
        val note = File(relockDir, age.position.toByteArray().joinToString("") { "%02x".format(it) })
        val part = File(note.path + ".tmp")
        FileOutputStream(part).use {
            it.write("${file.uri}\n".toByteArray() + header)
            it.fd.sync()
        }
        if (!part.renameTo(note)) throw IOException("Could not note a new header")
        writeHeader(file.uri, header)
        if (!beginsWith(file.uri, header)) throw IOException("What was written is not what is there")
        note.delete()
        return true
    }

    internal fun finishRelocking() {
        relockDir.listFiles().orEmpty().forEach { note ->
            try {
                if (!note.name.endsWith(".tmp")) {
                    val bytes = note.readBytes()
                    val end = bytes.indexOf('\n'.code.toByte())
                    val uri = Uri.parse(String(bytes, 0, end))
                    val header = bytes.copyOfRange(end + 1, bytes.size)
                    // The position comes right after, and is the file's that it was for.
                    if (positionAfter(uri, header.size) == note.name) writeHeader(uri, header)
                }
                note.delete()
            } catch (e: FileNotFoundException) {
                note.delete()
            } catch (e: IOException) {
                logcat(LogPriority.WARN, e) { "ENCRYPTED_DOWNLOADS could not finish a header" }
            }
        }
    }

    private fun beginsWith(file: Uri, header: ByteArray): Boolean = channelOf(file).use { channel ->
        val beginning = ByteBuffer.allocate(header.size)
        channel.position(0)
        while (beginning.hasRemaining()) if (channel.read(beginning) < 0) break
        beginning.array().contentEquals(header)
    }

    private fun positionAfter(file: Uri, headerSize: Int): String = channelOf(file).use { channel ->
        val position = ByteBuffer.allocate(KeyPosition.SIZE)
        channel.position(headerSize.toLong())
        while (position.hasRemaining()) if (channel.read(position) < 0) break
        position.array().joinToString("") { "%02x".format(it) }
    }

    private fun writeHeader(file: Uri, header: ByteArray) {
        descriptorOf(file, "rw").use { descriptor ->
            var done = 0
            while (done < header.size) {
                done += try {
                    Os.pwrite(descriptor.fileDescriptor, header, done, header.size - done, done.toLong())
                } catch (e: ErrnoException) {
                    throw IOException(e)
                }
            }
            descriptor.fileDescriptor.sync()
        }
    }

    // --- Decrypting -----------------------------------------------------------------

    /**
     * Files that were decrypted while Vidi is open, and what became of them: the video and
     * the audio, which are one where it is played as one. What is playing one has been
     * given its address, and may open it again.
     */
    private val decrypted = ConcurrentHashMap<String, Pair<Uri, Uri>>()

    /** Writes [part] of [file] to [target], in the clear. */
    internal fun decrypt(file: UniFile, part: Part, target: UniFile, onBytes: (Long) -> Unit = {}) {
        val contents = contentsOf(file.uri) ?: throw IOException("The vault is locked")
        contents.use {
            val view = viewOf(it, part)
            view.position(0)
            val buffer = ByteBuffer.allocate(COPY_SIZE)
            var written = 0L
            val digest = MessageDigest.getInstance(DIGEST)
            target.openOutputStream().use { output ->
                while (true) {
                    buffer.clear()
                    val count = view.read(buffer)
                    if (count < 0) break
                    output.write(buffer.array(), 0, count)
                    digest.update(buffer.array(), 0, count)
                    written += count
                    onBytes(count.toLong())
                }
            }
            if (written != view.size() || target.length() != written) throw IOException("Not all of it was written")
            if (!channelOf(target.uri).use { digestOf(it, onBytes) }.contentEquals(digest.digest())) {
                throw IOException("What was written is not what is there")
            }
        }
    }

    /** What a file of what is in [file] is called at the end, or null if it is no video known here. */
    internal fun extensionOf(file: UniFile): String? = contentsOf(file.uri)?.use { contents ->
        val beginning = ByteBuffer.allocate(8)
        contents.position(0)
        while (beginning.hasRemaining()) if (contents.read(beginning) < 0) break
        when {
            beginning.getInt(0) == MATROSKA -> "mkv"
            String(beginning.array(), 4, 4, Charsets.ISO_8859_1) == "ftyp" -> "mp4"
            else -> null
        }
    }

    // AM (ENCRYPT_ONE) -->
    /** The other way around: files that were encrypted while Vidi is open, and where they are read since. */
    private val encrypted = ConcurrentHashMap<String, Uri>()

    /** [plain] is about to go, and what was in it is [part] of [file]. */
    internal fun replaced(plain: UniFile, file: UniFile, part: Part) {
        // It can be back under the name it had before.
        decrypted -= file.uri.toString()
        // AM (LOCAL_NAMES)
        moved -= file.uri.toString()
        encrypted[plain.uri.toString()] = addressOf(file, part)
    }

    /**
     * Where to open what was at [address]. What is open already goes on as it is, as a file
     * that is deleted is there for as long as something has it open.
     */
    fun currentAddressOf(address: Uri): Uri {
        // AM (LOCAL_NAMES)
        val now = nowAt(address)
        return encrypted[address.toString()] ?: encrypted[now.toString()] ?: now
    }
    // <-- AM (ENCRYPT_ONE)

    /** [file] is about to go, and [video] and [audio] are there instead. */
    internal fun replaced(file: UniFile, video: UniFile, audio: UniFile) {
        // AM (ENCRYPT_ONE)
        encrypted -= setOf(video.uri.toString(), audio.uri.toString())
        decrypted[file.uri.toString()] = video.uri to audio.uri
        headerOf(file)?.let { coverFileOf(it.position).delete() }
    }

    // --- Serving --------------------------------------------------------------

    /** What an address given out here opens as. */
    internal fun open(address: Uri): ParcelFileDescriptor {
        val path = address.pathSegments
        if (path.firstOrNull() == SCRATCH) {
            val scratch = scratches[path.getOrNull(1)] ?: throw FileNotFoundException("$address has expired")
            return serve(
                ParcelFileDescriptor.MODE_READ_WRITE,
                ScratchCallback(descriptorOf(scratch.file, "rw"), scratch.cipher),
            )
        }
        val part = Part.entries.firstOrNull { it.name == path.firstOrNull() }
        // AM (LOCAL_NAMES)
        val file = address.getQueryParameter(FILE)?.let { nowAt(Uri.parse(it)) }
        if (part == null || file == null) throw FileNotFoundException("Not an address of this vault: $address")

        decrypted[file.toString()]?.let { (video, audio) ->
            return descriptorOf(if (part == Part.Audio) audio else video, "r")
        }

        val contents = try {
            // A moment of a video that is lost is no reason to lose the rest of it.
            contentsOf(file, onDamage = { logcat(LogPriority.ERROR) { "ENCRYPTED_DOWNLOADS damaged: $file" } })
                ?: throw FileNotFoundException("The vault is locked")
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            throw FileNotFoundException(e.message).apply { initCause(e) }
        }
        return try {
            serve(ParcelFileDescriptor.MODE_READ_ONLY, PartCallback(viewOf(contents, part)))
        } catch (e: Throwable) {
            contents.close()
            throw if (e is IOException) e else FileNotFoundException(e.message).apply { initCause(e) }
        }
    }

    /**
     * All of [contents], or where it is to be played as two, only what [part] is for: as
     * the two files it would have been.
     */
    private fun viewOf(contents: SeekableByteChannel, part: Part): SeekableByteChannel {
        if (part == Part.Whole || detailsIn(contents)?.separateAudio != true) return contents
        return Matroska.read(contents).only(contents, if (part == Part.Video) Matroska.VIDEO else Matroska.AUDIO)
    }

    /**
     * A descriptor the system reads through [callback]. On a thread of its own, so
     * that two streams of one episode, or a preload, do not wait on each other.
     */
    private fun serve(mode: Int, callback: ServedFile): ParcelFileDescriptor {
        val thread = HandlerThread("vault").apply { start() }
        callback.onClosed = { thread.quitSafely() }
        return try {
            context.getSystemService<StorageManager>()!!
                .openProxyFileDescriptor(mode, callback, Handler(thread.looper))
        } catch (e: Throwable) {
            callback.onRelease()
            throw e
        }
    }

    private abstract class ServedFile : ProxyFileDescriptorCallback() {
        var onClosed: () -> Unit = {}

        abstract fun close()

        override fun onFsync() = Unit

        override fun onRelease() {
            runCatching { close() }
            onClosed()
        }

        /** The system understands nothing but its own error here, and would crash on another. */
        protected inline fun <T> reporting(block: () -> T): T = try {
            block()
        } catch (e: ErrnoException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "ENCRYPTED_DOWNLOADS read or write failed" }
            throw ErrnoException("vault", OsConstants.EIO)
        }
    }

    private class PartCallback(private val content: SeekableByteChannel) : ServedFile() {
        private val size = content.size()

        override fun onGetSize(): Long = size

        override fun onRead(offset: Long, size: Int, data: ByteArray): Int = reporting {
            if (offset >= this.size) return@reporting 0
            val buffer = ByteBuffer.wrap(data, 0, size)
            content.position(offset)
            while (buffer.hasRemaining()) if (content.read(buffer) < 0) break
            buffer.position()
        }

        override fun close() = content.close()
    }

    private class ScratchCallback(
        private val file: ParcelFileDescriptor,
        private val cipher: ScratchCipher,
    ) : ServedFile() {

        override fun onGetSize(): Long = Os.fstat(file.fileDescriptor).st_size

        override fun onRead(offset: Long, size: Int, data: ByteArray): Int = reporting {
            var done = 0
            while (done < size) {
                val count = Os.pread(file.fileDescriptor, data, done, size - done, offset + done)
                if (count <= 0) break
                done += count
            }
            cipher.apply(offset, data, 0, done)
            done
        }

        override fun onWrite(offset: Long, size: Int, data: ByteArray): Int = reporting {
            val encrypted = data.copyOf(size)
            cipher.apply(offset, encrypted)
            var done = 0
            while (done < size) {
                done += Os.pwrite(file.fileDescriptor, encrypted, done, size - done, offset + done)
            }
            size
        }

        override fun close() = file.close()
    }

    companion object {
        private const val FILE = "file"
        private const val SCRATCH = "scratch"
        private const val DETAILS_TAG = "VIDI_DETAILS"
        private const val COVER_NAME = "cover.jpg"
        private const val MIN_PADDING_STEP = 4096L
        private const val DIGEST = "SHA-256"
        private const val MATROSKA = 0x1A45DFA3
        private const val COPY_SIZE = 256 * 1024
        private val json = Json { ignoreUnknownKeys = true }
        private val HIDDEN_NAME = Regex("[0-9a-f]{32}")
        private val random = SecureRandom()

        fun isEncrypted(file: UniFile): Boolean = file.name.orEmpty().endsWith(".${AgeFile.EXTENSION}")

        /** A name that says nothing, for a folder or file on shared storage. */
        fun hiddenName(): String =
            ByteArray(16).also(random::nextBytes).joinToString("") { "%02x".format(it) }

        /** Whether [name] is one [hiddenName] gave. No source or title is spelled like one. */
        fun isHidden(name: String): Boolean = HIDDEN_NAME.matches(name)
    }
}
// <-- AM (ENCRYPTED_DOWNLOADS)
