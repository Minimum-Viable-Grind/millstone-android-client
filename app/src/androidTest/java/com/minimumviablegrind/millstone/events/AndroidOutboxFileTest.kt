package com.minimumviablegrind.millstone.events

import android.content.Context
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.minimumviablegrind.millstone.sync.AndroidOutboxFile
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidOutboxFileTest {
    @Test
    fun seekableDescriptorPreservesCompleteUtf8LinesAndRepairsTornTail() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val file = File.createTempFile("outbox-", ".jsonl", context.cacheDir)
        try {
            val complete = """{"title":"Café 🍐"}""" + "\n"
            file.writeText(complete + "{\"title\":\"partial")
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_WRITE).use { descriptor ->
                AndroidOutboxFile(descriptor.fileDescriptor).appendJsonl(listOf("{\"title\":\"New\"}\n".encodeToByteArray()))
            }
            assertEquals(complete + "{\"title\":\"New\"}\n", file.readText())
        } finally {
            file.delete()
        }
    }
}
