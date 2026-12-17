package tachiyomi.domain.source.model

data class Source(
    val id: Long,
    val lang: String,
    val name: String,
    val supportsLatest: Boolean,
    val isStub: Boolean,
    val pin: Pins = Pins.unpinned,
    val isUsedLast: Boolean = false,
    // AM (KOMIKKU_BROWSE) -->
    // The source categories this source belongs to, and - on the extra copies
    // GetEnabledSources emits so a source can appear under each of them - the
    // one category that copy is listed under.
    val category: String? = null,
    val categories: Set<String> = emptySet(),
    // <-- AM (KOMIKKU_BROWSE)
) {

    val visualName: String
        get() = when {
            lang.isEmpty() -> name
            else -> "$name (${lang.uppercase()})"
        }

    val key: () -> String = {
        when {
            isUsedLast -> "$id-lastused"
            // AM (KOMIKKU_BROWSE)
            category != null -> "$id-$category"
            else -> "$id"
        }
    }
}
