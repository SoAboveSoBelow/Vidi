/*
 * What NativeSqlite.java calls. Everything but the opening is one call to SQLite: what may
 * be called when, and what an error becomes, is up to EncryptedSqliteDriver.kt.
 */
#include <jni.h>
#include <stdint.h>
#include <string.h>

#include "sqlite3mc/sqlite3mc_amalgamation.h"

#define DB(handle) ((sqlite3 *) (intptr_t) (handle))
#define STMT(handle) ((sqlite3_stmt *) (intptr_t) (handle))
#define KEY_SIZE 32
#define AEGIS_256 4

/*
 * Spelled out, although it is what a new database would get now: an update of the library
 * is free to choose another, and could not open those there are.
 */
static int choose_cipher(sqlite3 *db) {
    if (sqlite3mc_config(db, "cipher", sqlite3mc_cipher_index("aegis")) <= 0) return SQLITE_ERROR;
    if (sqlite3mc_config_cipher(db, "aegis", "algorithm", AEGIS_256) != AEGIS_256) return SQLITE_ERROR;
    if (sqlite3mc_config_cipher(db, "aegis", "revision", 0) != 0) return SQLITE_ERROR;
    return SQLITE_OK;
}

/* A key to be used as it is. Anything else is taken for a password, and made slow to try. */
static const char RAW_KEY[] = {'r', 'a', 'w', ':', 'b', 'i', 'n', ':'};
#define RAW_KEY_SIZE (sizeof(RAW_KEY) + KEY_SIZE)

static int read_key(JNIEnv *env, jbyteArray key, unsigned char *raw) {
    if ((*env)->GetArrayLength(env, key) != KEY_SIZE) return SQLITE_MISUSE;
    memcpy(raw, RAW_KEY, sizeof(RAW_KEY));
    (*env)->GetByteArrayRegion(env, key, 0, KEY_SIZE, (jbyte *) raw + sizeof(RAW_KEY));
    return SQLITE_OK;
}

static int use_key(JNIEnv *env, sqlite3 *db, jbyteArray key) {
    unsigned char raw[RAW_KEY_SIZE];
    int rc = read_key(env, key, raw);
    if (rc == SQLITE_OK) rc = choose_cipher(db);
    if (rc == SQLITE_OK) rc = sqlite3_key_v2(db, "main", raw, sizeof(raw));
    memset(raw, 0, sizeof(raw));
    return rc;
}

/* The handle, or the error code made negative. */
static jlong native_open(JNIEnv *env, jclass type, jstring path, jbyteArray key) {
    const char *name = (*env)->GetStringUTFChars(env, path, NULL);
    if (name == NULL) return -SQLITE_NOMEM;
    sqlite3 *db = NULL;
    /* An address rather than a path is for native_encrypt_into. A path has no "file:" before it. */
    int rc = sqlite3_open_v2(name, &db, SQLITE_OPEN_READWRITE | SQLITE_OPEN_CREATE | SQLITE_OPEN_URI, NULL);
    (*env)->ReleaseStringUTFChars(env, path, name);
    if (rc == SQLITE_OK) sqlite3_extended_result_codes(db, 1);
    if (rc == SQLITE_OK && key != NULL) rc = use_key(env, db, key);
    if (rc != SQLITE_OK) {
        sqlite3_close_v2(db);
        return -(jlong) rc;
    }
    return (jlong) (intptr_t) db;
}

/*
 * Writes all there is in a database that is not encrypted to a new one at [path] that is.
 * The key goes along in the address, which is the one way there is to give VACUUM INTO one.
 */
