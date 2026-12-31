// AM (KOMIKKU_BROWSE) -->
package tachiyomi.domain.source.model

import eu.kanade.tachiyomi.animesource.model.AnimeFilter
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * The filter sheet's state as a saved search keeps it.
 *
 * Restored by NAME, not by position. Komikku zips a saved array against the live filter list
 * index by index, so an extension that inserts, removes or reorders a filter shifts every later
 * value onto the wrong filter, silently. Here each saved value finds the live filter of the same
 * kind and name (nested the same way for groups) and anything that no longer exists is skipped,
 * which is also how [listingKeyOf] identifies a filter.
 *
 * Select and sort values are kept as the option's label - what the sheet shows - with the index
 * only as a fallback for duplicate labels, so an extension adding an option to the middle of a
 * list does not move a saved choice onto its neighbour.
 */
object SavedSearchFilters {

    private val json = Json {
        ignoreUnknownKeys = true
        classDiscriminator = "type"
    }

    private val listSerializer = ListSerializer(Saved.serializer())

    fun encode(filters: AnimeFilterList): String {
        return json.encodeToString(listSerializer, filters.mapNotNull { it.toSaved() })
    }

    // AM (A_SEARCH_IS_A_PAGE) -->
    /**
     * Only what [filters] have changed from [defaults], which is [encode] of a fresh list, and
     * which [applyTo] onto a fresh list restores the rest of by leaving it alone.
     *
     * For a listing on the back stack: the stack is written into the activity's saved state,
     * whose size is limited, and a source with thousands of tags would spend it on their being off.
     */
    fun encodeChanged(filters: AnimeFilterList, defaults: String): String {
        val before = runCatching { json.decodeFromString(listSerializer, defaults) }.getOrDefault(emptyList())
        return json.encodeToString(listSerializer, changed(filters.mapNotNull { it.toSaved() }, before))
    }

    private fun changed(now: List<Saved>, before: List<Saved>): List<Saved> {
        fun key(saved: Saved) = saved::class to saved.name
        val count = now.groupingBy(::key).eachCount()
        val default = before.associateBy(::key)
        return now.filterNot {
            // Filters sharing a name are paired up in order, so none of them may be left out.
            count[key(it)] == 1 && it == default[key(it)]
        }.map {
            val group = default[key(it)] as? Group
            if (it is Group && group != null && count[key(it)] == 1) {
                it.copy(children = changed(it.children, group.children))
            } else {
                it
            }
        }
    }
    // <-- AM (A_SEARCH_IS_A_PAGE)

    /**
     * Applies [encoded] onto [filters], which should be a fresh list from the source, and returns
     * whether it could be read at all. Values whose filter is gone are dropped, not an error.
     */
    fun applyTo(filters: AnimeFilterList, encoded: String): Boolean {
        val saved = runCatching { json.decodeFromString(listSerializer, encoded) }.getOrNull() ?: return false
        applySaved(filters.toList(), saved)
        return true
    }

    @Serializable
    private sealed interface Saved {
        val name: String
    }

    @Serializable
    @SerialName("checkbox")
    private data class CheckBox(override val name: String, val state: Boolean) : Saved

    @Serializable
    @SerialName("tristate")
    private data class TriState(override val name: String, val state: Int) : Saved

    @Serializable
    @SerialName("text")
    private data class Text(override val name: String, val state: String) : Saved

    @Serializable
    @SerialName("select")
    private data class Select(override val name: String, val label: String, val index: Int) : Saved

    @Serializable
    @SerialName("sort")
    private data class Sort(
        override val name: String,
        val label: String?,
        val index: Int?,
        val ascending: Boolean,
    ) : Saved

    @Serializable
    @SerialName("group")
    private data class Group(override val name: String, val children: List<Saved>) : Saved

    private fun AnimeFilter<*>.toSaved(): Saved? = when (this) {
        is AnimeFilter.Header, is AnimeFilter.Separator -> null
        is AnimeFilter.CheckBox -> CheckBox(name, state)
        is AnimeFilter.TriState -> TriState(name, state)
        is AnimeFilter.Text -> Text(name, state)
        is AnimeFilter.Select<*> -> Select(name, values.getOrNull(state).toString(), state)
        is AnimeFilter.Sort -> Sort(
            name = name,
            label = state?.let { values.getOrNull(it.index) },
            index = state?.index,
            ascending = state?.ascending ?: false,
        )
        is AnimeFilter.Group<*> -> Group(name, state.filterIsInstance<AnimeFilter<*>>().mapNotNull { it.toSaved() })
    }

    private fun applySaved(live: List<AnimeFilter<*>>, saved: List<Saved>) {
        // Consumed in order, so two filters sharing a name and kind still pair up one to one.
        val unclaimed = live.toMutableList()
        saved.forEach { value ->
            val target = unclaimed.firstOrNull { it.name == value.name && it.isKindOf(value) } ?: return@forEach
            unclaimed.remove(target)
            target.restore(value)
        }
    }

    private fun AnimeFilter<*>.isKindOf(saved: Saved): Boolean = when (saved) {
        is CheckBox -> this is AnimeFilter.CheckBox
        is TriState -> this is AnimeFilter.TriState
        is Text -> this is AnimeFilter.Text
        is Select -> this is AnimeFilter.Select<*>
        is Sort -> this is AnimeFilter.Sort
        is Group -> this is AnimeFilter.Group<*>
    }

    private fun AnimeFilter<*>.restore(saved: Saved) {
        when {
            this is AnimeFilter.CheckBox && saved is CheckBox -> state = saved.state
            this is AnimeFilter.TriState && saved is TriState -> state = saved.state
            this is AnimeFilter.Text && saved is Text -> state = saved.state
            this is AnimeFilter.Select<*> && saved is Select ->
                values.indexOfOption(saved.label, saved.index)?.let { state = it }
            this is AnimeFilter.Sort && saved is Sort -> {
                val index = saved.label?.let { values.indexOfOption(it, saved.index) }
                state = index?.let { AnimeFilter.Sort.Selection(it, saved.ascending) }
            }
            this is AnimeFilter.Group<*> && saved is Group ->
                applySaved(state.filterIsInstance<AnimeFilter<*>>(), saved.children)
        }
    }

    /**
     * Where an option labelled [label] now is. The saved index decides between options that share
     * a label; an option whose label no longer exists is not guessed at.
     */
    private fun Array<out Any?>.indexOfOption(label: String, savedIndex: Int?): Int? {
        val matches = indices.filter { this[it].toString() == label }
        return when {
            matches.isEmpty() -> null
            savedIndex != null && savedIndex in matches -> savedIndex
            else -> matches.first()
        }
    }
}
// <-- AM (KOMIKKU_BROWSE)
