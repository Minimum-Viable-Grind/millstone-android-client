package com.minimumviablegrind.millstone.automation

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull

/** Bounded, big-endian values across JNI. Strings contain standard UTF-8, not JNI modified UTF-8. */
internal object LuaWire {
    private const val MAX_BYTES = 48 * 1024
    private const val MAX_ITEMS = 512
    private const val MAX_DEPTH = 16

    fun encode(value: JsonElement): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).writeValue(value, 0)
        return bytes.toByteArray()
    }

    fun decode(bytes: ByteArray): JsonElement {
        require(bytes.size <= MAX_BYTES)
        return DataInputStream(ByteArrayInputStream(bytes)).use {
            val value = it.readValue(0)
            require(it.available() == 0)
            value
        }
    }

    private fun DataOutputStream.writeValue(value: JsonElement, depth: Int) {
        require(depth <= MAX_DEPTH)
        when (value) {
            JsonNull -> writeByte(0)
            is JsonArray -> {
                writeCount(6, value.size)
                value.forEach { writeValue(it, depth + 1) }
            }
            is JsonObject -> {
                writeCount(7, value.size)
                value.forEach { (key, item) ->
                    writeString(key)
                    writeValue(item, depth + 1)
                }
            }
            is JsonPrimitive -> writePrimitive(value)
        }
        require(size() <= MAX_BYTES)
    }

    private fun DataOutputStream.writePrimitive(value: JsonPrimitive) {
        when {
            value.isString -> writeString(value.content)
            value.booleanOrNull != null -> writeByte(if (value.booleanOrNull == true) 2 else 1)
            value.longOrNull != null -> {
                writeByte(3)
                writeLong(checkNotNull(value.longOrNull))
            }
            else -> {
                val number = requireNotNull(value.doubleOrNull)
                require(number.isFinite())
                writeByte(4)
                writeDouble(number)
            }
        }
    }

    private fun DataOutputStream.writeString(value: String) {
        val bytes = value.encodeToByteArray(throwOnInvalidSequence = true)
        require(bytes.size <= MAX_BYTES - size() - 5)
        writeByte(5)
        writeInt(bytes.size)
        write(bytes)
    }

    private fun DataOutputStream.writeCount(tag: Int, count: Int) {
        require(count <= MAX_ITEMS)
        writeByte(tag)
        writeInt(count)
    }

    private fun DataInputStream.readValue(depth: Int): JsonElement {
        require(depth <= MAX_DEPTH)
        return when (readUnsignedByte()) {
            0 -> JsonNull
            1 -> JsonPrimitive(false)
            2 -> JsonPrimitive(true)
            3 -> JsonPrimitive(readLong())
            4 -> JsonPrimitive(readDouble().also { require(it.isFinite()) })
            5 -> JsonPrimitive(readString())
            6 -> JsonArray(List(readCount()) { readValue(depth + 1) })
            7 -> JsonObject(buildMap {
                repeat(readCount()) {
                    require(readUnsignedByte() == 5)
                    val key = readString()
                    require(put(key, readValue(depth + 1)) == null)
                }
            })
            else -> throw IllegalArgumentException("Invalid Lua value")
        }
    }

    private fun DataInputStream.readCount() = readInt().also { require(it in 0..MAX_ITEMS) }

    private fun DataInputStream.readString(): String {
        val length = readInt()
        require(length in 0..available())
        val bytes = ByteArray(length)
        readFully(bytes)
        return bytes.decodeToString(throwOnInvalidSequence = true)
    }
}
