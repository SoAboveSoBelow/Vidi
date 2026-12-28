// AM (ENCRYPTED_DOWNLOADS) -->
package eu.kanade.tachiyomi.data.vault

/**
 * One attempt at a download that ends up encrypted: its keys, the name it goes by on
 * storage until it is finished - and after, if names are hidden - and what its scratch
 * files are being written with.
 */
class EncryptedDownload(internal val ready: Vault.ReadyKeys) {

    val keys: FileKeys get() = ready.keys

    internal val header: ByteArray get() = ready.header

    val name: String = VaultFiles.hiddenName()

    var video: ScratchCipher? = null
        private set
    var audio: ScratchCipher? = null
        private set

    private val others = mutableListOf<ScratchCipher>()

    val ciphers: List<ScratchCipher>
        get() = listOfNotNull(video, audio) + others

    /** A new one each time: a retry writes the same places again, with different bytes. */
    fun newCipher(isAudio: Boolean): ScratchCipher =
        ScratchCipher().also { if (isAudio) audio = it else video = it }

    /** For what is made on the way from those to the finished file. */
    fun newCipher(): ScratchCipher = ScratchCipher().also(others::add)
}
// <-- AM (ENCRYPTED_DOWNLOADS)
