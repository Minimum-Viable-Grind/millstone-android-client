package com.minimumviablegrind.millstone.automation

import java.util.concurrent.Executors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal class LuaFailure(val code: String) : Exception(code)

internal fun interface LuaServices {
    suspend fun call(operation: String, arguments: JsonElement): JsonElement
}

internal class LuaServiceFailure(message: String) : Exception(message)

internal class LuaRuntime(private val bootstrap: ByteArray) : AutoCloseable {
    private val lane = Executors.newSingleThreadExecutor { work -> Thread(work, "MillstoneLua") }.asCoroutineDispatcher()

    suspend fun open(source: ByteArray, services: LuaServices): State {
        val state = State()
        try {
            withContext(lane) {
                state.handle = NativeLuaBridge.create()
                if (state.handle == 0L) throw LuaFailure("memory_limit")
                if (execute(state.handle, LOAD, source, bootstrap, services) != JsonPrimitive(true)) {
                    throw LuaFailure("invalid_module")
                }
            }
        } catch (failure: Throwable) {
            state.dispose()
            if (failure is LinkageError) throw LuaFailure("native_unavailable")
            throw failure
        }
        return state
    }

    inner class State internal constructor() {
        internal var handle = 0L

        suspend fun register(services: LuaServices): List<String> = withContext(lane) {
            when (val result = execute(handle, REGISTER, byteArrayOf(), null, services)) {
                is JsonArray -> result.map { (it as JsonPrimitive).content }
                is JsonObject -> if (result.isEmpty()) emptyList() else throw LuaFailure("invalid_result")
                else -> throw LuaFailure("invalid_result")
            }
        }

        suspend fun run(context: JsonObject, services: LuaServices) {
            invoke(RUN, context, services)
        }

        suspend fun callback(event: JsonObject, services: LuaServices) {
            invoke(CALLBACK, event, services)
        }

        private suspend fun invoke(operation: Int, input: JsonObject, services: LuaServices) {
            val encoded = try {
                LuaWire.encode(input)
            } catch (_: IllegalArgumentException) {
                throw LuaFailure("context_limit")
            }
            withContext(lane) { execute(handle, operation, encoded, null, services) }
        }

        suspend fun dispose() {
            withContext(NonCancellable + lane) {
                if (handle != 0L) {
                    check(NativeLuaBridge.destroy(handle))
                    handle = 0
                }
            }
        }
    }

    override fun close() = lane.close()

    private suspend fun execute(
        handle: Long,
        operation: Int,
        argument: ByteArray,
        bootstrap: ByteArray?,
        services: LuaServices,
    ): JsonElement {
        check(handle != 0L)
        val result = NativeLuaBridge.execute(
            handle, operation, argument, bootstrap, LuaHostCall(currentCoroutineContext()[Job], services),
        )
        check(result.isNotEmpty())
        if (result[0] != 0.toByte()) throw LuaFailure(result.decodeToString(startIndex = 1))
        return LuaWire.decode(result.copyOfRange(1, result.size))
    }

    private companion object {
        const val LOAD = 0
        const val REGISTER = 1
        const val RUN = 2
        const val CALLBACK = 3
    }
}

internal class LuaHostCall(private val job: Job?, private val services: LuaServices) {
    @Suppress("unused") // JNI callback
    fun call(operation: ByteArray, input: ByteArray): ByteArray {
        val response = try {
            val name = operation.decodeToString(throwOnInvalidSequence = true)
            val arguments = LuaWire.decode(input)
            val result = runBlocking(job ?: kotlin.coroutines.EmptyCoroutineContext) {
                val timeout = if (name == "audio.play" || name == "device.set_wallpaper") 1_500L else 250L
                withTimeoutOrNull(timeout) { services.call(name, arguments) }
            } ?: throw LuaServiceFailure("service_timeout")
            buildJsonObject { put("value", result) }
        } catch (failure: IllegalArgumentException) {
            buildJsonObject { put("invalid", failure.message?.take(160) ?: "Invalid argument") }
        } catch (failure: LuaServiceFailure) {
            buildJsonObject { put("error", failure.message ?: "service_failed") }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            buildJsonObject { put("error", "service_failed") }
        }
        return try {
            LuaWire.encode(response)
        } catch (_: IllegalArgumentException) {
            LuaWire.encode(buildJsonObject { put("error", "response_limit") })
        }
    }
}

internal object NativeLuaBridge {
    init {
        System.loadLibrary("millstone_lua")
    }

    external fun create(): Long
    external fun execute(handle: Long, operation: Int, argument: ByteArray, bootstrap: ByteArray?, host: LuaHostCall): ByteArray
    external fun destroy(handle: Long): Boolean
}
