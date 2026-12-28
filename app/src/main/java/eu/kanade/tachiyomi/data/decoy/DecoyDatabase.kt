// AM (DUMMY_PASSWORD) -->
package eu.kanade.tachiyomi.data.decoy

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.execSQL
import kotlinx.coroutines.CancellationException

/**
 * Makes a copy of the library with some of it left out.
 *
 * By what is let into it rather than what is taken out: a table is only filled if it is
 * known here, or by its foreign keys, whose rows it belongs to. One added later is left
 * empty until someone has thought about it.
 */
internal class DecoyDatabase(
    /** A new, empty database. */
    private val copy: SQLiteConnection,
    private val shownSources: Set<Long>,
    /** Entries with downloads by source and the key of their url, and whether any is encrypted. */
    private val downloads: Map<Pair<Long, Long>, Boolean>,
    private val keyOf: (url: String) -> Long,
    /** Asked now and then on the way. Whoever has it stop does away with what there is. */
    private val isWanted: () -> Boolean = { true },
) {

    class Made(
        /** Those of [downloads] that are left out. */
        val hiddenDownloads: Set<Pair<Long, Long>>,
        val hiddenLocalEntries: Set<String>,
    )

    private class Entry(val source: Long, val url: String, val isInLibrary: Boolean)

    fun fillFrom(path: String, isEncrypted: Boolean): Made {
        copy.execSQL("PRAGMA journal_mode = OFF")
        copy.execSQL("PRAGMA synchronous = OFF")
        copy.execSQL("PRAGMA foreign_keys = OFF")
        // What is deleted again below is not to be left lying in the file.
        copy.execSQL("PRAGMA secure_delete = ON")
        // AM (ENCRYPTED_DATABASE): with the key that this one has, unless told that there is none.
        val key = if (isEncrypted) "" else " KEY ''"
        copy.prepare("ATTACH DATABASE ? AS whole$key").use {
            it.bindText(1, path)
            it.step()
        }
        // One transaction, so that all of it is read as it was at one moment.
        copy.execSQL("BEGIN")
        val entries = HashMap<Long, Entry>()
        query("SELECT _id, source, url, favorite FROM whole.animes") {
            entries[it.getLong(0)] = Entry(it.getLong(1), it.getText(2), it.getLong(3) != 0L)
        }
        val related = related()
        val hidden = spread(hiddenAmong(entries), related)
        val shown = spread(usedAmong(entries), related) - hidden
        fillIds("shown_entries", shown)
        fillIds("shown_sources", shownSources)
        copyTables()
        tidy()
        copyRest()
        val version = longs("PRAGMA whole.user_version").first()
        copy.execSQL("PRAGMA main.user_version = $version")
        copy.execSQL("COMMIT")
        copy.execSQL("DETACH DATABASE whole")

        val shownDownloads = shown.mapNotNullTo(HashSet()) { id -> entries[id]?.let { it.source to keyOf(it.url) } }
        return Made(
            hiddenDownloads = downloads.keys - shownDownloads,
            hiddenLocalEntries = hidden.mapNotNullTo(HashSet()) { id ->
                entries[id]?.takeIf { it.source == LOCAL_SOURCE }?.url
            },
        )
    }

    /** Those that are 18+ by the rules of IsAdultContent, encrypted, or of a source that is not shown. */
    private fun hiddenAmong(entries: Map<Long, Entry>): Set<Long> {
        val isAdult = HashMap<Long, Boolean>()
        query("SELECT anime_id, MAX(adult) FROM whole.anime_sync WHERE adult IS NOT NULL GROUP BY anime_id") {
            isAdult[it.getLong(0)] = it.getLong(1) != 0L
        }
        // After, as the user's own answer is the one that counts.
        query("SELECT anime_id, adult FROM whole.anime_adult_override") {
            isAdult[it.getLong(0)] = it.getLong(1) != 0L
        }
        val encryptedLocal = longs(
            "SELECT DISTINCT anime_id FROM whole.episodes WHERE url LIKE '%.age' " +
                "AND anime_id IN (SELECT _id FROM whole.animes WHERE source = $LOCAL_SOURCE)",
        ).toSet()
        return entries.mapNotNullTo(HashSet()) { (id, entry) ->
            id.takeIf {
                entry.source !in shownSources || isAdult[id] == true || id in encryptedLocal ||
                    downloads[entry.source to keyOf(entry.url)] == true
            }
        }
    }

    /** Those there is any trace of in Vidi. The rest were only ever browsed past. */
    private fun usedAmong(entries: Map<Long, Entry>): Set<Long> {
        val used = HashSet<Long>()
        entries.forEach { (id, entry) ->
            if (entry.isInLibrary || (entry.source to keyOf(entry.url)) in downloads) used += id
        }
        used += longs(
            "SELECT DISTINCT anime_id FROM whole.episodes WHERE _id IN (SELECT episode_id FROM whole.history) " +
                "UNION SELECT anime_id FROM whole.queue_blocks WHERE anime_id IS NOT NULL " +
                "UNION SELECT anime_id FROM whole.queue_items WHERE anime_id IS NOT NULL " +
                "UNION SELECT anime_id FROM whole.planned_downloads " +
                "UNION SELECT anime_id FROM whole.trashed_items",
        )
        return used
    }

    /** Entries that make up one between them: merged, or seasons of the same. */
    private fun related(): Map<Long, List<Long>> {
        val related = HashMap<Long, MutableList<Long>>()
        query(
            "SELECT merge_parent_id, anime_id FROM whole.merge_children " +
                "UNION SELECT parent_id, _id FROM whole.animes WHERE parent_id IS NOT NULL",
        ) {
            val (one, other) = it.getLong(0) to it.getLong(1)
            related.getOrPut(one) { ArrayList() } += other
            related.getOrPut(other) { ArrayList() } += one
        }
        return related
    }

    /** With everything [related] to any of them. */
    private fun spread(ids: Set<Long>, related: Map<Long, List<Long>>): Set<Long> {
        val all = HashSet(ids)
        val left = ArrayDeque(ids)
        while (left.isNotEmpty()) {
            related[left.removeFirst()].orEmpty().forEach { if (all.add(it)) left += it }
        }
        return all
    }

    private fun fillIds(name: String, ids: Set<Long>) {
        copy.execSQL("CREATE TEMP TABLE $name(id INTEGER NOT NULL PRIMARY KEY)")
        copy.prepare("INSERT INTO temp.$name(id) VALUES (?)").use { insert ->
            ids.forEach {
                insert.bindLong(1, it)
                insert.step()
                insert.reset()
            }
        }
    }

    private class ForeignKey(val column: String, val table: String, val target: String)

    private fun copyTables() {
        val tables = LinkedHashMap<String, List<ForeignKey>>()
        val statements = ArrayList<String>()
        query("SELECT name, sql FROM whole.sqlite_master WHERE type = 'table' AND $IS_OWN") {
            tables[it.getText(0)] = emptyList()
            statements += it.getText(1)
        }
        statements.forEach(copy::execSQL)
        tables.keys.toList().forEach { table ->
            val keys = ArrayList<ForeignKey>()
            query("SELECT \"from\", \"table\", \"to\" FROM pragma_foreign_key_list('$table', 'main')") {
                keys += ForeignKey(it.getText(0), it.getText(1), if (it.isNull(2)) "_id" else it.getText(2))
            }
            tables[table] = keys
        }
        // Each after those it refers to, which by then only have the rows that are shown.
        while (tables.isNotEmpty()) {
            val next = tables.entries.firstOrNull { (table, keys) ->
                keys.none { it.table != table && it.table in tables }
            } ?: break
            val (table, keys) = next.toPair()
            tables -= table
            val condition = conditionFor(table, keys) ?: continue
            if (!isWanted()) throw CancellationException("Not wanted any more")
            copy.execSQL("INSERT INTO main.\"$table\" SELECT * FROM whole.\"$table\" WHERE $condition")
        }
    }

    /** Which rows of [table] are shown, or null for none. */
    private fun conditionFor(table: String, keys: List<ForeignKey>): String? {
        if (table == "animes") return "_id IN (SELECT id FROM temp.shown_entries)"
        if (table == "sources") return "_id IN (SELECT id FROM temp.shown_sources)"
        if (table in ALWAYS_SHOWN) return "1"
        val columns = HashSet<String>()
        query("SELECT name FROM pragma_table_info('$table', 'main')") { columns += it.getText(0) }
        val conditions = keys.mapTo(ArrayList()) {
            "(\"${it.column}\" IS NULL OR \"${it.column}\" IN (SELECT \"${it.target}\" FROM main.\"${it.table}\"))"
        }
        for (column in listOf("source", "source_id")) {
            if (column in columns) conditions += "$column IN (SELECT id FROM temp.shown_sources)"
        }
        if ("anime_id" in columns && keys.none { it.column == "anime_id" }) {
            conditions += "anime_id IN (SELECT id FROM temp.shown_entries)"
        }
        // A video from outside of Vidi, of which nothing is known.
        if (table == "queue_items") conditions += "uri IS NULL"
        return conditions.joinToString(" AND ").ifEmpty { null }
    }

    private fun tidy() {
        // A name of a category can say what was in it.
        copy.execSQL(
            "DELETE FROM main.categories WHERE _id > 0 " +
                "AND _id IN (SELECT category_id FROM whole.animes_categories) " +
                "AND _id NOT IN (SELECT category_id FROM main.animes_categories)",
        )
        copy.execSQL(
            "DELETE FROM main.queue_blocks WHERE anime_id IS NULL " +
                "AND _id NOT IN (SELECT block_id FROM main.queue_items)",
        )
    }

    /** Indexes, triggers and views: last, as filling a table is slower with them. */
    private fun copyRest() {
        val statements = ArrayList<String>()
        query(
            "SELECT sql FROM whole.sqlite_master WHERE type <> 'table' AND $IS_OWN " +
                "ORDER BY type = 'trigger', type = 'view', rowid",
        ) { statements += it.getText(0) }
        statements.forEach(copy::execSQL)
    }

    private fun longs(sql: String): List<Long> = ArrayList<Long>().also { all -> query(sql) { all += it.getLong(0) } }

    private inline fun query(sql: String, onRow: (SQLiteStatement) -> Unit) {
        copy.prepare(sql).use { while (it.step()) onRow(it) }
    }

    private companion object {
        const val LOCAL_SOURCE = 0L

        /** Not what SQLite keeps for itself, or makes along with a table. */
        const val IS_OWN = "sql IS NOT NULL AND name NOT LIKE 'sqlite\\_%' ESCAPE '\\'"

        /** These say nothing about any entry. */
        val ALWAYS_SHOWN = setOf("categories", "custom_buttons", "extension_store")
    }
}
// <-- AM (DUMMY_PASSWORD)
