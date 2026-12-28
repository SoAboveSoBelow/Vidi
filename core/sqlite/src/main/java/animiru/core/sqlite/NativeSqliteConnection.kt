// AM (ENCRYPTED_DATABASE) -->
package animiru.core.sqlite

import android.database.sqlite.SQLiteException
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement

/** As BundledSQLiteDriver's: for one thread at a time, which is up to whoever has it. */
internal class NativeSqliteConnection(path: String, key: ByteArray?) : SQLiteConnection {

    private val handle: Long = NativeSqlite.open(path, key)

    init {
        // An address can have its highest bit set, and an error code is a small number.
        if (handle in -MAX_ERROR_CODE..0) throw SQLiteException("Error code: ${-handle}, message: could not open $path")
    }

    private var isClosed = false

    /** Writes all there is in it to a new, encrypted database at [path]. This one is not to be encrypted. */
    fun encryptInto(path: String, key: ByteArray) {
        checkOpen()
        check(NativeSqlite.encryptInto(handle, path, key))
    }

    override fun inTransaction(): Boolean {
        checkOpen()
        return NativeSqlite.inTransaction(handle)
    }

    override fun prepare(sql: String): SQLiteStatement {
        checkOpen()
        val statement = NativeSqlite.prepare(handle, sql)
        // Neither is one for SQL with nothing in it, which is no error.
        if (statement == 0L) {
            check(NativeSqlite.errorCode(handle))
            throw SQLiteException("Error code: $MISUSE, message: there is no statement in it")
        }
        return NativeSqliteStatement(this, statement)
    }

    override fun close() {
        if (!isClosed) NativeSqlite.close(handle)
        isClosed = true
    }

    fun check(code: Int) {
        if (code != OK) {
            throw SQLiteException("Error code: $code, message: ${NativeSqlite.errorMessage(handle)}")
        }
    }

    private fun checkOpen() {
        if (isClosed) throw SQLiteException("Error code: $MISUSE, message: connection is closed")
    }

    companion object {
        const val OK = 0
        const val MISUSE = 21
        const val RANGE = 25
        private const val MAX_ERROR_CODE = 0xffffL
    }
}

internal class NativeSqliteStatement(
    private val connection: NativeSqliteConnection,
    private val handle: Long,
) : SQLiteStatement {

    private var isClosed = false

    /** Whether there is a row to read from. */
    private var hasRow = false

    /** Of that row. */
    private var columnCount = 0

    override fun step(): Boolean {
        checkOpen()
        hasRow = false
        return when (val code = NativeSqlite.step(handle)) {
            ROW -> {
                columnCount = NativeSqlite.columnCount(handle)
                hasRow = true
                true
            }
            DONE -> false
            else -> {
                connection.check(code)
                false
            }
        }
    }

    override fun reset() {
        checkOpen()
        hasRow = false
        // What it returns is what went wrong before, which has been said.
        NativeSqlite.reset(handle)
    }

    override fun clearBindings() {
        checkOpen()
        NativeSqlite.clearBindings(handle)
    }

    override fun close() {
        if (!isClosed) NativeSqlite.finalizeStatement(handle)
        isClosed = true
        hasRow = false
    }

    override fun bindBlob(index: Int, value: ByteArray) {
        checkOpen()
        connection.check(NativeSqlite.bindBlob(handle, index, value))
    }

    override fun bindText(index: Int, value: String) {
        checkOpen()
        connection.check(NativeSqlite.bindText(handle, index, value))
    }

    override fun bindDouble(index: Int, value: Double) {
        checkOpen()
        connection.check(NativeSqlite.bindDouble(handle, index, value))
    }

    override fun bindLong(index: Int, value: Long) {
        checkOpen()
        connection.check(NativeSqlite.bindLong(handle, index, value))
    }

    override fun bindNull(index: Int) {
        checkOpen()
        connection.check(NativeSqlite.bindNull(handle, index))
    }

    override fun getBlob(index: Int): ByteArray {
        checkColumn(index)
        return NativeSqlite.getBlob(handle, index)
    }

    override fun getText(index: Int): String {
        checkColumn(index)
        return NativeSqlite.getText(handle, index)
    }

    override fun getDouble(index: Int): Double {
        checkColumn(index)
        return NativeSqlite.getDouble(handle, index)
    }

    override fun getLong(index: Int): Long {
        checkColumn(index)
        return NativeSqlite.getLong(handle, index)
    }

    override fun isNull(index: Int): Boolean = getColumnType(index) == NULL

    override fun getColumnType(index: Int): Int {
        checkColumn(index)
        return NativeSqlite.columnType(handle, index)
    }

    override fun getColumnCount(): Int {
        checkOpen()
        // Not the same for good: a statement is made anew by SQLite when a table changes.
        return NativeSqlite.columnCount(handle)
    }

    override fun getColumnName(index: Int): String {
        if (index !in 0..<getColumnCount()) throw outOfRange()
        return NativeSqlite.columnName(handle, index)
    }

    private fun checkOpen() {
        if (isClosed) {
            throw SQLiteException("Error code: ${NativeSqliteConnection.MISUSE}, message: statement is closed")
        }
    }

    private fun checkColumn(index: Int) {
        if (!hasRow) {
            checkOpen()
            throw SQLiteException("Error code: ${NativeSqliteConnection.MISUSE}, message: no row")
        }
        if (index !in 0..<columnCount) throw outOfRange()
    }

    private fun outOfRange() =
        SQLiteException("Error code: ${NativeSqliteConnection.RANGE}, message: column index out of range")

    private companion object {
        const val ROW = 100
        const val DONE = 101
        const val NULL = 5
    }
}
// <-- AM (ENCRYPTED_DATABASE)
