package com.rpve.oneclick

import android.Manifest
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.Closeable
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class CameraUploadTest {
    @get:Rule(order = 0)
    val permissions: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.CAMERA)

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun photoUploadsConcurrentlyAndSurvivesSettingsAndActivityRecreation() {
        TestFtpServer().use { first ->
            TestFtpServer().use { second ->
                val model = configure(first, second)
                try {
                    compose.onNodeWithContentDescription("Take photo").assertIsEnabled().performClick()
                    assertTrue("First FTP transfer must start", first.received.await(30, TimeUnit.SECONDS))
                    assertTrue("Second FTP transfer must start before first finishes", second.received.await(30, TimeUnit.SECONDS))
                    val capture = model.uploads.captures.value.single()
                    assertTrue(capture.file.exists())
                    assertTrue(capture.active)
                    compose.onNodeWithContentDescription("Open upload settings").performClick()
                    compose.onNodeWithText("Upload targets").assertExists()
                    compose.activityRule.scenario.recreate()
                    compose.activityRule.scenario.onActivity {
                        assertSame(model, ViewModelProvider(it)[UploadViewModel::class.java])
                    }
                    assertTrue(capture.file.exists())
                    first.release.countDown()
                    second.release.countDown()
                    compose.waitUntil(30_000) { model.uploads.captures.value.singleOrNull()?.active == false }
                    assertTrue(model.uploads.captures.value.single().transfers.all { it.status == TransferStatus.SUCCEEDED })
                    assertFalse(capture.file.exists())
                    assertArrayEquals(first.bytes.get(), second.bytes.get())
                    assertTrue(first.bytes.get()!!.isNotEmpty())
                } finally {
                    clearTargets(model)
                }
            }
        }
    }

    @Test
    fun videoUsesStartTimeTargetsAndCanStopAfterAllTargetsAreDisabled() {
        TestFtpServer().use { first ->
            TestFtpServer().use { second ->
                val model = configure(first, second)
                try {
                    val captureDirectory = java.io.File(compose.activity.filesDir, "captures")
                    val previousFiles = captureDirectory.listFiles()?.toSet().orEmpty()
                    compose.onNodeWithText("VIDEO").performClick()
                    compose.onNodeWithContentDescription("Start recording").assertIsEnabled().performClick()
                    compose.waitUntil(30_000) {
                        compose.onAllNodes(androidx.compose.ui.test.hasContentDescription("Stop recording"))
                            .fetchSemanticsNodes().isNotEmpty()
                    }
                    compose.waitUntil(60_000) {
                        captureDirectory.listFiles()?.any {
                            it !in previousFiles && it.extension == "mp4" && it.length() > 4096
                        } == true
                    }
                    compose.runOnIdle { model.setEnabled("camera-test-a", false) }
                    compose.waitUntil(30_000) { !model.settings.value.saving }
                    compose.runOnIdle { model.setEnabled("camera-test-b", false) }
                    compose.waitUntil(30_000) { !model.settings.value.saving }
                    assertTrue(model.settings.value.targets.none { it.enabled })
                    compose.onNodeWithContentDescription("Stop recording").assertIsEnabled().performClick()
                    assertTrue(first.received.await(30, TimeUnit.SECONDS))
                    assertTrue(second.received.await(30, TimeUnit.SECONDS))
                    val capture = model.uploads.captures.value.single()
                    assertTrue(capture.file.name.endsWith(".mp4"))
                    first.release.countDown()
                    second.release.countDown()
                    compose.waitUntil(30_000) { model.uploads.captures.value.singleOrNull()?.active == false }
                    assertTrue(model.uploads.captures.value.single().transfers.all { it.status == TransferStatus.SUCCEEDED })
                    assertFalse(capture.file.exists())
                    val receivedVideo = java.io.File.createTempFile("received-video", ".mp4", compose.activity.cacheDir)
                    val metadata = android.media.MediaMetadataRetriever()
                    try {
                        receivedVideo.writeBytes(first.bytes.get()!!)
                        metadata.setDataSource(receivedVideo.absolutePath)
                        assertEquals("yes", metadata.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO))
                    } finally {
                        metadata.release()
                        receivedVideo.delete()
                    }
                    compose.onNodeWithContentDescription("Start recording").assertIsNotEnabled()
                } finally {
                    clearTargets(model)
                }
            }
        }
    }

    private fun configure(first: TestFtpServer, second: TestFtpServer): UploadViewModel {
        lateinit var model: UploadViewModel
        compose.activityRule.scenario.onActivity { model = ViewModelProvider(it)[UploadViewModel::class.java] }
        compose.waitUntil(60_000) { model.settings.value.ready && !model.settings.value.saving }
        for ((id, server) in listOf("camera-test-a" to first, "camera-test-b" to second)) {
            compose.runOnIdle {
                model.saveTarget(
                    TargetConfig(id = id, name = id, type = DestinationType.FTP,
                        url = "ftp://127.0.0.1:${server.port}", username = "test", password = "test-only"),
                ) {}
            }
            compose.waitUntil(60_000) { !model.settings.value.saving }
            assertNull(model.settings.value.error)
            compose.runOnIdle { model.setEnabled(id, true) }
            compose.waitUntil(30_000) { !model.settings.value.saving }
            assertNull(model.settings.value.error)
        }
        compose.onNodeWithText("2 of 2 targets enabled").assertExists()
        return model
    }

    private fun clearTargets(model: UploadViewModel) {
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        context.getSharedPreferences("upload_targets", android.content.Context.MODE_PRIVATE).edit().clear().commit()
        listOf("camera-test-a", "camera-test-b").forEach { CredentialStore(context).delete("target-$it") }
        model.uploads.captures.value.forEach { it.file.delete() }
    }
}

