// AM (DUMMY_PASSWORD) -->
package eu.kanade.tachiyomi.util.system

import android.app.Application
import android.os.Build
import java.io.File

object ProcessName {

    fun current(): String = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        Application.getProcessName()
    } else {
        File("/proc/self/cmdline").readText().substringBefore('\u0000')
    }
}
// <-- AM (DUMMY_PASSWORD)
