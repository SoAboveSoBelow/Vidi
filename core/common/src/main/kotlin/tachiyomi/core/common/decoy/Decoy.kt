// AM (DUMMY_PASSWORD) -->
package tachiyomi.core.common.decoy

import android.content.Context
import android.content.SharedPreferences
import androidx.preference.PreferenceManager
import tachiyomi.core.common.preference.Preference

/**
 * Whether what is open is the Vidi that the dummy password opens.
 *
 * That one has settings, a library and queues of its own, made without what is to be
 * hidden, and everything in it works on those as it always does. So what is hidden is
 * missing rather than filtered out, and a screen cannot forget to. What the two share, the
 * downloads folder and installed extensions, is held against [hidden].
 *
 * Everything that has settings or a library behind it is made anew as one gives way to the
 * other, see DecoySwitch. So neither goes on with something that was read from the other.
 */
object Decoy {

    /** What is on the phone and is not to be seen. */
    class Hidden(
        val sources: Set<Long>,
        val extensions: Set<String>,
        /** Those marked 18+ that the user has said are not. Any other is hidden, newer ones too. */
        val safeExtensions: Set<String>,
        /** Entries with downloads, as [downloadsOf]. */
        val downloads: Set<String>,
        /** Entries of the local source, by their url. */
        val localEntries: Set<String>,
    )

    @Volatile
    private var isActive: Boolean? = null

    @Volatile
    private var hidden: Hidden? = null

    fun isActive(context: Context): Boolean = isActive ?: synchronized(this) {
        isActive ?: realPreferences(context).getBoolean(ACTIVE, false).also { isActive = it }
    }

    /** What there is to hide, or null where nothing is hidden. */
    fun hidden(context: Context): Hidden? {
        if (!isActive(context)) return null
        return hidden ?: with(decoyPreferences(context)) {
            Hidden(
                sources = setOf(HIDDEN_SOURCES).mapNotNullTo(HashSet()) { it.toLongOrNull() },
                extensions = setOf(HIDDEN_EXTENSIONS),
                safeExtensions = setOf(SAFE_EXTENSIONS),
                downloads = setOf(HIDDEN_DOWNLOADS),
                localEntries = setOf(HIDDEN_LOCAL),
            )
        }.also { hidden = it }
    }

    private fun SharedPreferences.setOf(key: String): Set<String> = getStringSet(key, null).orEmpty()

    fun SharedPreferences.Editor.putHidden(hidden: Hidden): SharedPreferences.Editor =
        putStringSet(HIDDEN_SOURCES, hidden.sources.mapTo(HashSet()) { it.toString() })
            .putStringSet(HIDDEN_EXTENSIONS, hidden.extensions)
            .putStringSet(SAFE_EXTENSIONS, hidden.safeExtensions)
            .putStringSet(HIDDEN_DOWNLOADS, hidden.downloads)
            .putStringSet(HIDDEN_LOCAL, hidden.localEntries)

    fun downloadsOf(sourceId: Long, animeKey: Long): String = "$sourceId:$animeKey"

    /** What the file or store that is [name] is called for the one that is open. */
    fun nameOf(context: Context, name: String): String = if (isActive(context)) decoyNameOf(name) else name

    fun decoyNameOf(name: String): String = name + SUFFIX

    fun preferences(context: Context): SharedPreferences =
        if (isActive(context)) decoyPreferences(context) else realPreferences(context)

    fun realPreferences(context: Context): SharedPreferences = PreferenceManager.getDefaultSharedPreferences(context)

    fun decoyPreferences(context: Context): SharedPreferences =
        context.getSharedPreferences(decoyPreferencesName(context), Context.MODE_PRIVATE)

    fun decoyPreferencesName(context: Context): String = decoyNameOf("${context.packageName}_preferences")

    /** From here on, and written before this returns. For what is made anew after it. */
    fun setActive(context: Context, active: Boolean) = synchronized(this) {
        realPreferences(context).edit().putBoolean(ACTIVE, active).commit()
        hidden = null
        isActive = active
    }

    private const val SUFFIX = "_2"
    private val ACTIVE = Preference.appStateKey("is_second")
    private val HIDDEN_SOURCES = Preference.appStateKey("second_without_sources")
    private val HIDDEN_EXTENSIONS = Preference.appStateKey("second_without_extensions")
    private val SAFE_EXTENSIONS = Preference.appStateKey("second_with_extensions")
    private val HIDDEN_DOWNLOADS = Preference.appStateKey("second_without_downloads")
    private val HIDDEN_LOCAL = Preference.appStateKey("second_without_local")
}
// <-- AM (DUMMY_PASSWORD)
