LOCAL_PATH := $(call my-dir)

include $(CLEAR_VARS)

LOCAL_MODULE := vidi_sqlite
LOCAL_SRC_FILES := vidi_sqlite.c sqlite3mc/sqlite3mc_amalgamation.c

# In debug builds too, which would otherwise be many times slower.
LOCAL_CFLAGS := -O2 -DNDEBUG -fvisibility=hidden -w

# As the androidx.sqlite library that this takes the place of.
LOCAL_CFLAGS += \
    -DHAVE_USLEEP=1 \
    -DSQLITE_DEFAULT_MEMSTATUS=0 \
    -DSQLITE_ENABLE_COLUMN_METADATA=1 \
    -DSQLITE_ENABLE_FTS3=1 \
    -DSQLITE_ENABLE_FTS3_PARENTHESIS=1 \
    -DSQLITE_ENABLE_FTS4=1 \
    -DSQLITE_ENABLE_FTS5=1 \
    -DSQLITE_ENABLE_MATH_FUNCTIONS=1 \
    -DSQLITE_ENABLE_NORMALIZE=1 \
    -DSQLITE_ENABLE_RTREE=1 \
    -DSQLITE_ENABLE_STAT4=1 \
    -DSQLITE_OMIT_LOAD_EXTENSION=1 \
    -DSQLITE_THREADSAFE=2

# Temporary files are not encrypted, so there are to be none.
LOCAL_CFLAGS += -DSQLITE_TEMP_STORE=3

include $(BUILD_SHARED_LIBRARY)
