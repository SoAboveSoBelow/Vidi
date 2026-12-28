package animiru.core.sqlite;

import dalvik.annotation.optimization.FastNative;

/**
 * SQLite as vidi_sqlite.c has it. Nothing here looks at what it is given: see
 * EncryptedSqliteDriver.
 *
 * What is called for every value of every row is @FastNative. What may read the disk or wait
 * for another connection is not to be, as that would have the whole app wait with it.
 */
final class NativeSqlite {

    static {
        System.loadLibrary("vidi_sqlite");
    }

    private NativeSqlite() {
    }

    /** A negative number is an error, and not a connection. {@code key} is null for one that is not encrypted. */
    static native long open(String path, byte[] key);

    static native int encryptInto(long connection, String path, byte[] key);

    static native void close(long connection);

    static native boolean inTransaction(long connection);

    static native int errorCode(long connection);

    static native String errorMessage(long connection);

    /** 0 if it could not be. */
    static native long prepare(long connection, String sql);

    static native int step(long statement);

    static native int reset(long statement);

    static native void finalizeStatement(long statement);

    @FastNative
    static native void clearBindings(long statement);

    @FastNative
    static native int bindBlob(long statement, int index, byte[] value);

    @FastNative
    static native int bindText(long statement, int index, String value);

    @FastNative
    static native int bindDouble(long statement, int index, double value);

    @FastNative
    static native int bindLong(long statement, int index, long value);

    @FastNative
    static native int bindNull(long statement, int index);

    @FastNative
    static native byte[] getBlob(long statement, int index);

    @FastNative
    static native String getText(long statement, int index);

    @FastNative
    static native double getDouble(long statement, int index);

    @FastNative
    static native long getLong(long statement, int index);

    @FastNative
    static native int columnType(long statement, int index);

    @FastNative
    static native int columnCount(long statement);

    @FastNative
    static native String columnName(long statement, int index);
}
