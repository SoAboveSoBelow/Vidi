// AM (KOMIKKU_BROWSE) -->
package eu.kanade.domain.source.interactor

import dev.zacsweers.metro.Inject
import eu.kanade.domain.source.service.SourcePreferences
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import tachiyomi.core.common.preference.getAndSet
import tachiyomi.core.common.preference.minusAssign
import tachiyomi.core.common.preference.plusAssign
import tachiyomi.domain.source.model.Source

/*
 * Source categories, ported from Komikku (SY). Both the category names and each source's
 * membership live in preferences, beside the pinned and disabled source sets they sit with
 * in the sources list. A membership is stored as "<sourceId>|<category>", which is why a
 * category name may not contain '|'.
 */

private const val MEMBERSHIP_SEPARATOR = '|'

@Inject
class GetSourceCategories(
    private val preferences: SourcePreferences,
) {
    fun subscribe(): Flow<List<String>> {
        return preferences.sourcesTabCategories.changes()
            .map { it.sortedWith(String.CASE_INSENSITIVE_ORDER) }
    }
}

@Inject
class SetSourceCategories(
    private val preferences: SourcePreferences,
) {
    fun await(source: Source, sourceCategories: List<String>) {
        val sourceIdString = source.id.toString()
        preferences.sourcesTabSourcesInCategories.getAndSet { memberships ->
            memberships.filterNot { it.substringBefore(MEMBERSHIP_SEPARATOR) == sourceIdString }.toSet() +
                sourceCategories.map { "$sourceIdString$MEMBERSHIP_SEPARATOR$it" }
        }
    }
}

@Inject
class CreateSourceCategory(
    private val preferences: SourcePreferences,
) {
    fun await(category: String): Result {
        if (category.isBlank() || MEMBERSHIP_SEPARATOR in category) {
            return Result.InvalidName
        }
        preferences.sourcesTabCategories += category
        return Result.Success
    }

    sealed interface Result {
        data object InvalidName : Result
        data object Success : Result
    }
}

@Inject
class RenameSourceCategory(
    private val preferences: SourcePreferences,
) {
    fun await(categoryOld: String, categoryNew: String): CreateSourceCategory.Result {
        if (categoryNew.isBlank() || MEMBERSHIP_SEPARATOR in categoryNew) {
            return CreateSourceCategory.Result.InvalidName
        }
        preferences.sourcesTabSourcesInCategories.getAndSet { memberships ->
            memberships.map {
                val separator = it.indexOf(MEMBERSHIP_SEPARATOR)
                if (separator != -1 && it.substring(separator + 1) == categoryOld) {
                    it.substring(0, separator + 1) + categoryNew
                } else {
                    it
                }
            }.toSet()
        }
        preferences.sourcesTabCategories.getAndSet { it - categoryOld + categoryNew }
        return CreateSourceCategory.Result.Success
    }
}

@Inject
class DeleteSourceCategory(
    private val preferences: SourcePreferences,
) {
    fun await(category: String) {
        preferences.sourcesTabSourcesInCategories.getAndSet { memberships ->
            memberships.filterNot { it.substringAfter(MEMBERSHIP_SEPARATOR) == category }.toSet()
        }
        preferences.sourcesTabCategories -= category
    }
}
// <-- AM (KOMIKKU_BROWSE)
