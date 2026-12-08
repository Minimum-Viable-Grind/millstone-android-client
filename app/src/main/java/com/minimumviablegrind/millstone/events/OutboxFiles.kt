package com.minimumviablegrind.millstone.events

import java.time.LocalDate

internal fun interface OutboxFiles {
    suspend fun open(treeUri: String): DailyOutbox
}

internal fun interface DailyOutbox {
    suspend fun append(date: LocalDate, lines: List<ByteArray>)
}

internal interface OutboxFile {
    fun size(): Long
    fun readFully(offset: Long, buffer: ByteArray, length: Int)
    fun truncate(size: Long)
    fun writeFully(offset: Long, bytes: ByteArray)
    fun sync()
}

/** Only LF-terminated records are committed to the file. Preserve every complete byte prefix. */
internal fun OutboxFile.appendJsonl(lines: List<ByteArray>) {
    val size = size()
    var offset = size
    val buffer = ByteArray(4096)
    while (offset > 0) {
        if (Thread.currentThread().isInterrupted) throw InterruptedException()
        val length = minOf(offset, buffer.size.toLong()).toInt()
        offset -= length
        readFully(offset, buffer, length)
        val lastLf = (length - 1 downTo 0).firstOrNull { buffer[it] == 10.toByte() }
        if (lastLf != null) {
            offset += lastLf + 1
            break
        }
    }
    if (offset != size) truncate(offset)
    for (line in lines) {
        if (Thread.currentThread().isInterrupted) throw InterruptedException()
        writeFully(offset, line)
        offset += line.size
    }
    sync()
}
