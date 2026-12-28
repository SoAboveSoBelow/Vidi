package eu.kanade.tachiyomi.data.track.myanimelist.dto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class MALAnime(
    val id: Long,
    val title: String,
    val synopsis: String = "",
    @SerialName("num_episodes")
    val numEpisodes: Long,
    val mean: Double = -1.0,
    @SerialName("main_picture")
    val covers: MALAnimeCovers?,
    val status: String,
    @SerialName("media_type")
    val mediaType: String,
    @SerialName("start_date")
    val startDate: String?,
    val studios: List<MALStudioNode> = emptyList(),
    // AM (ADULT_NOTIFICATIONS)
    val rating: String? = null,
    val nsfw: String? = null,
)

// AM (ADULT_NOTIFICATIONS) -->
/**
 * MAL's verdict on whether a title is 18+: its "rx" (hentai) age rating, or an
 * NSFW level of "black". Null when the response carried neither field.
 */
fun malIsAdult(rating: String?, nsfw: String?): Boolean? {
    if (rating == null && nsfw == null) return null
    return rating == "rx" || nsfw == "black"
}
// <-- AM (ADULT_NOTIFICATIONS)

@Serializable
data class MALStudioNode(
    val name: String,
)

@Serializable
data class MALAnimeCovers(
    val large: String = "",
)
