// AM (ENCRYPTED_DOWNLOADS) -->
package eu.kanade.tachiyomi.data.vault

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel

/**
 * What an MKV says before its video begins, which is where ffmpeg writes everything
 * Vidi put in one: read from there, a cover does not take opening a player.
 */
class Matroska private constructor(
    private val tracks: List<Track>,
    private val duration: Element?,
    private val timestampScale: Long,
    private val tags: Map<Long, Map<String, String>>,
    val attachments: List<Attachment>,
) {

    class Attachment(val name: String, internal val at: Long, val size: Long)

    private data class Track(val type: Int, val uid: Long, val entry: Element)

    private class Element(val id: Long, val start: Long, val content: Long, val size: Long) {
        val end get() = content + size
    }

    /** A tag of the whole file. */
    fun tag(name: String): String? = tags[0]?.get(name)

    fun read(file: SeekableByteChannel, attachment: Attachment): ByteArray {
        if (attachment.size > MAX_READ_SIZE) throw IOException("${attachment.name} is too large to read whole")
        return bytesAt(file, attachment.at, attachment.size.toInt())
    }

    /**
     * [file] as it would be with only its tracks of [type], for a player that is to have
     * that one of two streams. The others are blanked out of the list of tracks, or the
     * player of the clip finds the song there, plays it as well, and runs on to its end.
     * The length becomes that of the track that is left, for the same reason.
     *
     * For mpv, which passes over what belongs to no track it knows. ffmpeg takes that
     * for damage.
     */
    fun only(file: SeekableByteChannel, type: Int): SeekableByteChannel {
        val changes = tracks.filter { it.type != type }.mapTo(mutableListOf()) { (_, _, entry) ->
            entry.start to voidHeader(entry.end - entry.start - VOID_HEADER_SIZE)
        }
        val length = tracks.firstOrNull { it.type == type }
            ?.let { tags[it.uid]?.get("DURATION") }
            ?.let(::secondsOf)
        if (duration != null && length != null) {
            val value = length * 1e9 / timestampScale
            val bytes = ByteBuffer.allocate(duration.size.toInt())
            if (duration.size == 8L) bytes.putDouble(value) else bytes.putFloat(value.toFloat())
            changes += duration.content to bytes.array()
        }
        return Changed(file, changes)
    }

    /** A file read as it is but for some of its bytes. */
    private class Changed(
        private val file: SeekableByteChannel,
        private val changes: List<Pair<Long, ByteArray>>,
    ) : SeekableByteChannel by file {
        override fun position(newPosition: Long): SeekableByteChannel = apply { file.position(newPosition) }

        override fun read(target: ByteBuffer): Int {
            val at = file.position()
            val from = target.position()
            val count = file.read(target)
            for ((start, bytes) in changes) {
                for (i in maxOf(start, at) until minOf(start + bytes.size, at + count)) {
                    target.put(from + (i - at).toInt(), bytes[(i - start).toInt()])
                }
            }
            return count
        }
    }

    companion object {
        const val VIDEO = 1
        const val AUDIO = 2

        const val VOID_HEADER_SIZE = 9

        private const val EBML = 0x1A45DFA3L
        private const val SEGMENT = 0x18538067L
        private const val CLUSTER = 0x1F43B675L
        private const val INFO = 0x1549A966L
        private const val TIMESTAMP_SCALE = 0x2AD7B1L
        private const val DURATION = 0x4489L
        private const val TRACKS = 0x1654AE6BL
        private const val TRACK_ENTRY = 0xAEL
        private const val TRACK_TYPE = 0x83L
        private const val TRACK_UID = 0x73C5L
        private const val TAGS = 0x1254C367L
        private const val TAG = 0x7373L
        private const val TARGETS = 0x63C0L
        private const val TAG_TRACK_UID = 0x63C5L
        private const val SIMPLE_TAG = 0x67C8L
        private const val TAG_NAME = 0x45A3L
        private const val TAG_STRING = 0x4487L
        private const val ATTACHMENTS = 0x1941A469L
        private const val ATTACHED_FILE = 0x61A7L
        private const val FILE_NAME = 0x466EL
        private const val FILE_DATA = 0x465CL

        private const val MAX_READ_SIZE = 32L * 1024 * 1024
        private const val MAX_VALUE_SIZE = 1024L * 1024

        /** What starts [size] bytes that every reader passes over. */
        fun voidHeader(size: Long): ByteArray =
            byteArrayOf(0xEC.toByte()) + ByteBuffer.allocate(8).putLong(size or (1L shl 56)).array()

        fun read(file: SeekableByteChannel): Matroska {
            val first = elementAt(file, 0, file.size())
            if (first?.id != EBML) throw IOException("Not an MKV")
            val segment = elementAt(file, first.end, file.size())
            if (segment?.id != SEGMENT) throw IOException("Not an MKV")

            val tracks = mutableListOf<Track>()
            val attachments = mutableListOf<Attachment>()
            val tags = mutableMapOf<Long, MutableMap<String, String>>()
            var duration: Element? = null
            var scale = 1_000_000L
            for (part in childrenOf(file, segment).takeWhile { it.id != CLUSTER }) {
                when (part.id) {
                    INFO -> childrenOf(file, part).forEach {
                        if (it.id == DURATION) duration = it
                        if (it.id == TIMESTAMP_SCALE) scale = numberIn(file, it)
                    }
                    TRACKS -> childrenOf(file, part).filter { it.id == TRACK_ENTRY }.mapTo(tracks) { entry ->
                        val fields = childrenOf(file, entry).associateBy { it.id }
                        Track(
                            type = fields[TRACK_TYPE]?.let { numberIn(file, it).toInt() } ?: 0,
                            uid = fields[TRACK_UID]?.let { numberIn(file, it) } ?: 0,
                            entry = entry,
                        )
                    }
                    TAGS -> childrenOf(file, part).filter { it.id == TAG }.forEach { tag ->
                        val fields = childrenOf(file, tag).toList()
                        val track = fields.firstOrNull { it.id == TARGETS }
                            ?.let { targets -> childrenOf(file, targets).firstOrNull { it.id == TAG_TRACK_UID } }
                            ?.let { numberIn(file, it) }
                            ?: 0
                        fields.filter { it.id == SIMPLE_TAG }.forEach { simple ->
                            val values = childrenOf(file, simple).associateBy { it.id }
                            val name = values[TAG_NAME] ?: return@forEach
                            val value = values[TAG_STRING] ?: return@forEach
                            tags.getOrPut(track, ::mutableMapOf)[textIn(file, name)] = textIn(file, value)
                        }
                    }
                    ATTACHMENTS -> childrenOf(file, part).filter { it.id == ATTACHED_FILE }.forEach { attached ->
                        val fields = childrenOf(file, attached).associateBy { it.id }
                        val data = fields[FILE_DATA] ?: return@forEach
                        val name = fields[FILE_NAME]?.let { textIn(file, it) }.orEmpty()
                        attachments += Attachment(name, data.content, data.size)
                    }
                }
            }
            return Matroska(tracks, duration, scale, tags, attachments)
        }

        private fun childrenOf(file: SeekableByteChannel, parent: Element): Sequence<Element> =
            generateSequence(elementAt(file, parent.content, parent.end)) { elementAt(file, it.end, parent.end) }

        private fun elementAt(file: SeekableByteChannel, at: Long, limit: Long): Element? {
            if (at >= limit) return null
            val bytes = bytesAt(file, at, minOf(12, limit - at).toInt())
            val idSize = bytes[0].toInt().and(0xff).countLeadingZeroBits() - 23
            if (idSize > 4 || idSize >= bytes.size) return null
            val sizeSize = bytes[idSize].toInt().and(0xff).countLeadingZeroBits() - 23
            if (sizeSize > 8 || idSize + sizeSize > bytes.size) return null
            val id = numberFrom(bytes, 0, idSize)
            val largest = (1L shl (7 * sizeSize)) - 1
            val size = numberFrom(bytes, idSize, sizeSize) and largest
            val content = at + idSize + sizeSize
            // All ones is a size not known when it was written: to the end, then.
            val end = if (size == largest) limit else content + size
            return if (end > limit || end < content) null else Element(id, at, content, end - content)
        }

        private fun numberIn(file: SeekableByteChannel, element: Element): Long {
            if (element.size > 8) throw IOException("Not a number")
            return bytesAt(file, element.content, element.size.toInt()).let { numberFrom(it, 0, it.size) }
        }

        private fun textIn(file: SeekableByteChannel, element: Element): String {
            if (element.size > MAX_VALUE_SIZE) throw IOException("Not a name or a value")
            return bytesAt(file, element.content, element.size.toInt()).decodeToString().trimEnd('\u0000')
        }

        private fun numberFrom(bytes: ByteArray, at: Int, size: Int): Long {
            var value = 0L
            for (i in at until at + size) value = (value shl 8) or (bytes[i].toLong() and 0xff)
            return value
        }

        private fun bytesAt(file: SeekableByteChannel, at: Long, size: Int): ByteArray {
            val buffer = ByteBuffer.allocate(size)
            file.position(at)
            while (buffer.hasRemaining()) if (file.read(buffer) < 0) throw IOException("The file is cut short")
            return buffer.array()
        }

        /** "00:01:05.045000000", as ffmpeg writes how long a track is. */
        private fun secondsOf(duration: String): Double? =
            duration.split(':').takeIf { it.size == 3 }
                ?.map { it.toDoubleOrNull() ?: return null }
                ?.let { (hours, minutes, seconds) -> hours * 3600 + minutes * 60 + seconds }
    }
}
// <-- AM (ENCRYPTED_DOWNLOADS)
