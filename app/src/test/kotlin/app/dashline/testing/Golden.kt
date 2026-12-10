package app.dashline.testing

import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import java.io.File
import java.security.MessageDigest

/**
 * Golden-file fingerprints of v1 behaviour. Each test renders what it observed as readable text and
 * compares it with `src/test/resources/golden/<name>.txt`. A change in behaviour shows up as a diff.
 *
 * To accept an intended change: `./gradlew :app:testDebugUnitTest -PupdateGoldens`, then review the
 * golden diff in git like any other code change.
 */
object Golden {
    private val update = System.getProperty("dashline.updateGoldens") == "true"
    private val dir = File(System.getProperty("dashline.goldenDir") ?: "src/test/resources/golden")

    fun check(name: String, actual: String) {
        val file = File(dir, "$name.txt")
        val text = actual.trimEnd() + "\n"
        if (update) {
            file.parentFile.mkdirs()
            file.writeText(text)
            return
        }
        if (!file.exists()) fail("No golden for '$name'. Run with -PupdateGoldens to record it, then review it.")
        assertEquals("Golden '$name' changed (run with -PupdateGoldens if intended)", file.readText().replace("\r\n", "\n"), text)
    }
}

fun ByteArray.hex(): String = joinToString("") { "%02x".format(it.toInt() and 0xff) }

fun String.unhex(): ByteArray = chunked(2).map { it.toInt(16).toByte() }.toByteArray()

fun ByteArray.sha256(): String = MessageDigest.getInstance("SHA-256").digest(this).hex()

fun IntArray.sha256(): String {
    val bytes = ByteArray(size * 4)
    forEachIndexed { i, v ->
        bytes[i * 4] = (v ushr 24).toByte(); bytes[i * 4 + 1] = (v ushr 16).toByte()
        bytes[i * 4 + 2] = (v ushr 8).toByte(); bytes[i * 4 + 3] = v.toByte()
    }
    return bytes.sha256()
}

/** Polls [condition] until it holds or [timeoutMs] passes. */
fun awaitTrue(timeoutMs: Long = 5_000, message: String = "condition", condition: () -> Boolean) {
    val deadline = System.currentTimeMillis() + timeoutMs
    while (!condition()) {
        if (System.currentTimeMillis() > deadline) fail("Timed out waiting for $message")
        Thread.sleep(5)
    }
}
