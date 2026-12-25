// AM (ENCRYPTED_DOWNLOADS) -->
package eu.kanade.tachiyomi.data.vault

import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** The key everything else comes from. In the clear only while it is being used - see [HeldMasterKey]. */
class MasterKey internal constructor(private val bytes: ByteArray) {

    private var isWiped = false

    init {
        require(bytes.size == SIZE)
    }

    /** Names this key without revealing it, so a file can say whose it is. */
    val id: ByteArray = derive(bytes, ByteArray(0), "vidi key id", ID_SIZE)

    /** Opens videos. */
    internal fun contentRoot(): ByteArray = use { derive(it, ByteArray(0), "vidi content") }

    /** Opens the covers kept on this phone, and nothing else. */
    internal fun detailsRoot(): ByteArray = use { derive(it, ByteArray(0), "vidi details") }

    @Synchronized
    internal fun <T> use(block: (ByteArray) -> T): T {
        check(!isWiped) { "The vault is locked" }
        return block(bytes)
    }

    @Synchronized
    fun wipe() {
        isWiped = true
        bytes.fill(0)
    }

    companion object {
        const val SIZE = 32
        const val ID_SIZE = 16

        fun generate(random: SecureRandom = SecureRandom()): MasterKey {
            return MasterKey(ByteArray(SIZE).also(random::nextBytes))
        }
    }
}

/** Which key a file was given: a queue, and the place in it. */
class KeyPosition(val queue: ByteArray, val index: Int) {
    init {
        require(queue.size == QUEUE_SIZE)
    }

    /** Whether the queue is one of [masterId]'s, which a file made elsewhere is not. */
    fun isOf(masterId: ByteArray): Boolean =
        index in 0..MAX_INDEX && queue.contentEquals(queueOf(masterId, queue.copyOf(RANDOM_SIZE)))

    fun toByteArray(): ByteArray = ByteBuffer.allocate(SIZE).put(queue).putInt(index).array()

    companion object {
        const val SIZE = 16
        const val QUEUE_SIZE = 12
        private const val RANDOM_SIZE = 8

        fun fromByteArray(bytes: ByteArray) =
            KeyPosition(bytes.copyOf(QUEUE_SIZE), ByteBuffer.wrap(bytes, QUEUE_SIZE, Int.SIZE_BYTES).getInt())

        /** A name for a queue: [random], and a mark only [masterId]'s own have. */
        internal fun queueOf(masterId: ByteArray, random: ByteArray): ByteArray =
            random + derive(masterId, random, "vidi queue name", QUEUE_SIZE - RANDOM_SIZE)

        internal fun newQueue(masterId: ByteArray, random: SecureRandom): ByteArray =
            queueOf(masterId, ByteArray(RANDOM_SIZE).also(random::nextBytes))

        /** Working a position out takes one step per place, and a damaged file can claim any. */
        const val MAX_INDEX = 1_000_000
    }
}

/** One file's keys. [content] is the file's own, and [details] opens the copy of its cover kept on this phone. */
class FileKeys internal constructor(
    val position: KeyPosition,
    internal val content: ByteArray,
    internal val details: ByteArray,
) {
    fun wipe() {
        content.fill(0)
        details.fill(0)
    }
}

/**
 * Hands out keys for new files, and goes on doing so once the vault is locked.
 *
 * Each key taken replaces the queue's own with the next, which cannot be run
 * backwards. Whoever reads this out of a locked app can open what is downloaded from
 * then on, and nothing already finished. The master key can work out every one of
 * them again from its [KeyPosition].
 */
class KeyQueue(master: MasterKey, random: SecureRandom = SecureRandom()) {

    private val queue = KeyPosition.newQueue(master.id, random)
    private val content = Chain(master.contentRoot(), queue)
    private val details = Chain(master.detailsRoot(), queue)
    private var index = 0

    @Synchronized
    fun take(): FileKeys {
        check(index <= KeyPosition.MAX_INDEX) { "This queue has run out" }
        return FileKeys(KeyPosition(queue, index++), content.take(AgeFile.FILE_KEY_SIZE), details.take())
    }

    /** One key per place in the queue, each erased as the next is made. */
    private class Chain(root: ByteArray, queue: ByteArray) {
        private var current = derive(root, queue, "vidi queue").also { root.fill(0) }

        fun take(size: Int = MasterKey.SIZE): ByteArray =
            derive(current, ByteArray(0), "vidi file", size).also { step() }

        fun step() {
            val next = derive(current, ByteArray(0), "vidi next")
            current.fill(0)
            current = next
        }

        fun wipe() = current.fill(0)
    }

    companion object {
        fun contentKeyAt(master: MasterKey, position: KeyPosition): ByteArray =
            keyAt(master.contentRoot(), position, AgeFile.FILE_KEY_SIZE)

        /** From [MasterKey.detailsRoot], which is erased. */
        fun detailsKeyAt(detailsRoot: ByteArray, position: KeyPosition): ByteArray =
            keyAt(detailsRoot, position, MasterKey.SIZE)

        private fun keyAt(root: ByteArray, position: KeyPosition, size: Int): ByteArray {
            val chain = Chain(root, position.queue)
            repeat(position.index) { chain.step() }
            return chain.take(size).also { chain.wipe() }
        }
    }
}

/** HKDF-SHA256, for as much as one round of it gives. */
internal fun derive(key: ByteArray, salt: ByteArray, purpose: String, size: Int = MasterKey.SIZE): ByteArray {
    require(size <= MasterKey.SIZE)
    val mac = Mac.getInstance("HmacSHA256")
    mac.init(SecretKeySpec(if (salt.isEmpty()) ByteArray(MasterKey.SIZE) else salt, "HmacSHA256"))
    val extracted = mac.doFinal(key)
    mac.init(SecretKeySpec(extracted, "HmacSHA256"))
    extracted.fill(0)
    mac.update(purpose.toByteArray())
    mac.update(1)
    val output = mac.doFinal()
    return if (size == output.size) output else output.copyOf(size).also { output.fill(0) }
}
// <-- AM (ENCRYPTED_DOWNLOADS)
