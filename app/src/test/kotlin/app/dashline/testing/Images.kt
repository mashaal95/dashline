package app.dashline.testing

import android.graphics.Bitmap
import java.io.File

/** v1 reference pictures, stored as lossless PNG beside the text goldens. */
object ReferenceImages {
    private val dir = File(System.getProperty("dashline.goldenDir") ?: "src/test/resources/golden")
    private val update = System.getProperty("dashline.updateGoldens") == "true"

    fun record(name: String, argb: IntArray, w: Int, h: Int) {
        if (!update) return
        File(dir, "$name.png").outputStream().use { argbToBitmap(argb, w, h).compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    fun load(name: String): IntArray = decodeArgb(File(dir, "$name.png").readBytes()).first
}
