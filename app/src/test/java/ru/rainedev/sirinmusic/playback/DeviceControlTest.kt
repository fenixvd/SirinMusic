package ru.rainedev.sirinmusic.playback

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.rainedev.sirinmusic.data.ApiException
import ru.rainedev.sirinmusic.data.DeviceCommand
import ru.rainedev.sirinmusic.data.DeviceCommandsReply

class DeviceControlTest {
    private class FakePlayback : DevicePlaybackCommands {
        var playSession: Pair<String, Boolean>? = null
        var seek: Double? = null
        var volume: Double? = null
        var nextCalls = 0
        var previousCalls = 0
        var pauseCalls = 0
        var resumeCalls = 0
        var failure: DeviceCommandError? = null

        private fun failIfNeeded() { failure?.let { throw it } }

        override suspend fun playSession(sessionId: String, autoplay: Boolean): DeviceCommandResult {
            failIfNeeded()
            playSession = sessionId to autoplay
            return DeviceCommandResult(mapOf("session_id" to sessionId, "track_id" to 42L, "playing" to autoplay))
        }

        override suspend fun pausePlayback(): DeviceCommandResult {
            failIfNeeded()
            pauseCalls++
            return DeviceCommandResult(mapOf("playing" to false, "track_id" to 42L))
        }

        override suspend fun resumePlayback(): DeviceCommandResult {
            failIfNeeded()
            resumeCalls++
            return DeviceCommandResult(mapOf("playing" to true, "track_id" to 42L))
        }

        override suspend fun seekTo(positionSec: Double): DeviceCommandResult {
            failIfNeeded()
            seek = positionSec
            return DeviceCommandResult(mapOf("position_sec" to positionSec, "track_id" to 42L))
        }

        override suspend fun nextTrack(): DeviceCommandResult {
            failIfNeeded()
            nextCalls++
            return DeviceCommandResult(mapOf("track_id" to 43L, "ended" to false))
        }

        override suspend fun previousTrack(): DeviceCommandResult {
            failIfNeeded()
            previousCalls++
            return DeviceCommandResult(mapOf("track_id" to 41L))
        }

        override suspend fun setVolume(level: Double): DeviceCommandResult {
            failIfNeeded()
            volume = level
            return DeviceCommandResult(mapOf("volume" to level))
        }
    }

    @Test fun playSessionCommandReadsSessionAndAutoplayAndSerializesResult() = runBlocking {
        val playback = FakePlayback()
        val command = DeviceCommand(
            id = "cmd-1",
            action = "play_session",
            payload = buildJsonObject {
                put("session_id", "session-1")
                put("autoplay", false)
            },
        )
        val ack = executeDeviceCommand(command, playback)
        assertTrue(ack.ok)
        assertEquals("session-1" to false, playback.playSession)
        val result = Json.parseToJsonElement(ack.result!!).jsonObject
        assertEquals("session-1", result.getValue("session_id").jsonPrimitive.content)
        assertEquals(42L, result.getValue("track_id").jsonPrimitive.content.toLong())
        assertEquals("false", result.getValue("playing").jsonPrimitive.content)
    }

    @Test fun deviceCommandRejectsInvalidNumbersButAcceptsExplicitZero() = runBlocking {
        val playback = FakePlayback()
        val seekAck = executeDeviceCommand(
            DeviceCommand("s", "seek", buildJsonObject { put("position_sec", "bad") }), playback,
        )
        assertEquals("bad_payload", seekAck.error)
        assertNull(playback.seek)
        val volumeAck = executeDeviceCommand(DeviceCommand("v", "volume", JsonObject(emptyMap())), playback)
        assertEquals("bad_payload", volumeAck.error)
        assertNull(playback.volume)
        assertTrue(executeDeviceCommand(DeviceCommand("v2", "volume", buildJsonObject { put("level", 0) }), playback).ok)
        assertEquals(0.0, playback.volume!!, 0.0)
        assertTrue(executeDeviceCommand(DeviceCommand("p", "pause"), playback).ok)
        assertTrue(executeDeviceCommand(DeviceCommand("r", "resume"), playback).ok)
        assertTrue(executeDeviceCommand(DeviceCommand("n", "next"), playback).ok)
        assertTrue(executeDeviceCommand(DeviceCommand("b", "previous"), playback).ok)
        assertEquals(1, playback.pauseCalls)
        assertEquals(1, playback.resumeCalls)
        assertEquals(1, playback.nextCalls)
        assertEquals(1, playback.previousCalls)
    }

    @Test fun malformedOrUnknownCommandsFailWithCodesWithoutTouchingPlayback() = runBlocking {
        val playback = FakePlayback()
        val badPlay = executeDeviceCommand(DeviceCommand("p", "play_session", JsonObject(emptyMap())), playback)
        assertFalse(badPlay.ok)
        assertEquals("bad_payload", badPlay.error)
        val malformed = DeviceCommand("bad", "play_session", buildJsonObject {
            put("session_id", "s")
            put("autoplay", "maybe")
        })
        assertEquals("bad_payload", executeDeviceCommand(malformed, playback).error)
        val unknown = executeDeviceCommand(DeviceCommand("u", "restart"), playback)
        assertFalse(unknown.ok)
        assertEquals("unknown_action", unknown.error)
        assertNull(playback.playSession)
    }

