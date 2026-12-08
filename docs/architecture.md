# Millstone Android architecture

## Stage 01 scaffold

The single `:app` module uses `com.minimumviablegrind.millstone` as its namespace and application ID. Source packages are introduced as their stages need them.

- `MillstoneApplication` is the manual composition root. It creates the JNI adapter and supplies the launcher ViewModel factory.
- `ui.MainActivity` hosts Compose. `ui.LauncherViewModel` calls the injected `NativeSmokeCheck` service and exposes a read-only `StateFlow`. Compose collects it with the activity lifecycle.
- `nativebridge.JniNativeSmokeCheck` loads and calls the library on an injected coroutine dispatcher, using a serial IO lane in production. `NativeSmokeBridge` owns the JNI declaration. The native library returns an integer smoke protocol version.

The launcher begins in `Checking`, moves to `Ready` when the returned version matches, and moves to `Unavailable` on a linking failure or unexpected version. The ViewModel survives activity recreation. Native loading and execution happen off the main thread. A JVM fake can provide completion or failure without loading the shared library.

## Stage 02 persistence

`domain` owns data models and repository interfaces. `data` implements them with Room, and `clock.AndroidMillstoneClock` supplies wall and monotonic readings, the local zone and an optional Android boot count. The composition root supplies both lazily. The launcher continues to use only the native smoke check.

The persistence layer keeps snapshot definitions apart from local task state and uses an append-only event ledger. Both runtime and import mutations can write state and events in one transaction. Callers receive durable records after commit. See [database ownership, constraints and migration policy](database-schema.md).

## Stage 03 Org and recurrence

`org.OrgParser` takes bounded source bytes and returns domain definitions with diagnostics or a snapshot rejection. `org.RecurrenceCalculator` computes the next local timestamp and resolved instant from explicit inputs. Both are independent of Android, Room, the system clock and file access. See the [supported Org format](org-format.md).

## Stage 04 synchronization

`sync.AndroidSharedTree` adapts SAF grants and document URIs for `SnapshotReader`. `ImportCoordinator` serializes root changes, cold-start imports and debug requests. It stages files outside the database transaction. `ImportReconciler` plans occurrence, reminder, desired alarm and subscription changes from the previous snapshot and durable runtime state inside the commit.

The launcher delegates selection to the system picker and renders Room import status through `SyncViewModel`. The debug source set owns the protected ADB receiver. See the [synchronization guide](sync-protocol.md).

## Stage 05 reminders

`reminder.ReminderTransitions` plans durable queue and action changes inside a Room transaction. `ReminderEngine` serializes delivery, invokes Android adapters after commit, and validates alarm generations. A successful import refreshes desired schedules after its commit. The Compose surfaces confirm on-screen presentation and expose only the current reminder attempt's actions. See [reminder operation and permissions](reminders.md).

## Stage 06 task execution

`task.TaskEngine` reads and applies transitions inside the runtime repository transaction. It uses the reminder action planner for Start and import reconciliation's scheduling rules for Complete. Room invalidations drive lifecycle-aware Agenda, Active task and History queries. Session durations are derived from persisted intervals and clock readings. The ViewModel requests alarm reconciliation after commit. See [task state and time policy](task-tracking.md).

## Stage 07 events and outbox

`domain.EventPayload` defines the producer contract. `events.EventJson` converts typed drafts and persisted envelopes to the wire format. The Room ledger stamps export eligibility in the state transaction. `EventDispatcher` follows committed sequence changes and reads missed batches from Room. One process-scoped `OutboxExporter` coalesces requests and serializes SAF writes through `AndroidSharedTree`. Each write precedes its durable checkpoint. Synchronization shows progress and Settings controls eligibility for new events. See the [event schema](event-schema.md) and [desktop pull workflow](sync-protocol.md#outbox-pull).

## Stage 08 automation

`automation.AutomationEngine` reconstructs subscriptions from verified SAF bytes and accepts committed events from its own dispatcher consumer. Room claims scheduled work, consumes its desired alarm and records invocation start in one transaction. Script outcomes and subscription changes are also transactional. Lua runs outside these transactions on one dedicated thread. `LuaRuntime` uses bounded binary values across JNI, and `ScriptServices` validates arguments before calling Room or requesting reminder reconciliation. The shared reminder engine invokes scheduled automation outside its presentation lock. See [Lua lifecycle, APIs and limits](lua-api.md).

## Stage 09 device integration

`device.AndroidDeviceSignals` observes process-lifetime Android broadcasts and the default network. `DeviceTransitions` filters baseline samples and duplicates before the Room ledger receives device events. The existing dispatcher supplies those events to Lua and the outbox. `SharedAssets` resolves bounded reads from the selected SAF tree. Separate Android adapters set home wallpaper and start finite script audio. Audio lifetime follows Millstone activity visibility and audio focus. See [device automation and platform limits](device-automation.md).

## Stage 10 release candidate

Import cancellation closes a still-running import while holding its coordinator lock. Room records the source tree with each import. Automation reads a consistent committed run and snapshot, and checks that the selected tree matches before dispatch and at invocation claims and service boundaries. History applies event category filters inside Room before pagination. Both reminder surfaces use Android's keyguard visibility and profile lock state for redaction. See the [release candidate report](release-candidate.md).

The [master specification](millstone-android-master-prompt.md) governs interfaces and behavior.
