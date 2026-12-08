package com.minimumviablegrind.millstone.org

import com.minimumviablegrind.millstone.domain.DiagnosticSeverity
import com.minimumviablegrind.millstone.domain.ReminderOptions
import com.minimumviablegrind.millstone.domain.ReminderPriority
import com.minimumviablegrind.millstone.domain.Repeater
import com.minimumviablegrind.millstone.domain.RepeaterMode
import com.minimumviablegrind.millstone.domain.RepeaterUnit
import com.minimumviablegrind.millstone.domain.TodoState
import java.time.Duration
import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OrgParserTest {
    @Test
    fun parsesHierarchyPlanningDescriptionsAndEveryTypedProperty() {
        val result = parse(OrgSource("valid.org", orgFixture("valid.org")))
        assertTrue(result.diagnostics.isEmpty())
        val (project, focus, child, initialize) = result.entries
        assertEquals(listOf(4, 9, 32, 37), result.entries.map { it.line })
        assertEquals(listOf(1, 2, 3, 1), result.entries.map { it.level })
        assertEquals(project.line, focus.parentLine)
        assertEquals(focus.line, child.parentLine)
        assertEquals(listOf("Project", "Focus"), child.headingPath)
        assertEquals("NEXT Agenda only", child.title)
        assertNull(child.todo)
        assertEquals(TodoState.Todo, focus.todo)
        assertEquals(TASK_ID, focus.taskId.toString())
        assertEquals("First paragraph.\n\n  Indented details.", focus.description)
        assertEquals(LocalDateTime.parse("2026-12-07T09:00"), focus.schedule?.localTime)
        assertEquals(Repeater(RepeaterMode.CatchUp, 1, RepeaterUnit.Day), focus.schedule?.repeater)
        assertEquals(LocalDateTime.parse("2026-12-07T13:40"), child.schedule?.localTime)
        assertEquals("保存 me", focus.rawProperties["Custom_key"])
        assertEquals("typo.wav", focus.rawProperties["MILLSTONEv_SOUND"])
        assertEquals("9AD24E8B-DBE0-44B4-BB85-85847F634D41", focus.rawProperties["ID"])
        assertEquals("Morning routine.lua", focus.scriptFilename)
        assertEquals(Duration.ofMinutes(45), focus.expectedDuration)
        assertEquals(
            ReminderOptions(
                fullscreen = true,
                sound = "tones/Focus bell.wav",
                vibrate = false,
                snooze = listOf(Duration.ofSeconds(10), Duration.ofMinutes(5), Duration.ofHours(1)),
                acknowledge = false,
                priority = ReminderPriority.High,
                timeout = Duration.ofSeconds(30),
                soundRepeat = true,
                dndOverride = true,
            ),
            focus.reminder,
        )
        assertTrue(focus.requestsReminder)
        assertTrue(focus.requestsScript)
        assertEquals(ReminderOptions(), child.reminder)
        assertFalse(child.requestsReminder)
        assertFalse(child.requestsScript)
        assertNull(initialize.schedule)
        assertTrue(initialize.requestsScript)
        assertFalse(initialize.requestsReminder)
        assertTrue(initialize.reminder.snooze.isEmpty())
        assertNull(initialize.reminder.timeout)
    }

    @Test
    fun skipsBlocksDirectivesDrawersAndCommentSubtrees() {
        val result = parse(OrgSource("ignored.org", orgFixture("ignored.org")))
        assertEquals(listOf("Visible", "Visible after comments"), result.entries.map { it.title })
        assertEquals("Keep this.\n  Keep this too.", result.entries.first().description)
        assertTrue(result.entries.all { it.schedule == null && it.taskId == null })
        assertTrue(result.diagnostics.isEmpty())
    }

    @Test
    fun unterminatedBlockDoesNotPromoteItsContentsToHeadings() {
        val result = parse(source("* Visible\n#+BEGIN_SRC text\n* Hidden\nSCHEDULED: <2026-12-07 09:00>"))
        assertEquals(listOf("Visible"), result.entries.map { it.title })
        assertEquals("unclosed_block", result.diagnostics.single().code)
        assertEquals(DiagnosticSeverity.Warning, result.diagnostics.single().severity)
    }

    @Test
    fun rejectsActionableMissingOrMalformedIdWithoutInheriting() {
        val result = parse(source("""
            :PROPERTIES:
            :ID: $OTHER_ID
            :END:
            * Parent
            :PROPERTIES:
            :ID: $TASK_ID
            :MILLSTONE_REMINDER: true
            :END:
            ** Child
            SCHEDULED: <2026-12-07 09:00>
            ** TODO Metadata only
            :PROPERTIES:
            :MILLSTONE_DURATION: 7m
            :END:
            ** TODO Invalid
            SCHEDULED: <2026-12-07 09:00>
            :PROPERTIES:
            :ID: 1-1-1-1-1
            :END:
            ** TODO Plain
        """.trimIndent()))

        assertEquals(listOf("Parent", "Plain"), result.entries.map { it.title })
        assertEquals(listOf("missing_id", "missing_id", "invalid_id"), result.diagnostics.map { it.code })
        assertEquals(listOf(9, 11, 18), result.diagnostics.map { it.line })
        assertFalse(result.entries.first().requestsReminder)
    }

    @Test
    fun rejectsEveryDuplicateIdIncludingClaimsOnAlreadyInvalidHeadings() {
        val invalid = heading(id = TASK_ID.uppercase(), timestamp = "<2026-02-31 09:00>")
        val sources = listOf(
            OrgSource("z.org", heading().encodeToByteArray()),
            OrgSource("a.org", (invalid + "\n* Kept").encodeToByteArray()),
            OrgSource("b.org", heading(id = TASK_ID, title = "Also rejected").encodeToByteArray()),
        )
        val parsed = parse(*sources.toTypedArray())
        assertEquals(listOf("a.org", "b.org", "z.org"), parsed.sources.map { it.filename })
        assertEquals(listOf("Kept"), parsed.entries.map { it.title })
        val conflicts = parsed.diagnostics.filter { it.code == "duplicate_id" }
        assertEquals(listOf("a.org", "b.org", "z.org"), conflicts.map { it.filename })
        assertTrue(conflicts.all { it.line == 4 })
        assertEquals(parsed, parse(*sources.reversed().toTypedArray()))
    }

    @Test
    fun validatesDateTimeAndRejectsUnsupportedPlanningWithoutRunningScripts() {
        val invalidDates = listOf(
            "<2026-12-07 Mon>" to "schedule_missing_time",
            "<2026-12-07 ++1d>" to "schedule_missing_time",
            "<2025-02-29 09:00>" to "invalid_schedule",
            "<0000-01-01 09:00>" to "invalid_schedule",
            "<2026-13-01 09:00>" to "invalid_schedule",
            "<2026-12-07 24:00>" to "invalid_schedule",
            "<2026-12-07 09:60>" to "invalid_schedule",
            "<2026-12-07 9:00>" to "invalid_schedule",
            "<2026-12-07 09:00-10:00>" to "invalid_schedule",
            "<2026-12-07 09:00>--<2026-12-08 09:00>" to "invalid_schedule",
            "<2026-12-07 09:00 -1d>" to "invalid_schedule",
            "<2026-12-07 Mon 09:00 Tuesday>" to "invalid_schedule",
            "<2026-12-07 09:00 PST>" to "invalid_schedule",
            "<2026-12-07 09:00 +03:00>" to "invalid_schedule",
            "[2026-12-07 09:00]" to "invalid_schedule",
            "<%%(diary-date 1 1 t)>" to "invalid_schedule",
            "<2026-12-07 09:00 ++0w>" to "invalid_repeater",
            "<2026-12-07 09:00 +10001h>" to "invalid_repeater",
            "<2026-12-07 09:00 .+999999999999999999m>" to "invalid_repeater",
        )
        for ((timestamp, code) in invalidDates) {
            val result = parse(source(heading(timestamp = timestamp, properties = ":MILLSTONE_SCRIPT: run.lua")))
            assertTrue(timestamp, result.entries.isEmpty())
            assertEquals(timestamp, code, result.diagnostics.single().code)
            assertEquals(2, result.diagnostics.single().line)
        }

        val deadline = parse(source(heading(properties = ":MILLSTONE_REMINDER: true")
            .replace("SCHEDULED:", "DEADLINE:")))
        assertTrue(deadline.entries.isEmpty())
        assertEquals("unsupported_deadline", deadline.diagnostics.single().code)
        val leap = parse(source(heading(timestamp = "<2028-02-29 23:59 Thu .+2y>")))
        assertEquals(LocalDateTime.parse("2028-02-29T23:59"), leap.entries.single().schedule?.localTime)
    }

    @Test
    fun diagnosesDuplicateAndMalformedDrawersAndRecoversAtNextHeading() {
        val result = parse(source("""
            * Unclosed
            :PROPERTIES:
            :ID: $TASK_ID
            * Duplicate keys
            :PROPERTIES:
            :ID: $OTHER_ID
            :id: $OTHER_ID
            :END:
            * Duplicate drawers
            :PROPERTIES:
            :X: preserved
            :END:
            :PROPERTIES:
            :END:
            * Malformed property
            :PROPERTIES:
            :ID:not a property
            :END:
            * Stray end
            :END:
            * Duplicate schedules
            SCHEDULED: <2026-12-07 09:00>
            SCHEDULED: <2026-12-07 10:00>
            * Kept
        """.trimIndent()))
        assertEquals(listOf("Kept"), result.entries.map { it.title })
        assertEquals(
            listOf("unclosed_drawer", "duplicate_property", "duplicate_property_drawer", "malformed_property",
                "unexpected_drawer_end", "missing_id", "duplicate_schedule"),
            result.diagnostics.map { it.code },
        )
        assertTrue(result.diagnostics.all { it.filename == "tasks.org" && it.line != null })
    }

    @Test
    fun rejectsInvalidPropertiesAndUnsafeAssetReferences() {
        val invalidValues = listOf(
            ":MILLSTONE_REMINDER:", ":MILLSTONE_VIBRATE: yes", ":MILLSTONE_ENABLED: 1",
            ":MILLSTONE_FULLSCREEN: TRUE FALSE", ":MILLSTONE_PRIORITY: urgent",
            ":MILLSTONE_TIMEOUT: 0s", ":MILLSTONE_DURATION: -5m", ":MILLSTONE_DURATION: none",
            ":MILLSTONE_DURATION: 1d", ":MILLSTONE_TIMEOUT: 8761h",
            ":MILLSTONE_TIMEOUT: 9223372036854775807h", ":MILLSTONE_TIMEOUT: 9223372036854775808s",
            ":MILLSTONE_SNOOZE:", ":MILLSTONE_SNOOZE: 5m,,15m", ":MILLSTONE_SNOOZE: 5m,",
            ":MILLSTONE_SNOOZE: " + List(17) { "5m" }.joinToString(","),
            ":MILLSTONE_SOUND: /alarm.wav", ":MILLSTONE_SOUND: tones/../alarm.wav",
            ":MILLSTONE_SOUND: tones//alarm.wav", """:MILLSTONE_SOUND: C:\alarm.wav""",
            """:MILLSTONE_SOUND: tones\alarm.wav""", ":MILLSTONE_SCRIPT: nested/start.lua",
            ":MILLSTONE_SCRIPT: startup.txt", ":MILLSTONE_SCRIPT: ../startup.lua",
        )
        for (property in invalidValues) {
            val result = parse(source(heading(properties = property)))
            assertTrue(property, result.entries.isEmpty())
            assertEquals(property, "invalid_property", result.diagnostics.single().code)
            assertEquals(property, 5, result.diagnostics.single().line)
        }

        val valid = parse(source(heading(properties =
            ":MILLSTONE_TIMEOUT: 8760h\n:MILLSTONEv_SOUND: ../unknown-is-opaque",
        ))).entries.single()
        assertEquals(Duration.ofDays(365), valid.reminder.timeout)
        assertEquals("default", valid.reminder.sound)
    }

    @Test
    fun gatesActionsOnScheduleOptInEnabledAndTodoStateIndependently() {
        val properties = ":MILLSTONE_REMINDER: true\n:MILLSTONE_SCRIPT: run.lua"
        val done = parse(source(heading(title = "DONE Done", properties = properties))).entries.single()
        val disabled = parse(source(heading(properties = "$properties\n:MILLSTONE_ENABLED: FALSE"))).entries.single()
        val noTime = parse(source(heading(timestamp = null, properties = properties))).entries.single()
        val scriptOnly = parse(source(heading(
            title = "Scheduled script",
            properties = properties.replace("true", "false"),
        ))).entries.single()
        assertEquals(TodoState.Done, done.todo)
        assertFalse(done.requestsReminder)
        assertFalse(done.requestsScript)
        assertFalse(disabled.enabled)
        assertFalse(disabled.requestsReminder)
        assertFalse(disabled.requestsScript)
        assertFalse(noTime.requestsReminder)
        assertTrue(noTime.requestsScript)
        assertFalse(scriptOnly.requestsReminder)
        assertTrue(scriptOnly.requestsScript)
        assertTrue(scriptOnly.schedule != null)
    }

    @Test
    fun supportsUtf8BomCrLfAndByteFidelityAndRejectsInvalidSnapshots() {
        val utf8 = "\uFEFF* Måltid\r\n説明\r\n"
        val bytes = utf8.encodeToByteArray()
        val parsed = parse(OrgSource("unicode.org", bytes), OrgSource("empty.org", byteArrayOf()))
        val entry = parsed.entries.single()
        assertEquals("Måltid", entry.title)
        assertEquals("説明", entry.description)
        assertEquals(1, entry.line)
        assertEquals(bytes.size.toLong(), parsed.sources.last().sizeBytes)
        assertEquals(EMPTY_SHA256, parsed.sources.first().fingerprint)
        assertFalse(parsed.sources.last().fingerprint == parse(source("* Måltid\n説明\n")).sources.single().fingerprint)
        assertTrue(parse().entries.isEmpty())

        val badUtf8 = OrgSource("z.org", byteArrayOf(0xc3.toByte(), 0x28))
        assertRejected("invalid_utf8", source("* Kept only for valid snapshots"), badUtf8)
        assertRejected("duplicate_source", source("* One"), source("* Two"))
        assertRejected("file_too_large", OrgSource("huge.org", ByteArray(OrgParser.MAX_FILE_BYTES + 1)))
        assertRejected("too_many_files", *Array(OrgParser.MAX_FILES + 1) {
            OrgSource("file-$it.org", byteArrayOf())
        })
        val full = ByteArray(OrgParser.MAX_FILE_BYTES)
        assertRejected("snapshot_too_large", *Array(OrgParser.MAX_SNAPSHOT_BYTES / full.size + 1) {
            OrgSource("file-$it.org", full)
        })
    }

    private fun assertRejected(code: String, vararg sources: OrgSource) {
        val result = OrgParser.parse(sources.toList())
        assertTrue(result is OrgParseResult.Rejected)
        assertEquals(code, result.diagnostics.single().code)
    }

    private fun parse(vararg sources: OrgSource) = OrgParser.parse(sources.toList()) as OrgParseResult.Parsed

    private fun source(text: String) = OrgSource("tasks.org", text.encodeToByteArray())

    private fun heading(
        id: String = TASK_ID,
        title: String = "TODO Fixture",
        timestamp: String? = "<2026-12-07 09:00>",
        properties: String = "",
    ): String = buildString {
        appendLine("* $title")
        if (timestamp != null) appendLine("SCHEDULED: $timestamp")
        appendLine(":PROPERTIES:")
        appendLine(":ID: $id")
        if (properties.isNotEmpty()) appendLine(properties)
        append(":END:")
    }

    private companion object {
        const val TASK_ID = "9ad24e8b-dbe0-44b4-bb85-85847f634d41"
        const val OTHER_ID = "41fac95f-bce8-426a-8da6-068d51e44b20"
        const val EMPTY_SHA256 = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
    }
}

internal fun orgFixture(filename: String): ByteArray =
    checkNotNull(OrgParserTest::class.java.getResourceAsStream("/org/$filename")).use { it.readBytes() }
