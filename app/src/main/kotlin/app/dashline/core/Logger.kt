package app.dashline.core

import android.util.Log

/** One logcat tag for everything, so a shared log is easy to read. */
object Logger {
    const val TAG = "Dashline"
    fun d(message: String) { Log.d(TAG, message) }
    fun i(message: String) { Log.i(TAG, message) }
    fun w(message: String, error: Throwable? = null) { Log.w(TAG, message, error) }
    fun e(message: String, error: Throwable? = null) { Log.e(TAG, message, error) }
}
