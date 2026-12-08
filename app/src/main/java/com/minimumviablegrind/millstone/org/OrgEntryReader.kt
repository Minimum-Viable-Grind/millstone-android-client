package com.minimumviablegrind.millstone.org

import com.minimumviablegrind.millstone.domain.ImportedEntry
import com.minimumviablegrind.millstone.domain.OrgSchedule
import com.minimumviablegrind.millstone.domain.ReminderOptions
import com.minimumviablegrind.millstone.domain.ReminderPriority
import com.minimumviablegrind.millstone.domain.Repeater
import com.minimumviablegrind.millstone.domain.RepeaterMode
import com.minimumviablegrind.millstone.domain.RepeaterUnit
import java.time.DateTimeException
import java.time.Duration
import java.time.LocalDate
import java.time.LocalTime
import java.util.UUID

internal fun readEntry(heading: OrgHeading): ImportedEntry? {
    val properties = OrgProperties(heading)
    val isActionable = heading.schedules.isNotEmpty() ||
        "MILLSTONE_SCRIPT" in heading.properties ||
        (heading.todo != null && heading.properties.keys.any { it.startsWith("MILLSTONE_") })
    val taskId = properties.read("ID", "Expected a UUID in 8-4-4-4-12 form", ::parseOrgId)
    if (isActionable && "ID" !in heading.properties) {
        heading.error("missing_id", "Actionable heading requires an entry-local ID")
    }
    if (isActionable) {
        heading.deadlines.forEach { line ->
            heading.error("unsupported_deadline", "Use SCHEDULED instead of DEADLINE for Millstone actions", line)
        }
    }

    val schedule = readSchedule(heading)
    val defaults = ReminderOptions()
    val reminder = ReminderOptions(
        fullscreen = properties.boolean("MILLSTONE_FULLSCREEN") ?: defaults.fullscreen,
        sound = properties.read("MILLSTONE_SOUND", "Expected a relative sound path or default") {
            it.takeIf(::isRelativeAssetPath)
        } ?: defaults.sound,
        vibrate = properties.boolean("MILLSTONE_VIBRATE") ?: defaults.vibrate,
        snooze = properties.read("MILLSTONE_SNOOZE", "Expected none or 1–16 comma-separated durations") {
            parseSnooze(it)
        } ?: defaults.snooze,
        acknowledge = properties.boolean("MILLSTONE_ACKNOWLEDGE") ?: defaults.acknowledge,
        priority = properties.read("MILLSTONE_PRIORITY", "Expected low, normal, or high") {
            when (it) {
                "low" -> ReminderPriority.Low
                "normal" -> ReminderPriority.Normal
                "high" -> ReminderPriority.High
                else -> null
            }
        } ?: defaults.priority,
        timeout = if (properties.value("MILLSTONE_TIMEOUT") == "none") null else {
            properties.read("MILLSTONE_TIMEOUT", "Expected none or a positive elapsed duration", ::parseDuration)
        },
        soundRepeat = properties.boolean("MILLSTONE_SOUND_REPEAT") ?: defaults.soundRepeat,
        dndOverride = properties.boolean("MILLSTONE_DND_OVERRIDE") ?: defaults.dndOverride,
    )
    val reminderEnabled = properties.boolean("MILLSTONE_REMINDER") ?: false
    val enabled = properties.boolean("MILLSTONE_ENABLED") ?: true
    val script = properties.read("MILLSTONE_SCRIPT", "Expected a direct .lua filename in inbox") {
        it.takeIf { name -> name.endsWith(".lua") && '/' !in name && isRelativeAssetPath(name) }
    }
    val duration = properties.read("MILLSTONE_DURATION", "Expected a positive elapsed duration", ::parseDuration)
    if (heading.diagnostics.isNotEmpty()) return null

    return ImportedEntry(
        sourceFilename = heading.filename,
        line = heading.line,
        level = heading.level,
        parentLine = heading.parentLine,
        headingPath = heading.headingPath,
        title = heading.title,
        taskId = taskId,
        todo = heading.todo,
        description = heading.description.dropWhile(String::isBlank).dropLastWhile(String::isBlank).joinToString("\n"),
        schedule = schedule,
        reminderEnabled = reminderEnabled,
        reminder = reminder,
        scriptFilename = script,
        expectedDuration = duration,
        enabled = enabled,
        rawProperties = heading.properties.values.associate { (name, raw) -> name to raw.value },
    )
}

internal fun parseOrgId(text: String): UUID? {
    val value = text.trim()
    return if (UUID_FORMAT.matches(value)) UUID.fromString(value) else null
}

private class OrgProperties(private val heading: OrgHeading) {
    fun value(key: String): String? = heading.properties[key]?.second?.value?.trim()

    fun boolean(key: String): Boolean? = read(key, "Expected true or false") {
        when {
            it.equals("true", ignoreCase = true) -> true
            it.equals("false", ignoreCase = true) -> false
            else -> null
        }
    }

