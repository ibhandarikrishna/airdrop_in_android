package com.localshare.app.data

import org.junit.Assert.assertEquals
import org.junit.Test

class SanitizeNameTest {

    @Test
    fun longNamesKeepTheirExtension() {
        assertEquals("a".repeat(116) + ".jpg", TransferStore.sanitizeName("a".repeat(200) + ".jpg"))
    }

    @Test
    fun longNamesWithoutARealExtensionAreJustCut() {
        assertEquals("a".repeat(120), TransferStore.sanitizeName("a".repeat(200)))
        assertEquals("a." + "b".repeat(118), TransferStore.sanitizeName("a." + "b".repeat(200)))
    }

    @Test
    fun cuttingNeverSplitsAnEmoji() {
        assertEquals("a".repeat(115) + ".jpg", TransferStore.sanitizeName("a".repeat(115) + "\uD83D\uDE00".repeat(20) + ".jpg"))
    }
}
