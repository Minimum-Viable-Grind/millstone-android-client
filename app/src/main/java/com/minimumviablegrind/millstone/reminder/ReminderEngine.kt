package com.minimumviablegrind.millstone.reminder

import com.minimumviablegrind.millstone.domain.AlarmKind
import com.minimumviablegrind.millstone.domain.ImportedEntry
import com.minimumviablegrind.millstone.domain.MillstoneClock
import com.minimumviablegrind.millstone.domain.ReminderStatus
import com.minimumviablegrind.millstone.domain.RuntimeRepository
import com.minimumviablegrind.millstone.domain.RuntimeUpdate
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal class ReminderEngine(
    private val runtime: RuntimeRepository,
    private val definitions: suspend () -> List<ImportedEntry>,
    private val clock: MillstoneClock,
    private val alarms: ReminderAlarms,
    private val notices: ReminderNotices,
    private val alerts: ForegroundAlerts,
    private val scripts: ScheduledScriptDelivery? = null,
    newId: () -> UUID = UUID::randomUUID,
) {
    private val transitions = ReminderTransitions(newId)
    private val gate = Mutex()
    private val surfaces = MutableStateFlow(emptySet<UUID>())
    private val mutableBoard = MutableStateFlow(ReminderBoard())
    val board = mutableBoard.asStateFlow()
    private var exactAccess: Boolean? = null
    private var alarmAccuracy = AlarmAccuracy.Inexact
    private var noticed: ReminderToken? = null
    private var playing: ReminderToken? = null

    fun setSurface(surface: UUID, active: Boolean) {
        surfaces.update { if (active) it + surface else it - surface }
        if (!active && surfaces.value.isEmpty()) alerts.stop()
    }

    suspend fun refresh() = gate.withLock { settle() }

    suspend fun alarmDelivered(delivery: AlarmDelivery) {
        val script = gate.withLock {
            val alarm = transitions.validates(runtime, delivery, clock.read().instant) ?: return@withLock null
            if (alarm.kind == AlarmKind.Script) alarm else {
                settle()
                null
            }
        }
        if (script != null) scripts?.due(script)
    }

    suspend fun shownOnScreen(surface: UUID, token: ReminderToken) = gate.withLock {
        if (surface !in surfaces.value) return@withLock
        val reading = clock.read()
        var changed = false
        runtime.commit {
            transitions.visible(this, token, reading.instant).also { changed = it.reminders.update.isNotEmpty() }
        }
        if (changed && surfaces.value.isNotEmpty()) {
            runtime.reminder(token.id)?.takeIf { it.token == token && it.status == ReminderStatus.Presented }?.let {
                playing = token
                alerts.play(it)
                if (surfaces.value.isEmpty()) alerts.stop()
            }
        }
        settle()
    }

    suspend fun act(token: ReminderToken, action: ReminderAction) = gate.withLock {
        val reading = clock.read()
        runtime.commit { transitions.action(this, token, action, reading) }
        settle()
    }

    private suspend fun settle() {
        val reading = clock.read()
        runtime.commit { transitions.sweep(this, reading) }
        var presented = runtime.reminders(ReminderStatus.Presented).firstOrNull()
        val queued = runtime.reminders(ReminderStatus.Queued).sortedWith(ReminderTransitions.QUEUE_ORDER)
        val hasSurface = surfaces.value.isNotEmpty()
        if (playing != null && (!hasSurface || playing != presented?.token)) {
            alerts.stop()
            playing = null
        }
        if (noticed != null && noticed != presented?.token) {
            notices.cancel()
            noticed = null
        }
        var issue: NoticeIssue? = null
        val candidate = presented ?: queued.firstOrNull()
        if (candidate == null) notices.cancel()
        if (!hasSurface && candidate != null && noticed != candidate.token) {
            val result = notices.show(candidate, continuation = presented != null)
            issue = result.issue
            if (result.postedAt != null) {
                noticed = candidate.token
                if (presented == null) {
                    runtime.commit { transitions.visible(this, candidate.token, result.postedAt) }
                    presented = runtime.reminders(ReminderStatus.Presented).firstOrNull()
                    if (presented?.token != candidate.token) {
                        notices.cancel()
                        noticed = null
                    }
                }
            }
        }
        applySchedules()
        val upcoming = runtime.reminders(ReminderStatus.Scheduled)
        val pending = runtime.reminders(ReminderStatus.Queued).sortedWith(ReminderTransitions.QUEUE_ORDER)
        val active = presented ?: pending.firstOrNull()
        val entries = definitions()
        val taskId = active?.occurrenceId?.let { runtime.occurrence(it)?.taskId }
        val previous = mutableBoard.value
        mutableBoard.value = ReminderBoard(
            loaded = true,
            active = active,
            queued = pending,
            upcoming = upcoming,
            activeEntry = entries.firstOrNull { taskId != null && it.taskId == taskId },
            accuracy = alarmAccuracy,
            permissions = notices.permissions(),
            noticeIssue = issue ?: previous.noticeIssue.takeIf { noticed != null && previous.active?.token == active?.token },
        )
    }

    private suspend fun applySchedules() {
        val exact = alarms.exactAllowed()
        val restore = exactAccess != exact
        exactAccess = exact
        var overall = if (restore) {
            if (exact) AlarmAccuracy.Exact else AlarmAccuracy.Inexact
        } else if (alarmAccuracy == AlarmAccuracy.Failed) {
            if (exact) AlarmAccuracy.Exact else AlarmAccuracy.Inexact
        } else {
            alarmAccuracy
        }
        for (alarm in runtime.desiredAlarms()) {
            if (alarm.kind == AlarmKind.Script && scripts == null) continue
            if (alarm.appliedGeneration == alarm.generation && (!restore || alarm.dueAt == null)) continue
            val applied = alarms.apply(alarm)
            if (applied.ordinal > overall.ordinal) overall = applied
            if (applied == AlarmAccuracy.Failed) continue
            runtime.commit {
                val current = desiredAlarm(alarm.id)
                if (current?.generation == alarm.generation && current.appliedGeneration != alarm.generation) {
                    RuntimeUpdate(alarms = listOf(current.copy(appliedGeneration = current.generation)))
                } else RuntimeUpdate()
            }
        }
        alarmAccuracy = overall
    }
}
