// AM (ENCRYPTED_DOWNLOADS) -->
package eu.kanade.tachiyomi.data.vault

/**
 * The master key while the vault is open, sealed by the phone's key store.
 *
 * Opening a video unseals it for as long as working out that video's key takes, so a
 * look through Vidi's memory at any other time does not find it. What opens the covers
 * kept on this phone is held ready instead: a list of them asks for one after another,
 * and it opens nothing else.
 *
 * Takes [master] over, and erases it.
 */
internal class HeldMasterKey(master: MasterKey, private val device: DeviceSeal) {

    val id: ByteArray = master.id

    /** Null on a phone whose key store fails, which has to hold the key as it is. */
    val sealed: String? = device.trySeal(DeviceSeal.Kind.Memory, master)

    private val unsealed: MasterKey? = master.takeIf { sealed == null }
    private val detailsRoot = master.detailsRoot()
    private var isWiped = false

    init {
        if (sealed != null) master.wipe()
    }

    /** Null if the phone no longer unseals it, or it has been wiped. */
    fun <T> use(block: (MasterKey) -> T): T? {
        if (sealed == null) return synchronized(this) { unsealed?.takeUnless { isWiped }?.let(block) }
        val master = MasterKey(device.open(sealed) ?: return null)
        return try {
            block(master)
        } finally {
            master.wipe()
        }
    }

    /** [use] for what only needs a key made from it for one [purpose], which is erased. */
    fun <T> useKeyFor(purpose: String, block: (ByteArray) -> T): T? = use { master ->
        val key = master.use { derive(it, ByteArray(0), purpose) }
        try {
            block(key)
        } finally {
            key.fill(0)
        }
    }

    @Synchronized
    fun detailsKeyAt(position: KeyPosition): ByteArray? =
        when {
            isWiped -> null
            position.isOf(id) -> KeyQueue.detailsKeyAt(detailsRoot.copyOf(), position)
            // Of a file made elsewhere, whose position is no place in a queue.
            else -> derive(detailsRoot, position.toByteArray(), "vidi details of another")
        }

    @Synchronized
    fun wipe() {
        isWiped = true
        detailsRoot.fill(0)
        unsealed?.wipe()
    }
}
// <-- AM (ENCRYPTED_DOWNLOADS)