/** A loopback-only FTP receiver that holds completion until the test releases it. */
private class TestFtpServer : Closeable {
    private val loopback = InetAddress.getByName("127.0.0.1")
    private val control = ServerSocket(0, 1, loopback)
    private val worker = Executors.newSingleThreadExecutor()
    private val connection = AtomicReference<Socket?>()
    private val dataServer = AtomicReference<ServerSocket?>()
    val received = CountDownLatch(1)
    val release = CountDownLatch(1)
    val bytes = AtomicReference<ByteArray?>()
    val port: Int get() = control.localPort

    private val task = worker.submit {
        control.accept().use { socket ->
            connection.set(socket)
            socket.soTimeout = 30_000
            val writer = socket.getOutputStream().bufferedWriter(Charsets.US_ASCII)
            fun reply(text: String) { writer.write("$text\r\n"); writer.flush() }
            reply("220 OneClick test FTP")
            val reader = socket.getInputStream().bufferedReader(Charsets.US_ASCII)
            while (true) {
                val line = reader.readLine() ?: break
                when (line.substringBefore(' ')) {
                    "USER" -> reply("331 Password required")
                    "PASS" -> reply("230 Logged in")
                    "TYPE" -> reply("200 Binary mode")
                    "PASV" -> {
                        val passive = ServerSocket(0, 1, loopback).also { it.soTimeout = 30_000 }
                        dataServer.set(passive)
                        reply("227 Entering Passive Mode (127,0,0,1,${passive.localPort / 256},${passive.localPort % 256})")
                    }
                    "STOR" -> {
                        reply("150 Ready for data")
                        dataServer.getAndSet(null)!!.use { passive ->
                            passive.accept().use { data ->
                                data.soTimeout = 30_000
                                bytes.set(data.getInputStream().readBytes())
                            }
                        }
                        received.countDown()
                        check(release.await(60, TimeUnit.SECONDS)) { "Test did not release FTP completion" }
                        reply("226 Upload complete")
                    }
                    "QUIT" -> { reply("221 Goodbye"); break }
                    else -> reply("502 Unsupported test command")
                }
            }
        }
    }

    override fun close() {
        release.countDown()
        control.close()
        connection.get()?.close()
        dataServer.get()?.close()
        task.cancel(true)
        worker.shutdownNow()
    }
}