    fun <Value> read(key: String, error: String, convert: (String) -> Value?): Value? {
        val property = heading.properties[key]?.second ?: return null
        val converted = convert(property.value.trim())
        if (converted == null) {
            heading.error(if (key == "ID") "invalid_id" else "invalid_property", "$key. $error", property.line)
        }
        return converted
    }
}

private fun readSchedule(heading: OrgHeading): OrgSchedule? {
    val declared = heading.schedules.firstOrNull() ?: return null
    heading.schedules.drop(1).forEach {
        heading.error("duplicate_schedule", "SCHEDULED is already declared on this heading", it.line)
    }
    val match = TIMESTAMP.matchEntire(declared.value)
    if (match == null) {
        if (DATE_ONLY.matches(declared.value)) {
            heading.error("schedule_missing_time", "Scheduled date requires a 24-hour HH:MM time", declared.line)
        } else {
            heading.error("invalid_schedule", "Expected one supported active SCHEDULED timestamp", declared.line)
        }
        return null
    }

    val (date, weekdayBefore, time, weekdayAfter, mode, amount, unit) = match.destructured
    val dateTime = try {
        val localDate = LocalDate.parse(date)
        if (localDate.year == 0 || (weekdayBefore.isNotEmpty() && weekdayAfter.isNotEmpty())) null
        else localDate.atTime(LocalTime.parse(time))
    } catch (_: DateTimeException) {
        null
    }
    if (dateTime == null) {
        heading.error("invalid_schedule", "Invalid date, time, or repeated weekday in SCHEDULED", declared.line)
        return null
    }
    if (mode.isEmpty()) return OrgSchedule(dateTime)

    val interval = amount.toIntOrNull()
    if (interval == null || interval !in 1..MAX_REPEAT_AMOUNT) {
        heading.error("invalid_repeater", "Repeater interval must be between 1 and $MAX_REPEAT_AMOUNT", declared.line)
        return null
    }
    val repeater = Repeater(
        mode = when (mode) {
            "+" -> RepeaterMode.Add
            "++" -> RepeaterMode.CatchUp
            else -> RepeaterMode.FromCompletion
        },
        amount = interval,
        unit = when (unit) {
            "h" -> RepeaterUnit.Hour
            "d" -> RepeaterUnit.Day
            "w" -> RepeaterUnit.Week
            "m" -> RepeaterUnit.Month
            else -> RepeaterUnit.Year
        },
    )
    return OrgSchedule(dateTime, repeater)
}

internal fun isRelativeAssetPath(value: String): Boolean =
    value.split('/').all { it.isNotBlank() && it != "." && it != ".." } &&
        value.none { it == '\\' || it == ':' || it.isISOControl() }

private fun parseSnooze(text: String): List<Duration>? {
    if (text == "none") return emptyList()
    val choices = text.split(',', limit = MAX_SNOOZE_OPTIONS + 1)
    if (choices.size > MAX_SNOOZE_OPTIONS) return null
    return choices.map { parseDuration(it.trim()) ?: return null }
}

private fun parseDuration(text: String): Duration? {
    val (amount, unit) = ELAPSED_DURATION.matchEntire(text)?.destructured ?: return null
    val quantity = amount.toLongOrNull() ?: return null
    val secondsPerUnit = when (unit) {
        "s" -> 1L
        "m" -> 60L
        else -> 3600L
    }
    if (quantity !in 1..(MAX_ELAPSED_SECONDS / secondsPerUnit)) return null
    return Duration.ofSeconds(quantity * secondsPerUnit)
}

private const val MAX_REPEAT_AMOUNT = 10_000
private const val MAX_ELAPSED_SECONDS = 365L * 24 * 3600
private const val MAX_SNOOZE_OPTIONS = 16
private const val DATE = "[0-9]{4}-[0-9]{2}-[0-9]{2}"
private const val WEEKDAY = "(?i:Mon(?:day)?|Tue(?:sday)?|Wed(?:nesday)?|Thu(?:rsday)?|Fri(?:day)?|Sat(?:urday)?|Sun(?:day)?)"
private const val REPEATER = """(\+\+|\.\+|\+)([0-9]+)([hdwmy])"""
private val TIMESTAMP = Regex(
    """<($DATE)[ \t]+(?:($WEEKDAY)[ \t]+)?([0-9]{2}:[0-9]{2})(?:[ \t]+($WEEKDAY))?(?:[ \t]+$REPEATER)?[ \t]*>""",
)
private val DATE_ONLY = Regex("""<$DATE(?:[ \t]+$WEEKDAY)?(?:[ \t]+$REPEATER)?[ \t]*>""")
private val UUID_FORMAT = Regex("""[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}""")
private val ELAPSED_DURATION = Regex("""([0-9]+)([smh])""")