static jint native_encrypt_into(JNIEnv *env, jclass type, jlong db, jstring path, jbyteArray key) {
    unsigned char raw[RAW_KEY_SIZE];
    char hex[2 * RAW_KEY_SIZE + 1];
    sqlite3_stmt *stmt = NULL;
    int rc = read_key(env, key, raw);
    if (rc == SQLITE_OK) rc = choose_cipher(DB(db));
    if (rc != SQLITE_OK) return rc;
    for (size_t i = 0; i < sizeof(raw); i++) sqlite3_snprintf(3, hex + 2 * i, "%02x", raw[i]);

    const char *name = (*env)->GetStringUTFChars(env, path, NULL);
    if (name == NULL) return SQLITE_NOMEM;
    sqlite3_str *address = sqlite3_str_new(NULL);
    sqlite3_str_appendall(address, "file:");
    for (const char *c = name; *c != 0; c++) {
        if (strchr("%?#", *c) != NULL) sqlite3_str_appendf(address, "%%%02x", *c);
        else sqlite3_str_appendchar(address, 1, *c);
    }
    sqlite3_str_appendf(address, "?hexkey=%s", hex);
    (*env)->ReleaseStringUTFChars(env, path, name);
    char *uri = sqlite3_str_finish(address);
    if (uri == NULL) return SQLITE_NOMEM;

    rc = sqlite3_prepare_v2(DB(db), "VACUUM INTO ?", -1, &stmt, NULL);
    if (rc == SQLITE_OK) rc = sqlite3_bind_text(stmt, 1, uri, -1, SQLITE_STATIC);
    if (rc == SQLITE_OK) rc = sqlite3_step(stmt);
    if (rc == SQLITE_DONE) rc = SQLITE_OK;
    sqlite3_finalize(stmt);
    memset(raw, 0, sizeof(raw));
    memset(hex, 0, sizeof(hex));
    memset(uri, 0, strlen(uri));
    sqlite3_free(uri);
    return rc;
}

static void native_close(JNIEnv *env, jclass type, jlong db) {
    sqlite3_close_v2(DB(db));
}

static jboolean native_in_transaction(JNIEnv *env, jclass type, jlong db) {
    return sqlite3_get_autocommit(DB(db)) ? JNI_FALSE : JNI_TRUE;
}

static jint native_error_code(JNIEnv *env, jclass type, jlong db) {
    return sqlite3_extended_errcode(DB(db));
}

static jstring native_error_message(JNIEnv *env, jclass type, jlong db) {
    /* UTF-16, as what JNI calls UTF-8 is not quite that. */
    const jchar *message = sqlite3_errmsg16(DB(db));
    jsize length = 0;
    if (message == NULL) return NULL;
    while (message[length] != 0) length++;
    return (*env)->NewString(env, message, length);
}

/* 0 if it could not be. */
static jlong native_prepare(JNIEnv *env, jclass type, jlong db, jstring sql) {
    sqlite3_stmt *stmt = NULL;
    jsize length = (*env)->GetStringLength(env, sql);
    const jchar *text = (*env)->GetStringChars(env, sql, NULL);
    if (text == NULL) return 0;
    int rc = sqlite3_prepare16_v2(DB(db), text, length * (int) sizeof(jchar), &stmt, NULL);
    (*env)->ReleaseStringChars(env, sql, text);
    return rc == SQLITE_OK ? (jlong) (intptr_t) stmt : 0;
}

static jint native_step(JNIEnv *env, jclass type, jlong stmt) {
    return sqlite3_step(STMT(stmt));
}

static jint native_reset(JNIEnv *env, jclass type, jlong stmt) {
    return sqlite3_reset(STMT(stmt));
}

static void native_clear_bindings(JNIEnv *env, jclass type, jlong stmt) {
    sqlite3_clear_bindings(STMT(stmt));
}

static void native_finalize(JNIEnv *env, jclass type, jlong stmt) {
    sqlite3_finalize(STMT(stmt));
}

static jint native_bind_blob(JNIEnv *env, jclass type, jlong stmt, jint index, jbyteArray value) {
    jsize size = (*env)->GetArrayLength(env, value);
    if (size == 0) return sqlite3_bind_zeroblob(STMT(stmt), index, 0);
    jbyte *bytes = (*env)->GetByteArrayElements(env, value, NULL);
    if (bytes == NULL) return SQLITE_NOMEM;
    int rc = sqlite3_bind_blob(STMT(stmt), index, bytes, size, SQLITE_TRANSIENT);
    (*env)->ReleaseByteArrayElements(env, value, bytes, JNI_ABORT);
    return rc;
}

static jint native_bind_text(JNIEnv *env, jclass type, jlong stmt, jint index, jstring value) {
    jsize length = (*env)->GetStringLength(env, value);
    const jchar *text = (*env)->GetStringChars(env, value, NULL);
    if (text == NULL) return SQLITE_NOMEM;
    int rc = sqlite3_bind_text16(STMT(stmt), index, text, length * (int) sizeof(jchar), SQLITE_TRANSIENT);
    (*env)->ReleaseStringChars(env, value, text);
    return rc;
}

static jint native_bind_double(JNIEnv *env, jclass type, jlong stmt, jint index, jdouble value) {
    return sqlite3_bind_double(STMT(stmt), index, value);
}

