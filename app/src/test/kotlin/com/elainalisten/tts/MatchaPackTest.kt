package com.elainalisten.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking

class MatchaPackTest {
    @Test fun manifestHasPinnedHttpsAndSizes() {
        assertEquals(7, MatchaPack.files.size)
        assertTrue(MatchaPack.files.all { it.url.startsWith("https://") && it.size > 0 &&
            it.sha256.matches(Regex("[0-9a-f]{64}")) })
        assertTrue(MatchaPack.expectedBytes > 120_000_000)
    }

    @Test fun incompletePackNeverBecomesInstalled() {
        val folder = createTempDirectory("matcha-pack-test-").toFile()
        try {
            assertFalse(MatchaPack.isInstalled(folder))
            File(folder, MatchaPack.files.first().name).writeText("incomplete")
            assertFalse(MatchaPack.isInstalled(folder))
        } finally {
            folder.listFiles()?.forEach(File::delete)
            folder.delete()
        }
    }

    @Test fun checksumFailureAndCancellationNeverEnablePackAndRetryCanInstall() = runBlocking {
        val directory = createTempDirectory("matcha-pack-install-").toFile()
        val entry = PackFile("sample", "https://example.test/sample", 3,
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad")
        val manifest = listOf(entry)
        val marker = File(directory, "installed-v1")
        try {
            val bad = runCatching {
                MatchaPack.installFiles(directory, manifest, { _, _ -> }) { _, output, _ -> output.writeText("bad") }
            }
            assertTrue(bad.isFailure)
            assertFalse(marker.exists())
            val cancelled = runCatching {
                MatchaPack.installFiles(directory, manifest, { _, _ -> }) { _, output, _ ->
                    output.writeText("abc")
                    throw CancellationException()
                }
            }
            assertTrue(cancelled.exceptionOrNull() is CancellationException)
            assertFalse(marker.exists())
            MatchaPack.installFiles(directory, manifest, { _, _ -> }) { _, output, _ -> output.writeText("abc") }
            assertTrue(marker.isFile)
            assertEquals("abc", File(directory, entry.name).readText())
        } finally {
            File(directory, entry.name).delete()
            File(directory, "${entry.name}.part").delete()
            marker.delete()
            directory.delete()
        }
    }
}
