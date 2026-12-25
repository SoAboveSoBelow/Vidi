// AM (OPEN_ENCRYPTED_FILE) -->
package eu.kanade.tachiyomi.data.vault

import android.os.ParcelFileDescriptor
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.channels.NonWritableChannelException
import java.nio.channels.SeekableByteChannel

/**
 * Reads a file that is open already, as often as needed at a time. A copy of a descriptor
 * shares its position with it, so this has one of its own and leaves that alone.
 */
internal class PositionedChannel(descriptor: ParcelFileDescriptor) : SeekableByteChannel {

    private val file: FileChannel = ParcelFileDescriptor.AutoCloseInputStream(descriptor.dup()).channel
    private var at = 0L

    override fun read(target: ByteBuffer): Int = file.read(target, at).also { if (it > 0) at += it }

    override fun position(): Long = at

    override fun position(newPosition: Long): SeekableByteChannel = apply { at = newPosition }

    override fun size(): Long = file.size()

    override fun isOpen(): Boolean = file.isOpen

    override fun close() = file.close()

    override fun write(source: ByteBuffer): Int = throw NonWritableChannelException()

    override fun truncate(size: Long): SeekableByteChannel = throw NonWritableChannelException()
}
// <-- AM (OPEN_ENCRYPTED_FILE)