static jint native_bind_long(JNIEnv *env, jclass type, jlong stmt, jint index, jlong value) {
    return sqlite3_bind_int64(STMT(stmt), index, value);
}

static jint native_bind_null(JNIEnv *env, jclass type, jlong stmt, jint index) {
    return sqlite3_bind_null(STMT(stmt), index);
}

static jbyteArray native_get_blob(JNIEnv *env, jclass type, jlong stmt, jint index) {
    const void *blob = sqlite3_column_blob(STMT(stmt), index);
    jsize size = sqlite3_column_bytes(STMT(stmt), index);
    jbyteArray value = (*env)->NewByteArray(env, size);
    if (value != NULL && size > 0) (*env)->SetByteArrayRegion(env, value, 0, size, blob);
    return value;
}

static jstring native_get_text(JNIEnv *env, jclass type, jlong stmt, jint index) {
    static const jchar EMPTY = 0;
    const jchar *text = sqlite3_column_text16(STMT(stmt), index);
    if (text == NULL) return (*env)->NewString(env, &EMPTY, 0);
    return (*env)->NewString(env, text, sqlite3_column_bytes16(STMT(stmt), index) / (int) sizeof(jchar));
}

static jdouble native_get_double(JNIEnv *env, jclass type, jlong stmt, jint index) {
    return sqlite3_column_double(STMT(stmt), index);
}

static jlong native_get_long(JNIEnv *env, jclass type, jlong stmt, jint index) {
    return sqlite3_column_int64(STMT(stmt), index);
}

static jint native_column_type(JNIEnv *env, jclass type, jlong stmt, jint index) {
    return sqlite3_column_type(STMT(stmt), index);
}

static jint native_column_count(JNIEnv *env, jclass type, jlong stmt) {
    return sqlite3_column_count(STMT(stmt));
}

static jstring native_column_name(JNIEnv *env, jclass type, jlong stmt, jint index) {
    const jchar *name = sqlite3_column_name16(STMT(stmt), index);
    jsize length = 0;
    if (name == NULL) return NULL;
    while (name[length] != 0) length++;
    return (*env)->NewString(env, name, length);
}

/* @FastNative only takes effect on every Android there is for what is registered. */
static const JNINativeMethod METHODS[] = {
    {"open", "(Ljava/lang/String;[B)J", (void *) native_open},
    {"encryptInto", "(JLjava/lang/String;[B)I", (void *) native_encrypt_into},
    {"close", "(J)V", (void *) native_close},
    {"inTransaction", "(J)Z", (void *) native_in_transaction},
    {"errorCode", "(J)I", (void *) native_error_code},
    {"errorMessage", "(J)Ljava/lang/String;", (void *) native_error_message},
    {"prepare", "(JLjava/lang/String;)J", (void *) native_prepare},
    {"step", "(J)I", (void *) native_step},
    {"reset", "(J)I", (void *) native_reset},
    {"clearBindings", "(J)V", (void *) native_clear_bindings},
    {"finalizeStatement", "(J)V", (void *) native_finalize},
    {"bindBlob", "(JI[B)I", (void *) native_bind_blob},
    {"bindText", "(JILjava/lang/String;)I", (void *) native_bind_text},
    {"bindDouble", "(JID)I", (void *) native_bind_double},
    {"bindLong", "(JIJ)I", (void *) native_bind_long},
    {"bindNull", "(JI)I", (void *) native_bind_null},
    {"getBlob", "(JI)[B", (void *) native_get_blob},
    {"getText", "(JI)Ljava/lang/String;", (void *) native_get_text},
    {"getDouble", "(JI)D", (void *) native_get_double},
    {"getLong", "(JI)J", (void *) native_get_long},
    {"columnType", "(JI)I", (void *) native_column_type},
    {"columnCount", "(J)I", (void *) native_column_count},
    {"columnName", "(JI)Ljava/lang/String;", (void *) native_column_name},
};

JNIEXPORT jint JNI_OnLoad(JavaVM *vm, void *reserved) {
    JNIEnv *env = NULL;
    if ((*vm)->GetEnv(vm, (void **) &env, JNI_VERSION_1_6) != JNI_OK) return JNI_ERR;
    jclass type = (*env)->FindClass(env, "animiru/core/sqlite/NativeSqlite");
    if (type == NULL) return JNI_ERR;
    if ((*env)->RegisterNatives(env, type, METHODS, sizeof(METHODS) / sizeof(METHODS[0])) != JNI_OK) return JNI_ERR;
    return JNI_VERSION_1_6;
}
