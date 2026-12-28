// AM (ENCRYPTED_DOWNLOADS) -->
package eu.kanade.tachiyomi.data.vault

import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Turns a password into a key, at a cost in memory that a guess has to pay as well.
 *
 * scrypt (RFC 7914) with the block size age fixes it at, eight, and no parallelism.
 * Holds the memory between uses, since one download after another needs a key: keep an
 * instance for a run of them and no longer. For one thread at a time.
 */
class Scrypt(private val availableMemory: () -> Long = ::unusedHeap) {

    private var blocks = IntArray(0)

    /** 32 bytes. Uses 2^[logN] KiB of memory. */
    fun derive(password: ByteArray, salt: ByteArray, logN: Int): ByteArray {
        require(logN in 1..MAX_LOG_N) { "Unreasonable password cost: 2^$logN" }
        val block = pbkdf2(password, salt, BLOCK_BYTES)
        val x = IntArray(BLOCK_INTS) { i ->
            val at = i * 4
            (block[at].toInt() and 0xff) or
                ((block[at + 1].toInt() and 0xff) shl 8) or
                ((block[at + 2].toInt() and 0xff) shl 16) or
                (block[at + 3].toInt() shl 24)
        }
        mix(x, 1 shl logN)
        for (i in 0 until BLOCK_INTS) {
            for (byte in 0 until 4) block[i * 4 + byte] = (x[i] ushr (8 * byte)).toByte()
        }
        x.fill(0)
        return pbkdf2(password, block, 32).also { block.fill(0) }
    }

    private fun mix(start: IntArray, n: Int) {
        val stride = reserve(n)
        val v = blocks
        var x = start
        var y = IntArray(BLOCK_INTS)
        var z = IntArray(BLOCK_INTS)
        var w = IntArray(BLOCK_INTS)
        for (i in 0 until n) {
            if (i % stride == 0) x.copyInto(v, i / stride * BLOCK_INTS)
            blockMix(x, y)
            x = y.also { y = x }
        }
        for (i in 0 until n) {
            val wanted = x[BLOCK_INTS - 16] and (n - 1)
            val at = wanted / stride * BLOCK_INTS
            if (wanted % stride == 0) {
                for (k in 0 until BLOCK_INTS) x[k] = x[k] xor v[at + k]
            } else {
                // One that was not kept, worked out from the last before it that was.
                v.copyInto(z, 0, at, at + BLOCK_INTS)
                repeat(wanted % stride) {
                    blockMix(z, w)
                    z = w.also { w = z }
                }
                for (k in 0 until BLOCK_INTS) x[k] = x[k] xor z[k]
            }
            blockMix(x, y)
            x = y.also { y = x }
        }
        if (x !== start) x.copyInto(start)
    }

    /**
     * Makes room for [n] blocks, or for one in every so many where the phone does not have
     * the memory for all of them, and returns how many that is. The answer is the same and
     * takes longer to get to. Other programs ask for four times what Vidi does.
     */
    private fun reserve(n: Int): Int {
        var stride = 1
        while (true) {
            val size = n / stride * BLOCK_INTS
            if (blocks.size == size) return stride
            blocks = IntArray(0)
            val isLeast = stride == MAX_STRIDE || stride == n
            if (isLeast || size * 4L <= availableMemory() / 2) {
                try {
                    blocks = IntArray(size)
                    return stride
                } catch (e: OutOfMemoryError) {
                    if (isLeast) throw e
                }
            }
            stride *= 2
        }
    }

    private val s = IntArray(16)

    private fun blockMix(input: IntArray, output: IntArray) {
        input.copyInto(s, 0, BLOCK_INTS - 16, BLOCK_INTS)
        for (i in 0 until 2 * R) {
            for (k in 0 until 16) s[k] = s[k] xor input[i * 16 + k]
            salsa(s)
            s.copyInto(output, (if (i % 2 == 0) i / 2 else R + i / 2) * 16)
        }
    }

