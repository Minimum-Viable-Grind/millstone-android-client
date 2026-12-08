package com.minimumviablegrind.millstone.clock

import android.content.ContentResolver
import android.os.SystemClock
import android.provider.Settings
import com.minimumviablegrind.millstone.domain.ClockReading
import com.minimumviablegrind.millstone.domain.MillstoneClock
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

internal class AndroidMillstoneClock(
    private val contentResolver: ContentResolver,
    private val dispatcher: CoroutineDispatcher,
) : MillstoneClock {
    override suspend fun read(): ClockReading = withContext(dispatcher) {
        val bootCount = try {
            Settings.Global.getInt(contentResolver, Settings.Global.BOOT_COUNT, -1)
                .takeIf { it >= 0 }
        } catch (_: SecurityException) {
            null
        }
        ClockReading(
            instant = Instant.ofEpochMilli(System.currentTimeMillis()),
            zoneId = ZoneId.systemDefault(),
            elapsedRealtimeMillis = SystemClock.elapsedRealtime(),
            bootCount = bootCount,
        )
    }
}
