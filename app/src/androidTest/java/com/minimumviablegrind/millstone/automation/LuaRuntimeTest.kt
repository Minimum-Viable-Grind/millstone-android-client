package com.minimumviablegrind.millstone.automation

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.minimumviablegrind.millstone.R
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LuaRuntimeTest {
    private val lua = LuaRuntime(bootstrap())
    private val noCalls = LuaServices { _, _ -> error("Unexpected host call") }

    @After
    fun close() = lua.close()

    @Test
    fun executesNativeModuleWithIsolatedStateAndUnicodeAcrossJni() = runBlocking {
        val script = """
            assert(_VERSION == "Lua 5.4")
            assert(io == nil and os == nil and debug == nil and package == nil)
            assert(load == nil and require == nil and coroutine == nil)
            assert(type(millstone.audio.play) == "function")
            assert(type(millstone.device.set_wallpaper) == "function")
            local n = 0
            return {
                register = function()
                    millstone.event.on("task.started", function(event)
                        n = n + 1
                        millstone.log.info(event.data.title .. n)
                    end)
                end,
                run = function(context) millstone.log.info(context.title .. n) end
            }
        """.trimIndent()
        val messages = mutableListOf<String>()
        val host = LuaServices { operation, arguments ->
            assertEquals("log.info", operation)
            messages += arguments.jsonObject.getValue("message").jsonPrimitive.content
            JsonPrimitive(true)
        }
        val first = lua.open(script.encodeToByteArray(), host)
        val second = lua.open(script.encodeToByteArray(), host)
        try {
            assertEquals(listOf("task.started"), first.register(host))
            second.register(host)
            first.callback(buildJsonObject {
                put("event", "task.started")
                put("data", buildJsonObject { put("title", "Café 🐋") })
            }, host)
            val context = buildJsonObject { put("title", "日本語 \u0000") }
            first.run(context, host)
            second.run(context, host)
            assertEquals(listOf("Café 🐋1", "日本語 \u00001", "日本語 \u00000"), messages)
        } finally {
            first.dispose()
            second.dispose()
        }
    }

    @Test
    fun rejectsMalformedModulesAndSideEffectsDuringLoadOrRegister() = runBlocking {
        expect("syntax_error") { lua.open("return { garbage".encodeToByteArray(), noCalls) }
        expect("syntax_error") { lua.open(byteArrayOf(0x1b, 0x4c, 0x75, 0x61), noCalls) }
        expect("invalid_module") { lua.open("return true".encodeToByteArray(), noCalls) }
        expect("lua_error") {
            lua.open("millstone.storage.set('key', 1); return {}".encodeToByteArray(), noCalls)
        }
        for (code in listOf(
            "millstone.reminder.create({title = 'invalid'})",
            "millstone.storage.set('key', 1)",
            "millstone.audio.play('clip.wav')",
            "millstone.device.set_wallpaper('photo.png')",
            "millstone.event.on('script.failed', function() end)",
        )) {
            val state = lua.open("return {register = function() $code end}".encodeToByteArray(), noCalls)
            try {
                expect("lua_error") { state.register(noCalls) }
            } finally {
                state.dispose()
            }
        }
    }

    @Test
    fun boundsInstructionsWallTimeHeapAndCyclicStorageValues() = runBlocking {
        suspend fun checkRun(script: String, code: String, host: LuaServices = noCalls) {
            val state = lua.open("return {run = function() $script end}".encodeToByteArray(), noCalls)
            try {
                expect(code) { state.run(buildJsonObject {}, host) }
            } finally {
                state.dispose()
            }
        }
        checkRun("while true do end", "instruction_limit")
        checkRun("local value = string.rep('x', 17000000)", "memory_limit")
        checkRun("local v = {}; v.self = v; millstone.storage.set('v', v)", "lua_error")
        checkRun("while true do millstone.log.info('waiting') end", "time_limit", LuaServices { _, _ ->
            delay(220)
            JsonPrimitive(true)
        })
        val healthy = lua.open("return {}".encodeToByteArray(), noCalls)
        try {
            healthy.run(buildJsonObject {}, noCalls)
        } finally {
            healthy.dispose()
        }
    }

    @Test
    fun boundsServiceWaitAndReportsItAsAnExpectedError() = runBlocking {
        val state = lua.open(
            """
            return {run = function()
                local value, reason = millstone.storage.get("key", "default")
                assert(value == nil and reason == "service_timeout")
            end}
            """.trimIndent().encodeToByteArray(), noCalls,
        )
        try {
            state.run(buildJsonObject {}, LuaServices { _, _ ->
                delay(1_000)
                JsonPrimitive(true)
            })
        } finally {
            state.dispose()
        }
    }

    private suspend fun expect(code: String, work: suspend () -> Unit) {
        try {
            work()
            fail("Expected $code")
        } catch (failure: LuaFailure) {
            assertEquals(code, failure.code)
        }
    }
}

internal fun bootstrap(): ByteArray {
    val context: Context = ApplicationProvider.getApplicationContext()
    return context.resources.openRawResource(R.raw.millstone_lua_api).use { it.readBytes() }
}
