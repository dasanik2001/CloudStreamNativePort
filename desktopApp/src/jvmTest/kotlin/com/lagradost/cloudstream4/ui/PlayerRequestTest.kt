package com.lagradost.cloudstream4.ui

import com.lagradost.cloudstream3.MainAPI
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlayerRequestTest {
    private val stubApi = object : MainAPI() {}.apply { name = "StubProvider" }

    @Test
    fun localDownloadCanPlayWithoutLoadedProvider() {
        val file = Files.createTempFile("cs-download-offline-", ".mp4").toFile()
        try {
            val req = PlayerRequest("RemovedProvider", listOf(Playable("Episode 1", "ep1", file.absolutePath)), 0)
            assertTrue(canOpenInPlayer(req, api = null))
        } finally {
            file.delete()
        }
    }

    @Test
    fun missingLocalFileCannotPlayWithoutProvider() {
        val missing = File(Files.createTempDirectory("cs-missing-").toFile(), "gone.mp4")
        val req = PlayerRequest("RemovedProvider", listOf(Playable("Episode 1", "ep1", missing.absolutePath)), 0)
        assertFalse(canOpenInPlayer(req, api = null))
        missing.parentFile.delete()
    }

    @Test
    fun remoteItemRequiresLoadedProvider() {
        val req = PlayerRequest("StubProvider", listOf(Playable("Episode 1", "ep1", localFile = null)), 0)
        assertFalse(canOpenInPlayer(req, api = null))
        assertTrue(canOpenInPlayer(req, api = stubApi))
    }

    @Test
    fun outOfBoundsIndexCannotPlay() {
        val req = PlayerRequest("StubProvider", emptyList(), 0)
        assertFalse(canOpenInPlayer(req, api = stubApi))
    }
}
