package com.minimumviablegrind.millstone.automation

import com.minimumviablegrind.millstone.domain.AlarmKind
import com.minimumviablegrind.millstone.domain.ClockReading
import com.minimumviablegrind.millstone.domain.DesiredAlarm
import com.minimumviablegrind.millstone.domain.EventCorrelation
import com.minimumviablegrind.millstone.domain.EventPayload
import com.minimumviablegrind.millstone.domain.EventType
import com.minimumviablegrind.millstone.domain.ImportRepository
import com.minimumviablegrind.millstone.domain.ImportedEntry
import com.minimumviablegrind.millstone.domain.ImportedSnapshot
import com.minimumviablegrind.millstone.domain.InvocationKind
import com.minimumviablegrind.millstone.domain.InvocationStatus
import com.minimumviablegrind.millstone.domain.MillstoneClock
import com.minimumviablegrind.millstone.domain.NewEvent
import com.minimumviablegrind.millstone.domain.Occurrence
import com.minimumviablegrind.millstone.domain.OccurrenceStatus
import com.minimumviablegrind.millstone.domain.RecordedEvent
import com.minimumviablegrind.millstone.domain.RowEdits
import com.minimumviablegrind.millstone.domain.RuntimeRepository
import com.minimumviablegrind.millstone.domain.RuntimeUpdate
import com.minimumviablegrind.millstone.domain.ScriptFailure
import com.minimumviablegrind.millstone.domain.ScriptInvocation
import com.minimumviablegrind.millstone.domain.ScriptStorageRepository
import com.minimumviablegrind.millstone.domain.ScriptSubscription
import com.minimumviablegrind.millstone.domain.SettingsRepository
import com.minimumviablegrind.millstone.domain.SettingsPreferences
import com.minimumviablegrind.millstone.domain.SubscriptionReplacement
import com.minimumviablegrind.millstone.events.EventJson
import com.minimumviablegrind.millstone.sync.ImportReconciler
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal data class AutomationBoard(
    val folderSelected: Boolean = false,
    val enabled: Boolean = true,
    val scripts: List<ScriptStatus> = emptyList(),
)

internal data class ScriptStatus(
    val filename: String,
    val fingerprint: String?,
    val enabled: Boolean,
    val referenced: Boolean,
    val subscriptions: List<EventType>,
    val invocation: ScriptInvocation?,
)

