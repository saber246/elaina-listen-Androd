package com.elainalisten.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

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
}
