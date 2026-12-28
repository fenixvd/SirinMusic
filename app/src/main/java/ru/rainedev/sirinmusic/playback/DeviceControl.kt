package ru.rainedev.sirinmusic.playback

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import ru.rainedev.sirinmusic.data.ApiException
import ru.rainedev.sirinmusic.data.DeviceCommand
import ru.rainedev.sirinmusic.data.DeviceCommandsReply
import ru.rainedev.sirinmusic.data.apiJson
import ru.rainedev.sirinmusic.data.atomicWrite

internal const val DEVICE_KIND_ANDROID = "android"
internal const val DEVICE_POLL_WAIT_SECONDS = 20
internal val DEVICE_CAPABILITIES = listOf(
    "play_session", "pause", "resume", "seek", "next", "previous", "volume",
)

internal fun androidDeviceId(clientId: String): String = "android-$clientId"

internal interface DeviceControlApi {
    suspend fun registerDevice(deviceId: String, name: String, kind: String, capabilities: List<String>)
    suspend fun pollDeviceCommands(deviceId: String, waitSeconds: Int = DEVICE_POLL_WAIT_SECONDS): DeviceCommandsReply
    suspend fun ackDeviceCommand(deviceId: String, commandId: String, ok: Boolean, error: String = "", result: String? = null)
}

@Serializable
internal data class DeviceCommandAck(val ok: Boolean, val error: String = "", val result: String? = null)

internal class DeviceCommandError(val code: String) : Exception(code)

internal data class DeviceCommandResult(val fields: Map<String, Any?> = emptyMap()) {
    fun toJson(): String = buildJsonObject {
        for ((key, value) in fields) {
            put(key, when (value) {
                null -> JsonNull
                is Boolean -> JsonPrimitive(value)
                is Number -> JsonPrimitive(value)
                is String -> JsonPrimitive(value)
                else -> JsonPrimitive(value.toString())
            })
        }
    }.toString()
}

internal interface DevicePlaybackCommands {
    suspend fun playSession(sessionId: String, autoplay: Boolean): DeviceCommandResult
    suspend fun pausePlayback(): DeviceCommandResult
    suspend fun resumePlayback(): DeviceCommandResult
    suspend fun seekTo(positionSec: Double): DeviceCommandResult
    suspend fun nextTrack(): DeviceCommandResult
    suspend fun previousTrack(): DeviceCommandResult
    suspend fun setVolume(level: Double): DeviceCommandResult
}

internal suspend fun executeDeviceCommand(command: DeviceCommand, playback: DevicePlaybackCommands): DeviceCommandAck {
    return try {
        val result = when (command.action) {
            "play_session" -> {
                val sessionId = command.payload.stringValue("session_id")
                    ?: throw DeviceCommandError("bad_payload")
                playback.playSession(sessionId, command.payload.boolValue("autoplay", true))
            }
            "pause" -> playback.pausePlayback()
            "resume" -> playback.resumePlayback()
            "seek" -> playback.seekTo(command.payload.number("position_sec"))
            "next" -> playback.nextTrack()
            "previous" -> playback.previousTrack()
            "volume" -> playback.setVolume(command.payload.number("level"))
            else -> throw DeviceCommandError("unknown_action")
        }
        DeviceCommandAck(true, result = result.toJson())
    } catch (e: CancellationException) {
        throw e
    } catch (e: DeviceCommandError) {
        DeviceCommandAck(false, e.code)
    } catch (_: Exception) {
        DeviceCommandAck(false, "device_error")
    }
}

private fun JsonObject.stringValue(name: String): String? =
    (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.takeIf { it.isNotBlank() }

private fun JsonObject.number(name: String): Double =
    (this[name] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()?.takeIf { it.isFinite() }
        ?: throw DeviceCommandError("bad_payload")

private fun JsonObject.boolValue(name: String, default: Boolean): Boolean {
    val primitive = this[name] as? JsonPrimitive ?: return default
    return primitive.booleanOrNull ?: primitive.contentOrNull?.toBooleanStrictOrNull() ?: default
}

/**
 * Long-poll loop of one android device. Registers the device, executes queued
 * commands in order and acknowledges them. Command ids are cached so a
 * redelivered command is acknowledged without running twice.
 */
internal class DeviceControl(
    private val api: DeviceControlApi,
    private val deviceId: String,
    private val deviceName: String,
    private val stillCurrent: () -> Boolean,
    private val execute: suspend (DeviceCommand) -> DeviceCommandAck,
    private val kind: String = DEVICE_KIND_ANDROID,
    private val capabilities: List<String> = DEVICE_CAPABILITIES,
    private val pollWaitSeconds: Int = DEVICE_POLL_WAIT_SECONDS,
    private val backoff: suspend (Long) -> Unit = { delay(it) },
    private val journal: File? = null,
) {
    private val seen = LinkedHashMap<String, DeviceCommandAck>()
    private var registered = false
    private var retryMs = 1000L

    suspend fun run() {
        journal?.let { file ->
            val saved = withContext(Dispatchers.IO) {
                runCatching { apiJson.decodeFromString<Map<String, DeviceCommandAck>>(file.readText()) }.getOrNull()
            }
            if (saved != null) seen.putAll(saved)
        }
        while (currentCoroutineContext().isActive && stillCurrent()) {
            try {
                if (!registered) {
                    api.registerDevice(deviceId, deviceName, kind, capabilities)
                    registered = true
                }
                val reply = api.pollDeviceCommands(deviceId, pollWaitSeconds)
                retryMs = 1000L
                for (command in reply.commands) {
                    if (!stillCurrent() || !currentCoroutineContext().isActive) return
                    handle(command)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                if (!stillCurrent()) return
                when {
                    e.code == 401 || e.code == 403 -> return
                    e.code == 404 && !registered -> return
                    e.code == 404 -> {
                        // The server forgot the device (profile switch/removal): register again.
                        registered = false
                        waitAndBackoff()
                    }
                    else -> waitAndBackoff()
                }
            } catch (_: Exception) {
                if (!stillCurrent()) return
                waitAndBackoff()
            }
        }
    }

    private suspend fun waitAndBackoff() {
        backoff(retryMs)
        retryMs = (retryMs * 2).coerceAtMost(10_000L)
    }

    private suspend fun handle(command: DeviceCommand) {
        val id = command.id
        if (id.isBlank()) return
        val ack = seen[id] ?: run {
            val result = execute(command)
            remember(id, result)
            result
        }
        if (!stillCurrent() || !currentCoroutineContext().isActive) return
        try {
            api.ackDeviceCommand(deviceId, id, ack.ok, ack.error, ack.result)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // A redelivered command will reuse the cached ack and retry the acknowledgment.
        }
    }

    private suspend fun remember(id: String, ack: DeviceCommandAck) {
        if (seen.size >= SEEN_LIMIT) {
            seen.remove(seen.keys.first())
        }
        seen[id] = ack
        journal?.let { file ->
            withContext(Dispatchers.IO) {
                file.parentFile?.mkdirs()
                file.atomicWrite(apiJson.encodeToString(seen.toMap()))
            }
        }
    }

    private companion object {
        const val SEEN_LIMIT = 100
    }
}
