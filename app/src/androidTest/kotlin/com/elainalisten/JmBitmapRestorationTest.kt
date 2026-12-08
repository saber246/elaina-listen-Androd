package com.elainalisten

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.platform.app.InstrumentationRegistry
import com.elainalisten.comic.image.JmPageRestoration
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class JmBitmapRestorationTest {
    @Test
    fun restoresUnevenStripsInCachedAndPinnedCopies() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val cache = File.createTempFile("jm-cache", ".png", context.cacheDir)
        val pinned = File.createTempFile("jm-offline", ".png", context.filesDir)
        val shuffled = Bitmap.createBitmap(8, 10, Bitmap.Config.ARGB_8888)
        try {
            for (y in 0 until 10) {
                val color = when (y) {
                    in 0..2 -> Color.BLUE
                    in 3..5 -> Color.GREEN
                    else -> Color.RED
                }
                for (x in 0 until shuffled.width) shuffled.setPixel(x, y, color)
            }
            cache.outputStream().use { shuffled.compress(Bitmap.CompressFormat.PNG, 100, it) }
            cache.copyTo(pinned, overwrite = true)
            for (file in listOf(cache, pinned)) {
                val restored = JmPageRestoration.decode(file, 3)
                try {
                    val colors = (0 until 10).map { restored.getPixel(0, it) }
                    assertEquals(List(4) { Color.RED } + List(3) { Color.GREEN } + List(3) { Color.BLUE }, colors)
                } finally {
                    restored.recycle()
                }
            }
        } finally {
            shuffled.recycle()
            cache.delete()
            pinned.delete()
        }
        Unit
    }
}
