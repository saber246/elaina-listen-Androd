package com.elainalisten

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.platform.app.InstrumentationRegistry
import com.elainalisten.data.CoverImages
import java.io.ByteArrayOutputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

class PersistentCoverTest {
    @Test fun cachedCoverIsPromotedAndMissingCoverIsFetchedDespiteKnownUrl() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val token = UUID.randomUUID().toString()
        val url = "https://example.test/$token.png"
        val work = "https://example.test/$token"
        val other = "$work-other"
        val png = ByteArrayOutputStream().use { out ->
            Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GREEN) }
                .compress(Bitmap.CompressFormat.PNG, 100, out)
            out.toByteArray()
        }
        val calls = AtomicInteger()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            calls.incrementAndGet()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).message("OK").code(200)
                .sentRequestAtMillis(System.currentTimeMillis()).receivedResponseAtMillis(System.currentTimeMillis())
                .header("Cache-Control", "max-age=600")
                .body(png.toResponseBody("image/png".toMediaType())).build()
        }.build()
        val covers = CoverImages(context, client)
        try {
            assertTrue(covers.load(url, 11))
            assertEquals(1, calls.get())
            covers.loader.memoryCache?.clear()
            val promoted = checkNotNull(covers.persist(work, url, 11))
            assertEquals(1, calls.get())
            assertTrue(promoted.isFile)
            assertTrue(promoted.canonicalPath.startsWith(context.filesDir.canonicalPath))
            assertEquals(promoted, covers.persist("$work#chapter", url, 11))
            assertNotNull(covers.persist(other, "$url?different", 11))
            assertEquals(2, calls.get())
        } finally {
            covers.savedCover(work)?.delete()
            covers.savedCover(other)?.delete()
        }
    }
}
