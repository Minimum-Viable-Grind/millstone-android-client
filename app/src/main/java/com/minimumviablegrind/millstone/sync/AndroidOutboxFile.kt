package com.minimumviablegrind.millstone.sync

import android.system.Os
import android.system.OsConstants
import com.minimumviablegrind.millstone.events.OutboxFile
import java.io.FileDescriptor
import java.io.IOException

internal class AndroidOutboxFile(private val descriptor: FileDescriptor) : OutboxFile {
    override fun size(): Long = Os.lseek(descriptor, 0, OsConstants.SEEK_END)

    override fun readFully(offset: Long, buffer: ByteArray, length: Int) {
        Os.lseek(descriptor, offset, OsConstants.SEEK_SET)
        var read = 0
        while (read < length) {
            val count = Os.read(descriptor, buffer, read, length - read)
            if (count <= 0) throw IOException("Outbox changed during read")
            read += count
        }
    }

    override fun writeFully(offset: Long, bytes: ByteArray) {
        Os.lseek(descriptor, offset, OsConstants.SEEK_SET)
        var written = 0
        while (written < bytes.size) {
            val count = Os.write(descriptor, bytes, written, bytes.size - written)
            if (count <= 0) throw IOException("Provider did not accept the outbox write")
            written += count
        }
    }

    override fun truncate(size: Long) = Os.ftruncate(descriptor, size)

    override fun sync() = Os.fsync(descriptor)
}
