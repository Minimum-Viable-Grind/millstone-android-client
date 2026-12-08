package com.minimumviablegrind.millstone.automation

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class LuaWireTest {
    @Test
    fun preservesUnicodeNullAndSignedIntegers() {
        val input = Json.parseToJsonElement("""{"items":[null,true,-9223372036854775808,1.5,"Café 🐋\u0000"],"empty":[]}""")
        assertEquals(input, LuaWire.decode(LuaWire.encode(input)))
    }

    @Test
    fun rejectsOversizeAndMalformedValues() {
        assertThrows(IllegalArgumentException::class.java) {
            LuaWire.encode(JsonPrimitive("x".repeat(50_000)))
        }
        assertThrows(IllegalArgumentException::class.java) {
            LuaWire.decode(byteArrayOf(5, 0, 0, 0, 2, 12))
        }
        assertThrows(IllegalArgumentException::class.java) {
            LuaWire.decode(byteArrayOf(2, 2))
        }
    }
}
