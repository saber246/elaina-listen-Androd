package com.elainalisten.comic.image

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext

internal object JmPageRestoration {
    data class Strip(val sourceTop: Int, val targetTop: Int, val height: Int)

    fun count(chapter: Long, threshold: Long, fileName: String): Int {
        if (chapter < threshold) return 0
        if (chapter < 268850) return 10
        val digest = MessageDigest.getInstance("MD5").digest("$chapter$fileName".toByteArray(Charsets.UTF_8))
        val lastHex = "0123456789abcdef"[digest.last().toInt() and 15]
        return 2 * (lastHex.code % if (chapter < 421926) 10 else 8) + 2
    }

    fun strips(height: Int, count: Int): List<Strip> {
        require(count in 2..20 && height >= count)
        val each = height / count
        val extra = height % count
        return List(count) { index ->
            Strip(height - (index + 1) * each - extra,
                if (index == 0) 0 else index * each + extra, each + if (index == 0) extra else 0)
        }
    }

    @Suppress("DEPRECATION")
    suspend fun decode(file: File, count: Int, maxWidth: Int = 1440): Bitmap {
        val decoder = BitmapRegionDecoder.newInstance(file.path, false)
        try {
            val mapping = strips(decoder.height, count)
            var sample = 1
            while (decoder.width / sample > maxWidth ||
                (decoder.width / sample).toLong() * (decoder.height / sample) > 3_000_000L) sample *= 2
            val width = (decoder.width / sample).coerceAtLeast(1)
            val height = (decoder.height / sample).coerceAtLeast(count)
            val output = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            try {
                val canvas = Canvas(output)
                val paint = Paint(Paint.FILTER_BITMAP_FLAG)
                var bottom = 0
                for ((index, strip) in mapping.withIndex()) {
                    coroutineContext.ensureActive()
                    val piece = decoder.decodeRegion(Rect(0, strip.sourceTop, decoder.width, strip.sourceTop + strip.height),
                        BitmapFactory.Options().apply { inSampleSize = sample }) ?: throw IOException("禁漫切块不可读")
                    try {
                        val top = bottom
                        bottom = ((strip.targetTop + strip.height).toLong() * height / decoder.height).toInt()
                            .coerceIn(top + 1, height - (count - index - 1))
                        canvas.drawBitmap(piece, null, Rect(0, top, width, bottom), paint)
                    } finally {
                        piece.recycle()
                    }
                }
                return output
            } catch (failure: Exception) {
                output.recycle()
                throw failure
            }
        } finally {
            decoder.recycle()
        }
    }
}
