package app.dashline.diag

import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.content.FileProvider
import app.dashline.BuildConfig
import app.dashline.core.Logger
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** A rotating on-device copy of this app's log, shareable as a zip from Settings. */
object Diagnostics {
    private var logcat: Process? = null

    fun start(context: Context) {
        val dir = File(context.filesDir, "logs").apply { mkdirs() }
        runCatching {
            logcat = ProcessBuilder(
                "logcat", "-v", "threadtime", "-f", File(dir, "logcat.txt").absolutePath, "-r", "1024", "-n", "4",
            ).redirectErrorStream(true).start()
        }.onFailure { Logger.e("diag: logcat capture failed", it) }
        Logger.i("diag: Dashline ${BuildConfig.VERSION_NAME} on ${Build.MANUFACTURER} ${Build.MODEL} Android ${Build.VERSION.RELEASE}")
    }

    /** Zips the logs and opens the share sheet. */
    fun share(context: Context) {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val out = File(File(context.cacheDir, "share").apply { mkdirs() }, "dashline-logs-$stamp.zip")
        ZipOutputStream(out.outputStream().buffered()).use { zip ->
            File(context.filesDir, "logs").listFiles()?.sortedBy { it.name }?.forEach { f ->
                zip.putNextEntry(ZipEntry(f.name))
                f.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", out)
        val send = Intent(Intent.ACTION_SEND)
            .setType("application/zip")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(Intent.createChooser(send, "Share Dashline logs").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