internal class AutomationEngine(
    private val runtime: RuntimeRepository,
    private val imports: ImportRepository,
    private val settings: SettingsRepository,
    private val storage: ScriptStorageRepository,
    private val source: ScriptSource,
    private val clock: MillstoneClock,
    private val lua: LuaRuntime,
    private val requestSchedules: () -> Unit,
    private val report: (String) -> Unit,
    wallpaper: HomeWallpaperAction,
    audio: AudioPlaybackAction,
    log: (ScriptLogLevel, String, String) -> Unit,
) {
    private val gate = Mutex()
    private val active = mutableMapOf<String, Loaded>()
    private val registrationFailures = mutableMapOf<String, ScriptIdentity>()
    private val services = ScriptServices(runtime, storage, clock, ::isCurrent, requestSchedules, wallpaper, audio, log)
    private val mutableBoard = MutableStateFlow(AutomationBoard())
    val board = mutableBoard.asStateFlow()
    private var readyRoot: String? = null
    private val initialized = MutableStateFlow(false)
    private var startupEvent: RecordedEvent? = null

    suspend fun consume(record: RecordedEvent, callbackFloor: Long = 0L) = gate.withLock {
        when (record.event.type) {
            EventType.AppStarted -> {
                recoverInterrupted()
                startupEvent = record
                publish()
            }
            EventType.SyncCompleted -> {
                val config = configuration()
                if (config.importId != record.event.correlation.importId) {
                    report("Skipped callbacks for a superseded import")
                    return@withLock
                }
                readyRoot = config.snapshotRoot
                initialized.value = readyRoot != null
                reconcileStates(config)
                if (readyRoot != null && config.settings.canRunAutomation) {
                    dispatchStartup()
                    dispatch(record)
                    runPending(config)
                }
                publish()
            }
            EventType.SyncFailed -> {
                val config = configuration()
                if (readyRoot != config.settings.storageTreeUri) {
                    readyRoot = null
                    initialized.value = false
                    reconcileStates(config.copy(identities = emptyMap()))
                }
                publish()
            }
            in SUBSCRIBABLE -> {
                if (readyRoot == null) {
                    report("Skipped callback delivery before a successful import for ${record.event.type.wireName}")
                    return@withLock
                }
                if (record.sequence < callbackFloor) {
                    report("Skipped callback backlog for ${record.event.type.wireName}")
                    return@withLock
                }
                if (dispatch(record)) publish()
            }
            else -> Unit
        }
    }

    suspend fun due(alarm: DesiredAlarm) {
        if (withTimeoutOrNull(5_000) { initialized.first { it } } != true) return
        gate.withLock {
            val config = configuration()
            if (config.settings.storageTreeUri != readyRoot || readyRoot == null) return@withLock
            runScheduled(config, listOf(alarm))
            publish()
        }
    }

    suspend fun setGlobal(enabled: Boolean) {
        settings.updateSettings { it.copy(automationEnabled = enabled) }
        refreshConfiguration()
    }

    suspend fun setScript(filename: String, enabled: Boolean) {
        storage.setScriptEnabled(filename, enabled)
        refreshConfiguration()
    }

    suspend fun refreshBoard() = gate.withLock { publish() }

    private suspend fun refreshConfiguration() = gate.withLock {
        val config = configuration()
        val initialized = readyRoot != null && readyRoot == config.settings.storageTreeUri
        runtime.commit {
            // Read again inside the transaction so a concurrent import cannot restore stale alarms.
            val current = configuration()
            ImportReconciler().plan(
                this, current.snapshot, current.snapshot, clock.read(),
                current.snapshotRoot != null && current.settings.canRunAutomation,
                storage::isScriptEnabled,
            )
        }
        requestSchedules()
        if (initialized) {
            reconcileStates(config)
            if (config.settings.canRunAutomation) {
                dispatchStartup()
                runPending(config)
            }
        } else {
            reconcileStates(config.copy(identities = emptyMap()))
        }
        publish()
    }

    suspend fun shutdown() = gate.withLock {
        for (loaded in active.values) loaded.state.dispose()
        active.clear()
        lua.close()
    }

    private suspend fun configuration(): Configuration {
        val preferences = settings.settings().preferences
        val committed = imports.committedSnapshot()
        val snapshot = committed.definitions
        val root = committed.run?.sourceTreeUri?.takeIf { it == preferences.storageTreeUri }
        val referenced = snapshot.entries.filter { it.requestsScript }.mapNotNull { it.scriptFilename }.toSet()
        val identities = if (root == null || !preferences.canRunAutomation) emptyMap() else snapshot.scripts
            .filter { it.filename in referenced && storage.isScriptEnabled(it.filename) }
            .mapNotNull { it.identity(root) }.associateBy { it.filename }
        return Configuration(preferences, snapshot, identities, committed.run?.id, root)
    }

    private suspend fun isCurrent(identity: ScriptIdentity): Boolean {
        val preferences = settings.settings().preferences
        if (!preferences.canRunAutomation || preferences.storageTreeUri != identity.root ||
            !storage.isScriptEnabled(identity.filename)
        ) return false
        val committed = imports.committedSnapshot()
        if (committed.run?.sourceTreeUri != identity.root) return false
        val snapshot = committed.definitions
        return snapshot.scripts.any { it.filename == identity.filename && it.fingerprint == identity.fingerprint } &&
            snapshot.entries.any { it.requestsScript && it.scriptFilename == identity.filename }
    }

    private suspend fun reconcileStates(config: Configuration) {
        for ((name, loaded) in active.toMap()) {
            if (config.identities[name] != loaded.identity) discard(loaded)
        }
        registrationFailures.entries.removeAll { config.identities[it.key] != it.value }
        for (asset in config.snapshot.scripts) {
            if (asset.filename !in config.identities && runtime.subscriptions(asset.filename).isNotEmpty()) {
                clearSubscriptions(asset.filename)
            }
        }
        for (identity in config.identities.values.sortedBy { it.filename }) load(identity)
    }

    private suspend fun load(identity: ScriptIdentity): Loaded? {
        active[identity.filename]?.let { existing ->
            if (existing.identity == identity) return existing
            discard(existing)
        }
        if (registrationFailures[identity.filename] == identity) return null
        val run = invocation(identity, InvocationKind.Registration)
        if (!claim(identity, run)) return null
        var state: LuaRuntime.State? = null
        try {
            val host = services.bind(identity)
            state = lua.open(source.verifiedBytes(identity), host)
            val subscriptions = state.register(host).map { name ->
                SUBSCRIBABLE.firstOrNull { it.wireName == name } ?: throw LuaFailure("invalid_subscription")
            }
            if (!finish(identity, run, subscriptionTypes = subscriptions)) return null
            val loaded = Loaded(identity, state, subscriptions.toSet())
            active[identity.filename] = loaded
            state = null
            return loaded
        } catch (cancelled: CancellationException) {
            interrupt(identity, run)
            throw cancelled
        } catch (failure: Exception) {
            val code = failure.code()
            finish(identity, run, code)
            if (code !in RETRYABLE_REGISTRATION_FAILURES) registrationFailures[identity.filename] = identity
            report("Script registration failed for ${identity.filename} ($code)")
            return null
        } finally {
            state?.dispose()
        }
    }

    private suspend fun dispatchStartup() {
        val event = startupEvent ?: return
        startupEvent = null
        dispatch(event)
    }

    private suspend fun dispatch(record: RecordedEvent): Boolean {
        if (record.event.type !in SUBSCRIBABLE) return false
        val targets = active.values.filter { record.event.type in it.subscriptions }.sortedBy { it.identity.filename }
        if (targets.isEmpty()) return false
        if (record.event.correlation.causalDepth >= MAX_CAUSAL_DEPTH) {
            report("Skipped callbacks at the causal depth limit for ${record.event.type.wireName}")
            return false
        }
        if (targets.size > MAX_FANOUT) report("Capped callback fanout for ${record.event.type.wireName}")
        for (loaded in targets.take(MAX_FANOUT)) {
            val run = invocation(loaded.identity, InvocationKind.Callback, origin = record)
            if (!claim(loaded.identity, run)) continue
            evaluate(loaded, run) { it.callback(EventJson.envelope(record), services.bind(loaded.identity, record)) }
        }
        return true
    }

    private suspend fun runPending(config: Configuration) {
        val alarms = runtime.desiredAlarms().filter { it.kind == AlarmKind.Script && it.dueAt != null }
            .sortedWith(compareBy({ it.dueAt }, { it.targetId }))
        runScheduled(config, alarms)
        val entries = config.snapshot.entries.filter { it.requestsScript && it.schedule == null }
            .sortedWith(compareBy({ it.scriptFilename }, { it.taskId }))
        for (entry in entries) {
            val identity = config.identities[entry.scriptFilename] ?: continue
            val task = checkNotNull(entry.taskId)
            val entryHash = entry.entryFingerprint()
            if (runtime.unscheduledInvocation(task, entryHash, identity.fingerprint) != null) continue
            val loaded = load(identity) ?: continue
            val run = invocation(identity, InvocationKind.Unscheduled, entry, entryFingerprint = entryHash)
            if (claim(identity, run, entry)) evaluate(loaded, run) {
                it.run(context(run, entry, null), services.bind(identity))
            }
        }
    }

    private suspend fun runScheduled(config: Configuration, alarms: List<DesiredAlarm>) {
        val entries = config.snapshot.entries.filter { it.requestsScript && it.schedule != null }.associateBy { it.taskId }
        val now = clock.read().instant
        for (alarm in alarms) {
            if (alarm.kind != AlarmKind.Script || alarm.dueAt?.let { it <= now } != true) continue
            if (runtime.desiredAlarm(alarm.id)?.generation != alarm.generation ||
                runtime.scheduledInvocation(alarm.targetId) != null
            ) continue
            val occurrence = runtime.occurrence(alarm.targetId)?.takeIf { it.status == OccurrenceStatus.Open } ?: continue
            val entry = entries[occurrence.taskId] ?: continue
            val identity = config.identities[entry.scriptFilename] ?: continue
            val loaded = load(identity) ?: continue
            val run = invocation(identity, InvocationKind.Scheduled, entry, occurrence)
            if (claim(identity, run, entry, alarm)) {
                requestSchedules()
                evaluate(loaded, run) { it.run(context(run, entry, occurrence), services.bind(identity)) }
            }
        }
    }

    private suspend fun claim(
        identity: ScriptIdentity,
        run: ScriptInvocation,
        entry: ImportedEntry? = null,
        alarm: DesiredAlarm? = null,
    ): Boolean = runtime.commit {
        if (!isCurrent(identity)) return@commit RuntimeUpdate()
        if (entry != null) {
            val current = imports.snapshot().entries.firstOrNull { it.taskId == entry.taskId }
            if (current != entry) return@commit RuntimeUpdate()
        }
        if (run.kind == InvocationKind.Unscheduled && unscheduledInvocation(
                checkNotNull(run.taskId), checkNotNull(run.entryFingerprint), identity.fingerprint,
            ) != null
        ) return@commit RuntimeUpdate()
        if (run.triggeringEventId?.let { callbackInvocation(identity.filename, it) } != null) return@commit RuntimeUpdate()
        val now = clock.read()
        val cancelAlarm = if (alarm != null) {
            val current = desiredAlarm(alarm.id)
            if (current?.generation != alarm.generation || current.dueAt?.let { it <= now.instant } != true ||
                occurrence(alarm.targetId)?.status != OccurrenceStatus.Open || scheduledInvocation(alarm.targetId) != null
            ) return@commit RuntimeUpdate()
            listOf(current.copy(dueAt = null, generation = Math.incrementExact(current.generation)))
        } else emptyList()
        RuntimeUpdate(
            alarms = cancelAlarm,
            invocations = RowEdits(create = listOf(run)),
            events = listOf(scriptEvent(run, now)),
            subscriptions = if (run.kind == InvocationKind.Registration)
                listOf(SubscriptionReplacement(identity.filename, emptyList())) else emptyList(),
        )
    }.isNotEmpty()

    private suspend fun evaluate(
        loaded: Loaded,
        run: ScriptInvocation,
        work: suspend (LuaRuntime.State) -> Unit,
    ) {
        val code = try {
            work(loaded.state)
            null
        } catch (cancelled: CancellationException) {
            interrupt(loaded.identity, run)
            withContext(NonCancellable) { discard(loaded) }
            throw cancelled
        } catch (failure: Exception) {
            failure.code()
        }
        finish(loaded.identity, run, code)
        if (code != null) {
            report("Script invocation failed for ${loaded.identity.filename} ($code)")
            discard(loaded)
        }
    }

    private suspend fun finish(
        identity: ScriptIdentity,
        run: ScriptInvocation,
        failure: String? = null,
        subscriptionTypes: List<EventType>? = null,
    ): Boolean {
        var registered = false
        runtime.commit {
            if (scriptInvocation(run.id)?.status != InvocationStatus.Running) return@commit RuntimeUpdate()
            val now = clock.read()
            registered = subscriptionTypes != null && isCurrent(identity)
            val code = if (subscriptionTypes != null && !registered) "script_changed" else failure
            val outcome = run.copy(
                status = when (code) {
                    null -> InvocationStatus.Completed
                    "interrupted", "script_changed" -> InvocationStatus.Interrupted
                    else -> InvocationStatus.Failed
                }, finishedAt = now.instant, failure = code,
            )
            RuntimeUpdate(
                invocations = RowEdits(update = listOf(outcome)),
                subscriptions = if (registered) listOf(SubscriptionReplacement(
                    identity.filename, checkNotNull(subscriptionTypes).map { ScriptSubscription(identity.filename, identity.fingerprint, it) },
                )) else emptyList(),
                events = listOf(scriptEvent(outcome, now)),
            )
        }
        return registered
    }

    private suspend fun interrupt(identity: ScriptIdentity, run: ScriptInvocation) {
        withContext(NonCancellable) { finish(identity, run, "interrupted") }
    }

    private suspend fun recoverInterrupted() {
        runtime.commit {
            val now = clock.read()
            val interrupted = runningInvocations().map {
                it.copy(status = InvocationStatus.Interrupted, finishedAt = now.instant, failure = "interrupted")
            }
            RuntimeUpdate(
                invocations = RowEdits(update = interrupted),
                events = interrupted.map { scriptEvent(it, now) },
            )
        }
    }

    private suspend fun discard(loaded: Loaded) {
        active.remove(loaded.identity.filename)
        loaded.state.dispose()
        clearSubscriptions(loaded.identity.filename)
    }

    private suspend fun clearSubscriptions(filename: String) {
        runtime.commit { RuntimeUpdate(subscriptions = listOf(SubscriptionReplacement(filename, emptyList()))) }
    }

    private suspend fun publish() {
        val preferences = settings.settings().preferences
        val snapshot = imports.snapshot()
        val referenced = snapshot.entries.filter { it.requestsScript }.map { it.scriptFilename }.toSet()
        val assets = snapshot.scripts.associateBy { it.filename }
        val names = (assets.keys + referenced.filterNotNull()).sorted()
        mutableBoard.value = AutomationBoard(
            preferences.storageTreeUri != null, preferences.automationEnabled,
            names.map { name ->
                ScriptStatus(
                    name, assets[name]?.fingerprint, storage.isScriptEnabled(name), name in referenced,
                    active[name]?.subscriptions.orEmpty().sortedBy { it.wireName }, runtime.latestInvocation(name),
                )
            },
        )
    }

    private suspend fun invocation(
        identity: ScriptIdentity,
        kind: InvocationKind,
        entry: ImportedEntry? = null,
        occurrence: Occurrence? = null,
        entryFingerprint: String? = null,
        origin: RecordedEvent? = null,
    ) = ScriptInvocation(
        UUID.randomUUID(), identity.filename, identity.fingerprint, kind,
        entry?.taskId ?: origin?.event?.correlation?.taskId,
        occurrence?.id ?: origin?.event?.correlation?.occurrenceId, entryFingerprint,
        origin?.event?.id, clock.read().instant, causalDepth = origin?.event?.correlation?.causalDepth?.plus(1),
    )

    private fun scriptEvent(run: ScriptInvocation, now: ClockReading): NewEvent {
        val type = when (run.status) {
            InvocationStatus.Running -> EventType.ScriptStarted
            InvocationStatus.Completed -> EventType.ScriptCompleted
            InvocationStatus.Failed, InvocationStatus.Interrupted -> EventType.ScriptFailed
        }
        val failure = if (type != EventType.ScriptFailed) null else when (run.failure) {
            "interrupted", "script_changed" -> ScriptFailure.Interrupted
            "time_limit", "instruction_limit", "memory_limit", "context_limit" -> ScriptFailure.ResourceLimit
            "invalid_module", "invalid_result", "invalid_subscription" -> ScriptFailure.InvalidReturn
            "native_unavailable" -> ScriptFailure.Unavailable
            in RETRYABLE_REGISTRATION_FAILURES -> ScriptFailure.Unavailable
            else -> ScriptFailure.Runtime
        }
        return NewEvent.capture(
            UUID.randomUUID(), EventPayload.Script(type, failure), now,
            EventCorrelation(
                taskId = run.taskId, occurrenceId = run.occurrenceId, invocationId = run.id,
                scriptFilename = run.scriptFilename, originEventId = run.triggeringEventId,
                causalDepth = run.causalDepth ?: 0,
            ),
        )
    }

    private fun context(run: ScriptInvocation, entry: ImportedEntry, occurrence: Occurrence?) = buildJsonObject {
        put("kind", run.kind.name.lowercase())
        put("invocation_id", run.id.toString())
        put("script_filename", run.scriptFilename)
        put("task_id", checkNotNull(entry.taskId).toString())
        put("title", occurrence?.title ?: entry.title)
        put("description", entry.description)
        put("heading_path", JsonArray(entry.headingPath.map(::JsonPrimitive)))
        entry.expectedDuration?.let { put("expected_duration_seconds", it.seconds) }
        occurrence?.let {
            put("occurrence_id", it.id.toString())
            put("scheduled_at", checkNotNull(it.scheduledAt).toString())
        }
    }

    private fun ImportedEntry.entryFingerprint(): String = fingerprint(buildJsonObject {
        put("title", title)
        put("description", description)
        put("heading_path", JsonArray(headingPath.map(::JsonPrimitive)))
        put("todo", todo?.name)
        put("properties", buildJsonObject { rawProperties.toSortedMap().forEach { (key, value) -> put(key, value) } })
    }.toString().encodeToByteArray())

    private fun Exception.code() = (this as? LuaFailure)?.code ?: "runtime_unavailable"

    private data class Configuration(
        val settings: SettingsPreferences,
        val snapshot: ImportedSnapshot,
        val identities: Map<String, ScriptIdentity>,
        val importId: UUID?,
        val snapshotRoot: String?,
    )

    private data class Loaded(
        val identity: ScriptIdentity,
        val state: LuaRuntime.State,
        val subscriptions: Set<EventType>,
    )

    private companion object {
        const val MAX_CAUSAL_DEPTH = 3
        const val MAX_FANOUT = 8
        val RETRYABLE_REGISTRATION_FAILURES = setOf(
            "source_changed_reimport", "source_unavailable", "source_timeout", "missing_script", "inbox_unavailable",
        )
        val SUBSCRIBABLE = setOf(
            EventType.ReminderTriggered, EventType.ReminderAcknowledged, EventType.ReminderSnoozed, EventType.ReminderMissed,
            EventType.TaskStarted, EventType.TaskCompleted, EventType.DeviceDndChanged, EventType.DeviceChargingChanged,
            EventType.DeviceScreenUnlocked, EventType.DeviceNetworkChanged, EventType.SyncCompleted, EventType.AppStarted,
        )
    }
}
