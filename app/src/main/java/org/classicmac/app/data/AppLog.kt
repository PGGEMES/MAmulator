package org.classicmac.app.data

import android.content.Context
import android.util.Log
import java.io.File
import java.io.IOException
import java.time.Instant

class AppLog(context: Context) {
    val file = File(context.filesDir, "classicmac.log")

    fun write(message: String, error: Throwable? = null) {
        if (error == null) Log.i("ClassicMac", message) else Log.w("ClassicMac", message, error)
        synchronized(fileLock) {
            try {
                val detail = error?.let { " (${it.javaClass.simpleName})" }.orEmpty()
                val line = "${Instant.now()} $message$detail\n"
                if (file.length() >= 512 * 1024) file.writeText(line) else file.appendText(line)
            } catch (error: IOException) {
                Log.w("ClassicMac", "Log file unavailable", error)
            }
        }
    }

    private companion object {
        val fileLock = Any()
    }
}