    @Test fun deviceControlRegistersDeduplicatesRedeliveryAndAcknowledges() = runBlocking {
        val command = DeviceCommand("cmd-1", "pause")
        val done = CompletableDeferred<Unit>()
        var registers = 0
        var polls = 0
        var executions = 0
        val acks = mutableListOf<DeviceCommandAck>()
        val api = object : DeviceControlApi {
            override suspend fun registerDevice(deviceId: String, name: String, kind: String, capabilities: List<String>) {
                registers++
            }
            override suspend fun pollDeviceCommands(deviceId: String, waitSeconds: Int): DeviceCommandsReply {
                polls++
                return when (polls) {
                    1 -> DeviceCommandsReply(listOf(command))
                    2 -> DeviceCommandsReply(listOf(command))
                    else -> { done.complete(Unit); awaitCancellation() }
                }
            }
            override suspend fun ackDeviceCommand(deviceId: String, commandId: String, ok: Boolean, error: String, result: String?) {
                acks.add(DeviceCommandAck(ok, error, result))
            }
        }
        val control = DeviceControl(
            api = api,
            deviceId = "android-test",
            deviceName = "Test",
            stillCurrent = { true },
            execute = {
                executions++
                DeviceCommandAck(true, result = """{"track_id":42}""")
            },
        )
        val job = launch { control.run() }
        withTimeout(2_000) { done.await() }
        job.cancelAndJoin()
        assertEquals(1, registers)
        assertEquals(1, executions)
        assertEquals(2, acks.size)
        assertTrue(acks.all { it.ok && it.result == """{"track_id":42}""" })
    }

    @Test fun redeliveryAfterRestartUsesSavedResult() = runBlocking {
        val dir = java.nio.file.Files.createTempDirectory("sirin-device").toFile()
        try {
            var executions = 0
            repeat(2) {
                var active = true
                val api = object : DeviceControlApi {
                    override suspend fun registerDevice(deviceId: String, name: String, kind: String, capabilities: List<String>) = Unit
                    override suspend fun pollDeviceCommands(deviceId: String, waitSeconds: Int) =
                        DeviceCommandsReply(listOf(DeviceCommand("same", "next")))
                    override suspend fun ackDeviceCommand(deviceId: String, commandId: String, ok: Boolean, error: String, result: String?) {
                        active = false
                        assertEquals("42", result)
                        if (it == 0) throw java.io.IOException("ACK lost")
                    }
                }
                DeviceControl(api, "device", "device", { active }, {
                    executions++
                    DeviceCommandAck(true, result = "42")
                }, journal = dir.resolve("acks.json")).run()
            }
            assertEquals(1, executions)
        } finally { dir.deleteRecursively() }
    }

    @Test fun failedExecutionIsAcknowledgedWithItsCode() = runBlocking {
        val command = DeviceCommand("cmd-fail", "resume")
        val acks = mutableListOf<DeviceCommandAck>()
        var polls = 0
        val api = object : DeviceControlApi {
            override suspend fun registerDevice(deviceId: String, name: String, kind: String, capabilities: List<String>) = Unit
            override suspend fun pollDeviceCommands(deviceId: String, waitSeconds: Int): DeviceCommandsReply {
                if (polls++ == 0) return DeviceCommandsReply(listOf(command))
                awaitCancellation()
            }
            override suspend fun ackDeviceCommand(deviceId: String, commandId: String, ok: Boolean, error: String, result: String?) {
                acks.add(DeviceCommandAck(ok, error, result))
            }
        }
        val control = DeviceControl(
            api = api,
            deviceId = "android-test",
            deviceName = "Test",
            stillCurrent = { true },
            execute = { DeviceCommandAck(false, "nothing_playing") },
            backoff = {},
        )
        val job = launch { control.run() }
        withTimeout(2_000) { while (acks.isEmpty()) kotlinx.coroutines.yield() }
        job.cancelAndJoin()
        val ack = acks.single()
        assertFalse(ack.ok)
        assertEquals("nothing_playing", ack.error)
    }

    @Test fun missingDeviceTriggersReRegistrationAndUnsupportedRouteStopsLoop() = runBlocking {
        val done = CompletableDeferred<Unit>()
        var registers = 0
        var polls = 0
        val recoveryApi = object : DeviceControlApi {
            override suspend fun registerDevice(deviceId: String, name: String, kind: String, capabilities: List<String>) {
                registers++
            }
            override suspend fun pollDeviceCommands(deviceId: String, waitSeconds: Int): DeviceCommandsReply {
                polls++
                if (polls == 1) throw ApiException(404, "register the device first")
                done.complete(Unit)
                awaitCancellation()
            }
            override suspend fun ackDeviceCommand(deviceId: String, commandId: String, ok: Boolean, error: String, result: String?) = Unit
        }
        val recovering = DeviceControl(
            api = recoveryApi,
            deviceId = "android-test",
            deviceName = "Test",
            stillCurrent = { true },
            execute = { DeviceCommandAck(true) },
            backoff = {},
        )
        val job = launch { recovering.run() }
        withTimeout(2_000) { done.await() }
        job.cancelAndJoin()
        assertEquals(2, registers)
        assertEquals(2, polls)

        var unsupportedRegisters = 0
        var unsupportedPolls = 0
        val unsupportedApi = object : DeviceControlApi {
            override suspend fun registerDevice(deviceId: String, name: String, kind: String, capabilities: List<String>) {
                unsupportedRegisters++
                throw ApiException(404, "not found")
            }
            override suspend fun pollDeviceCommands(deviceId: String, waitSeconds: Int): DeviceCommandsReply {
                unsupportedPolls++
                return DeviceCommandsReply()
            }
            override suspend fun ackDeviceCommand(deviceId: String, commandId: String, ok: Boolean, error: String, result: String?) = Unit
        }
        val unsupported = DeviceControl(
            api = unsupportedApi,
            deviceId = "android-test",
            deviceName = "Test",
            stillCurrent = { true },
            execute = { DeviceCommandAck(true) },
            backoff = {},
        )
        unsupported.run()
        assertEquals(1, unsupportedRegisters)
        assertEquals(0, unsupportedPolls)
    }
}
