package com.minimumviablegrind.millstone.automation

import com.minimumviablegrind.millstone.domain.AlarmKind
import com.minimumviablegrind.millstone.domain.DesiredAlarm
import com.minimumviablegrind.millstone.domain.MillstoneClock
import com.minimumviablegrind.millstone.domain.RecordedEvent
import com.minimumviablegrind.millstone.domain.ReminderInstance
import com.minimumviablegrind.millstone.domain.ReminderOptions
import com.minimumviablegrind.millstone.domain.ReminderPriority
import com.minimumviablegrind.millstone.domain.RowEdits
import com.minimumviablegrind.millstone.domain.RuntimeRepository
import com.minimumviablegrind.millstone.domain.RuntimeUpdate
import com.minimumviablegrind.millstone.domain.ScriptStorageRepository
import com.minimumviablegrind.millstone.org.isRelativeAssetPath
import com.minimumviablegrind.millstone.sync.isLogicalAssetName
import java.time.Duration
import java.util.UUID
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

internal enum class ScriptLogLevel { Debug, Info, Warn, Error }

internal class ScriptServices(
    private val runtime: RuntimeRepository,
    private val storage: ScriptStorageRepository,
    private val clock: MillstoneClock,
    private val isCurrent: suspend (ScriptIdentity) -> Boolean,
    private val requestSchedules: () -> Unit,
    private val wallpaper: HomeWallpaperAction,
    private val audio: AudioPlaybackAction,
    private val log: (ScriptLogLevel, String, String) -> Unit,
) {
    fun bind(identity: ScriptIdentity, origin: RecordedEvent? = null): LuaServices {
        var calls = 0
        var reminders = 0
        return LuaServices { operation, arguments ->
            if (++calls > 32) throw LuaServiceFailure("service_call_limit")
            val args = arguments as? JsonObject ?: throw IllegalArgumentException("Expected an options object")
            when (operation) {
                "storage.get" -> {
                    val value = storage.scriptValue(identity.filename, args.key())
                    buildJsonObject {
                        put("present", value != null)
                        value?.let { put("value", Json.parseToJsonElement(it)) }
                    }
                }
                "storage.set" -> {
                    val key = args.key()
                    val json = args["value"]?.toString()
                    require(json == null || json.encodeToByteArray().size <= 16_384) { "Storage value exceeds 16 KiB" }
                    runtime.commit {
                        requireCurrent(identity)
                        storage.setScriptValue(identity.filename, key, json)
                        RuntimeUpdate()
                    }
                    JsonPrimitive(true)
                }
                "reminder.create" -> {
                    if (++reminders > 4) throw LuaServiceFailure("reminder_creation_limit")
                    val options = reminderOptions(args)
                    val reading = clock.read()
                    val due = reading.instant.plusSeconds(args.seconds("delay", allowZero = true) ?: 0L)
                    val title = requireNotNull(args.string("title")) { "Expected a reminder title" }
                    require(title.isNotBlank() && title.length <= 160) { "Title must have 1–160 characters" }
                    val reminder = ReminderInstance(
                        UUID.randomUUID(), null, title, due, options = options, scriptFilename = identity.filename,
                        originEventId = origin?.event?.id, causalDepth = origin?.event?.correlation?.causalDepth?.plus(1),
                    )
                    runtime.commit {
                        requireCurrent(identity)
                        RuntimeUpdate(
                            reminders = RowEdits(create = listOf(reminder)),
                            alarms = listOf(DesiredAlarm(UUID.randomUUID(), AlarmKind.Reminder, reminder.id, due, 1)),
                        )
                    }
                    requestSchedules()
                    JsonPrimitive(reminder.id.toString())
                }
                "device.set_wallpaper", "audio.play" -> {
                    val filename = requireNotNull(args.string("filename")) { "Expected an asset filename" }
                    require(isLogicalAssetName(filename)) { "Expected a relative asset filename" }
                    requireCurrent(identity)
                    val outcome = if (operation == "device.set_wallpaper") wallpaper.set(identity.root, filename)
                        else audio.play(identity.root, filename)
                    when (outcome) {
                        PlatformActionResult.Applied -> JsonPrimitive(true)
                        is PlatformActionResult.Unavailable -> throw LuaServiceFailure(outcome.code)
                    }
                }
                "log.debug", "log.info", "log.warn", "log.error" -> {
                    val level = when (operation) {
                        "log.debug" -> ScriptLogLevel.Debug
                        "log.info" -> ScriptLogLevel.Info
                        "log.warn" -> ScriptLogLevel.Warn
                        else -> ScriptLogLevel.Error
                    }
                    val message = requireNotNull(args.string("message")) { "Expected a log message" }
                    log(level, identity.filename, message.take(512).map { if (it.isISOControl()) ' ' else it }.joinToString(""))
                    JsonPrimitive(true)
                }
                else -> throw IllegalArgumentException("Unknown Millstone operation")
            }
        }
    }

    private suspend fun requireCurrent(identity: ScriptIdentity) {
        if (!isCurrent(identity)) throw LuaServiceFailure("script_no_longer_enabled")
    }

    private fun reminderOptions(args: JsonObject): ReminderOptions {
        require(args.keys.all { it in REMINDER_FIELDS }) { "Unknown reminder option" }
        val defaults = ReminderOptions()
        val sound = args.string("sound") ?: defaults.sound
        require(sound.length <= 256 && isRelativeAssetPath(sound)) { "Expected a relative sound name" }
        val choices = args["snooze"]?.let { values ->
            if (values is JsonObject && values.isEmpty()) emptyList()
            else {
                val array = values as? JsonArray ?: throw IllegalArgumentException("Expected a snooze array")
                require(array.size <= 16) { "At most 16 snooze options are supported" }
                array.map { Duration.ofSeconds(checkedSeconds(it, "snooze seconds", false)) }
            }
        } ?: defaults.snooze
        val priority = when (args.string("priority")) {
            null, "normal" -> ReminderPriority.Normal
            "low" -> ReminderPriority.Low
            "high" -> ReminderPriority.High
            else -> throw IllegalArgumentException("Expected low, normal, or high priority")
        }
        val timeout = if (args["timeout"] == JsonPrimitive("none")) null
        else args.seconds("timeout", allowZero = false)?.let(Duration::ofSeconds)
        return ReminderOptions(
            fullscreen = args.flag("fullscreen", defaults.fullscreen), sound = sound,
            vibrate = args.flag("vibrate", defaults.vibrate), snooze = choices,
            acknowledge = args.flag("acknowledge", defaults.acknowledge), priority = priority, timeout = timeout,
            soundRepeat = args.flag("sound_repeat", defaults.soundRepeat),
            dndOverride = args.flag("dnd_override", defaults.dndOverride),
        )
    }

    private fun JsonObject.string(name: String): String? = get(name)?.let {
        require(it is JsonPrimitive && it.isString) { "Expected a string for $name" }
        it.content
    }

    private fun JsonObject.key(): String {
        val key = requireNotNull(string("key")) { "Expected a storage key" }
        require(key.isNotBlank() && key.length <= 128 && key.none(Char::isISOControl)) { "Invalid storage key" }
        return key
    }

    private fun JsonObject.flag(name: String, default: Boolean): Boolean = get(name)?.let {
        require(it is JsonPrimitive && !it.isString && it.booleanOrNull != null) { "Expected a boolean for $name" }
        checkNotNull(it.booleanOrNull)
    } ?: default

    private fun JsonObject.seconds(name: String, allowZero: Boolean) =
        get(name)?.let { checkedSeconds(it, name, allowZero) }

    private fun checkedSeconds(value: JsonElement, name: String, allowZero: Boolean): Long {
        val seconds = (value as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
        val minimum = if (allowZero) 0L else 1L
        require(seconds != null && seconds in minimum..31_536_000L) { "Expected whole seconds for $name" }
        return seconds
    }

    private companion object {
        val REMINDER_FIELDS = setOf(
            "title", "delay", "fullscreen", "sound", "vibrate", "snooze", "acknowledge",
            "priority", "timeout", "sound_repeat", "dnd_override",
        )
    }
}
