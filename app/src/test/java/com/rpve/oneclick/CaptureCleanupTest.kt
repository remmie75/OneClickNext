package com.rpve.oneclick

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class CaptureCleanupTest {
    @Test
    fun deletesTransferredCapture() {
        val file = File.createTempFile("oneclick-capture", ".jpg")

        assertTrue(deleteTransferredCapture(file))
        assertFalse(file.exists())
    }

    @Test
    fun acceptsAlreadyDeletedCapture() {
        val file = File.createTempFile("oneclick-capture", ".jpg")
        assertTrue(file.delete())

        assertTrue(deleteTransferredCapture(file))
    }
}