    private fun salsa(b: IntArray) {
        var x0 = b[0]; var x1 = b[1]; var x2 = b[2]; var x3 = b[3]
        var x4 = b[4]; var x5 = b[5]; var x6 = b[6]; var x7 = b[7]
        var x8 = b[8]; var x9 = b[9]; var x10 = b[10]; var x11 = b[11]
        var x12 = b[12]; var x13 = b[13]; var x14 = b[14]; var x15 = b[15]
        repeat(4) {
            x4 = x4 xor (x0 + x12).rotateLeft(7)
            x8 = x8 xor (x4 + x0).rotateLeft(9)
            x12 = x12 xor (x8 + x4).rotateLeft(13)
            x0 = x0 xor (x12 + x8).rotateLeft(18)
            x9 = x9 xor (x5 + x1).rotateLeft(7)
            x13 = x13 xor (x9 + x5).rotateLeft(9)
            x1 = x1 xor (x13 + x9).rotateLeft(13)
            x5 = x5 xor (x1 + x13).rotateLeft(18)
            x14 = x14 xor (x10 + x6).rotateLeft(7)
            x2 = x2 xor (x14 + x10).rotateLeft(9)
            x6 = x6 xor (x2 + x14).rotateLeft(13)
            x10 = x10 xor (x6 + x2).rotateLeft(18)
            x3 = x3 xor (x15 + x11).rotateLeft(7)
            x7 = x7 xor (x3 + x15).rotateLeft(9)
            x11 = x11 xor (x7 + x3).rotateLeft(13)
            x15 = x15 xor (x11 + x7).rotateLeft(18)
            x1 = x1 xor (x0 + x3).rotateLeft(7)
            x2 = x2 xor (x1 + x0).rotateLeft(9)
            x3 = x3 xor (x2 + x1).rotateLeft(13)
            x0 = x0 xor (x3 + x2).rotateLeft(18)
            x6 = x6 xor (x5 + x4).rotateLeft(7)
            x7 = x7 xor (x6 + x5).rotateLeft(9)
            x4 = x4 xor (x7 + x6).rotateLeft(13)
            x5 = x5 xor (x4 + x7).rotateLeft(18)
            x11 = x11 xor (x10 + x9).rotateLeft(7)
            x8 = x8 xor (x11 + x10).rotateLeft(9)
            x9 = x9 xor (x8 + x11).rotateLeft(13)
            x10 = x10 xor (x9 + x8).rotateLeft(18)
            x12 = x12 xor (x15 + x14).rotateLeft(7)
            x13 = x13 xor (x12 + x15).rotateLeft(9)
            x14 = x14 xor (x13 + x12).rotateLeft(13)
            x15 = x15 xor (x14 + x13).rotateLeft(18)
        }
        b[0] += x0; b[1] += x1; b[2] += x2; b[3] += x3
        b[4] += x4; b[5] += x5; b[6] += x6; b[7] += x7
        b[8] += x8; b[9] += x9; b[10] += x10; b[11] += x11
        b[12] += x12; b[13] += x13; b[14] += x14; b[15] += x15
    }

    /** PBKDF2-HMAC-SHA256 with the single round scrypt asks for. */
    private fun pbkdf2(password: ByteArray, salt: ByteArray, size: Int): ByteArray {
        // A key of no bytes is refused, and one zero byte is the same key to HMAC.
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(if (password.isEmpty()) ByteArray(1) else password, "HmacSHA256"))
        val output = ByteArray(size)
        for (i in 0 until (size + 31) / 32) {
            mac.update(salt)
            mac.update(byteArrayOf(0, 0, ((i + 1) ushr 8).toByte(), (i + 1).toByte()))
            val block = mac.doFinal()
            block.copyInto(output, i * 32, 0, minOf(32, size - i * 32))
        }
        return output
    }

    companion object {
        /** 64 MiB: what an attacker needs per guess, and the phone once per file. */
        const val DEFAULT_LOG_N = 16

        /** A file can come from someone else, and says how much memory to spend on it. */
        const val MAX_LOG_N = 20

        private const val MAX_STRIDE = 16

        private const val R = 8
        private const val BLOCK_BYTES = 128 * R
        private const val BLOCK_INTS = BLOCK_BYTES / 4

        /** How many can work at once and each have the memory it wants, up to [most]. */
        fun workersFor(most: Int): Int =
            (unusedHeap() / (2 * (BLOCK_INTS * 4L shl DEFAULT_LOG_N))).coerceIn(1, maxOf(1, most.toLong())).toInt()

        private fun unusedHeap(): Long =
            Runtime.getRuntime().run { maxMemory() - (totalMemory() - freeMemory()) }
    }
}
// <-- AM (ENCRYPTED_DOWNLOADS)
