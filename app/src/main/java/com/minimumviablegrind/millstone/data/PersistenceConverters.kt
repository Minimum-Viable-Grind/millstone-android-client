package com.minimumviablegrind.millstone.data

import androidx.room.TypeConverter
import com.minimumviablegrind.millstone.domain.OrgSchedule
import com.minimumviablegrind.millstone.domain.ReminderOptions
import com.minimumviablegrind.millstone.domain.ReminderPriority
import com.minimumviablegrind.millstone.domain.Repeater
import com.minimumviablegrind.millstone.domain.RepeaterMode
import com.minimumviablegrind.millstone.domain.RepeaterUnit
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

internal class PersistenceConverters {
    @TypeConverter
    fun writeUuid(value: UUID): String = value.toString()

    @TypeConverter
    fun readUuid(value: String): UUID = UUID.fromString(value)

    @TypeConverter
    fun writeInstant(value: Instant): Long = value.toEpochMilli()

    @TypeConverter
    fun readInstant(value: Long): Instant = Instant.ofEpochMilli(value)

    @TypeConverter
    fun writeLocalDate(value: LocalDate): String = value.toString()

    @TypeConverter
    fun readLocalDate(value: String): LocalDate = LocalDate.parse(value)

    @TypeConverter
    fun writeLocalDateTime(value: LocalDateTime): String = value.toString()

    @TypeConverter
    fun readLocalDateTime(value: String): LocalDateTime = LocalDateTime.parse(value)

    @TypeConverter
    fun writeDuration(value: Duration): String = value.toString()

    @TypeConverter
    fun readDuration(value: String): Duration = Duration.parse(value)

    @TypeConverter
    fun writeHeadingPath(value: List<String>): String = JSONArray(value).toString()

    @TypeConverter
    fun readHeadingPath(value: String): List<String> = readStrings(JSONArray(value))

    @TypeConverter
    fun writeProperties(value: Map<String, String>): String = JSONObject(value.toSortedMap()).toString()

    @TypeConverter
    fun readProperties(value: String): Map<String, String> {
        val objectValue = JSONObject(value)
        return objectValue.keys().asSequence().associateWith { objectValue.getString(it) }
    }

    @TypeConverter
    fun writeSchedule(value: OrgSchedule): String = JSONObject()
        .put("localTime", value.localTime.toString())
        .apply {
            value.repeater?.let { repeater ->
                put("mode", repeater.mode.name)
                put("amount", repeater.amount)
                put("unit", repeater.unit.name)
            }
        }.toString()

    @TypeConverter
    fun readSchedule(value: String): OrgSchedule {
        val objectValue = JSONObject(value)
        val repeater = if (objectValue.has("mode")) {
            Repeater(
                RepeaterMode.valueOf(objectValue.getString("mode")),
                objectValue.getInt("amount"),
                RepeaterUnit.valueOf(objectValue.getString("unit")),
            )
        } else {
            null
        }
        return OrgSchedule(LocalDateTime.parse(objectValue.getString("localTime")), repeater)
    }

    @TypeConverter
    fun writeReminderOptions(value: ReminderOptions): String = JSONObject()
        .put("fullscreen", value.fullscreen)
        .put("sound", value.sound)
        .put("vibrate", value.vibrate)
        .put("snooze", JSONArray(value.snooze.map(Duration::toString)))
        .put("acknowledge", value.acknowledge)
        .put("priority", value.priority.name)
        .put("timeout", value.timeout?.toString())
        .put("soundRepeat", value.soundRepeat)
        .put("dndOverride", value.dndOverride)
        .toString()

    @TypeConverter
    fun readReminderOptions(value: String): ReminderOptions {
        val objectValue = JSONObject(value)
        return ReminderOptions(
            fullscreen = objectValue.getBoolean("fullscreen"),
            sound = objectValue.getString("sound"),
            vibrate = objectValue.getBoolean("vibrate"),
            snooze = readStrings(objectValue.getJSONArray("snooze")).map(Duration::parse),
            acknowledge = objectValue.getBoolean("acknowledge"),
            priority = ReminderPriority.valueOf(objectValue.getString("priority")),
            timeout = if (objectValue.has("timeout")) Duration.parse(objectValue.getString("timeout")) else null,
            soundRepeat = objectValue.getBoolean("soundRepeat"),
            dndOverride = objectValue.getBoolean("dndOverride"),
        )
    }

    private fun readStrings(array: JSONArray): List<String> = List(array.length(), array::getString)
}
