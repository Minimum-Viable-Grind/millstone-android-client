# Millstone Android client - Master Codex prompt

## 1. Role, objective, and workflow

Act as an expert Android software engineer with experience in Kotlin, Jetpack Compose, SQLite, Android application lifecycle management, JNI, C, and embedded Lua. Build the first usable Android client for Millstone, a product of Minimum Viable Grind. The client imports Emacs Org-mode files, schedules reminders, records task execution, exports events to the desktop, and runs user-authored Lua automation.

The developer will provide a freshly initialized Git repository and a local development environment with Java, Android SDK, Android NDK, and Gradle already installed. A connected emulator or physical device may not be available to you. The initial physical target is a Google Pixel 8 running Android 17 (API 37) with developer mode enabled. Install debug builds through ADB. Future Google Play distribution is desired but not part of this release.

This file is the authoritative functional specification. Implement it in stages, using the companion stage prompts. Do not implement all stages in one pass. When given this master prompt alone, inspect the repository and toolchain, establish the documentation and implementation plan, and report blockers and decisions. Do not begin feature implementation until instructed to execute a stage. When given a stage prompt, implement only that stage and the necessary interfaces; preserve working earlier stages. If a requirement conflicts with a platform constraint, implement the closest supported behavior, document the limitation, and do not claim unsupported behavior works.

Before editing, inspect existing repository instructions, files, installed tools, and relevant dependencies. Never invent a build result, device test, SDK version, or available command. Do not silently remove unrelated files, reset Git history, commit, push, or change system-wide settings. Never require root or device-owner provisioning. Do not introduce unrelated services, cloud dependencies, or tracking/analytics. Prefer a straightforward implementation over premature abstraction.

Sections marked **Implementation defaults** fill gaps in the original requirements; use them unless the developer directs otherwise. If a material unresolved decision blocks implementation, ask a focused question rather than silently changing product behavior. Document minor decisions and assumptions in the project documentation.

## 2. Technology and build standards

- Application ID and namespace: `com.minimumviablegrind.millstone`.
- Kotlin for application code; Jetpack Compose for all application UI; MVVM; Kotlin Coroutines and Flow. Use lifecycle-aware collection and structured concurrency. No network I/O, file I/O, native execution, or database work on the UI thread.
- SQLite 3 via AndroidX Room for persistent data, including application preferences, task state, events, script storage, import status, and scheduling state. Android-managed permission grants are necessarily maintained by the OS. Export Room schemas and implement migrations; never use destructive migration as routine recovery.
- Manual dependency injection. Use explicit service interfaces and a single application composition root. Keep business rules in testable Kotlin code, separate from Android framework adapters.
- Gradle Kotlin DSL, Gradle wrapper, pinned mutually compatible dependencies and toolchain versions. Inspect installed JDK, SDK, build tools, NDK, CMake, and Gradle before selecting versions. Prefer compileSdk and targetSdk 37 if supported by the available stable toolchain. Do not silently lower targetSdk to avoid permission or lifecycle restrictions. Record any temporary compatibility choice as a blocker. Implementation default: minSdk 34, unless a documented toolchain issue or developer direction requires otherwise. Target arm64-v8a for the Pixel and x86_64 for a compatible emulator. Support Android's native page-size requirements; use a compatible NDK and verify alignment where possible.
- Native application-owned code must be portable C99, compiled using Android NDK Clang and CMake. Use JNI for a narrow Kotlin/native boundary. Enable strict warning checks for project-owned C (`-Wall -Wextra -Wpedantic`, warnings as errors where compatible). Do not force these flags onto third-party Lua code or NDK headers. Build embedded Lua 5.4 from a pinned, verifiable upstream release; include its license, exact version, source provenance and checksum. Do not depend on an external Lua executable, download code at runtime, or use native binaries of unknown origin.
- JUnit for JVM unit tests; Android instrumentation tests for Room, Android framework integrations, Compose, and native/JNI behavior. Deterministic clocks, test doubles, and fixtures for time, scheduling, files, events, and Lua platform calls. Use Logcat with consistent tags and useful context; avoid emitting whole task descriptions, scripts, or sensitive data unnecessarily.
- Keep the APK installable and runnable after each implementation stage. Use `./gradlew assembleDebug testDebugUnitTest lintDebug` (adapt task names if module configuration requires it) and run `connectedDebugAndroidTest` when a device is available and authorized. Record actual command outputs/status and clearly distinguish unexecuted tests from passing tests. Do not claim physical device behavior based only on JVM tests.

## 3. Architecture and boundaries

Use an event-driven architecture with durable SQLite state and a typed in-process event dispatcher. Suggested packages/components: `domain`, `data`, `org`, `sync`, `reminder`, `clock`, `events`, `automation`, `device`, `ui`, and native source under `app/src/main/cpp/`. Choose a simple layout and document it.

- Org parser produces validated task definitions and diagnostics; it has no database or Android dependencies.
- Import coordinator reads shared files, validates a snapshot, replaces imported definitions transactionally, reconciles local state, and requests alarm/script updates.
- Repositories own database transactions. A state change and its corresponding durable event must be committed atomically. Publish events only after commit; do not use an in-memory bus as the sole event record. Serialize state-changing operations where necessary to prevent duplicate reminders, imports, and sessions.
- Reminder engine manages persisted reminder occurrences, queueing, alarm registration, notification presentation, and acknowledgment. Kotlin implements Android operations and permission checks.
- Time-tracking engine implements task execution state and elapsed-time calculations.
- Event recorder and exporter maintain append-only event history and daily JSONL files.
- Lua engine owns the C interpreter and exposes only the documented Millstone API through JNI. Kotlin provides task/reminder/device/storage/audio services. Serialize native calls and callbacks on a dedicated execution context; do not access Room directly from C.
- Device adapters observe supported Android events while the relevant process is active and report availability honestly. UI reads state via ViewModels; ViewModels invoke domain use cases rather than controlling the database or alarms directly.

No server, accounts, remote sync, HTTP automation, Org editing, or general-purpose Android task automation outside the documented API is required.

## 4. Shared storage and desktop synchronization

### 4.1 Directory layout

The desktop authoritatively manages task definitions and scripts. Android manages task execution records and events. The initial transfer method is ADB, not an in-app sync protocol. Example Android shell location:

```text
/sdcard/Millstone/
    inbox/
        tasks.org
        morning.lua
    outbox/
        2026-12-07.jsonl
    sounds/
        reminder.wav
    wallpapers/
        focus.png
```

Use the Storage Access Framework (SAF) and `ACTION_OPEN_DOCUMENT_TREE` for first-run user selection of the Millstone root. Persist the read/write URI grant and store the selected tree URI in Room. Use `ContentResolver`/document APIs rather than assuming that a shell pathname is accessible to the app. Create missing expected subdirectories with permission; report unavailable or revoked access in Settings. Do not require broad all-files access. Support UTF-8 text, and use stream-based reading with explicit size bounds. Implementation default: scan direct `.org` files in `inbox` only, in deterministic filename order; Lua scripts are also direct children of `inbox`. Sound and wallpaper references are relative to their respective directories. Do not allow path traversal, absolute paths, or arbitrary file access. Cache validated assets privately when required for stable Android media URIs or native access.

### 4.2 Import triggers and ADB

Import on application startup (cold initialization, not every recomposition or activity resume) and on an explicit ADB import request. Do not add a periodic scanner, file watcher, manual import button, or polling service. The desktop script sends the import request only after files have transferred successfully; no additional transfer protocol or temporary filename requirement is necessary. Startup import must still handle interrupted transfers and invalid files safely.

Provide a documented debug-only ADB entrypoint. Prefer an explicit debug-manifest receiver, protected by an Android permission verified to be held by the ADB shell (for example `android.permission.DUMP` if supported), delegating to a bounded asynchronous import worker. Verify that arbitrary third-party apps cannot invoke it and that the receiver is absent from release manifests. If that design cannot be verified on the target, implement a documented debug-only alternative such as ADB instrumentation. Do not expose an unprotected production component. Example desired command, to be confirmed against the actual implementation:

```sh
adb shell am broadcast -a com.minimumviablegrind.millstone.IMPORT \
  -n com.minimumviablegrind.millstone/.debug.ImportReceiver
```

A broadcast being delivered is not proof of import completion. Provide a unique import ID, status in the Synchronization screen, and a machine-readable completion/failure line in Logcat, and document how the desktop script can wait for that specific result. Reject/coalesce concurrent imports without concurrent destructive changes. A force-stopped application may require manual launch first; document the tested behavior. On initial setup, run the startup import once the storage grant is available.

### 4.3 Replacement and reconciliation

Each successful explicit ADB import replaces all previous imported task definitions, properties, source metadata, and script definitions with the contents of the current snapshot. **Implementation default:** use the same snapshot import on startup. Do not modify or delete the source Org or Lua files. Do not delete or truncate existing outbox logs during import. Do not clear the entire database, preferences, local task state, recurrence ledger, event history, export state, or script storage.

Read and validate the snapshot before replacing definitions; commit replacement/reconciliation atomically. An unreadable root/file, unexpected directory listing failure, or fatal decoding/IO failure must abort the replacement and preserve the last good snapshot. An accessible, successfully enumerated empty inbox intentionally replaces imported definitions with an empty set. For malformed individual entries, import the other valid entries and record diagnostics; reject every entry involved in a duplicate ID conflict rather than arbitrarily choosing one. Report partial success with error counts. Store source filename and line number for diagnostics.

After commit, cancel obsolete alarms and pending reminders, reconcile future alarms by stable occurrence identity, and rebuild subscriptions for active scripts. Removed or disabled tasks are no longer actionable. Keep history and any currently running/paused session as an archived snapshot so it can be stopped/completed without reviving the removed task. Retain active state for unchanged task IDs. Avoid duplicate reminders, duplicate script runs, and duplicate subscriptions on repeated imports. Changes to title/description alone must not reset a completed occurrence or rerun a scheduled script for that occurrence. Process overdue actions after import and reconciliation. Use persisted desired scheduling state and idempotent operations so an interrupted alarm update can be repaired at the next startup.

## 5. Org-mode parser and task properties

Support only the following subset, not the full Emacs Org parser:

- Headings and nested headings with `*` markers; preserve hierarchy and source positions.
- Explicit TODO and DONE keywords only. Recognize no custom TODO sequences in this version. Ignore comments, source/example block contents, and other unsupported constructs rather than treating their embedded headings as real actionable entries. Preserve plain text descriptions outside drawers/planning lines. Do not evaluate Emacs Lisp or Org macros.
- `SCHEDULED:` active timestamps in the form `<YYYY-MM-DD Ddd HH:MM>` with optional repeater (`+`, `++`, `.+`) followed by a positive integer and `h`, `d`, `w`, `m`, or `y`. Weekday text is optional, may appear before or after the time, and is not authoritative; validate the actual date and 24-hour time. Support no time ranges, warnings, deadlines, diary sexps, inactive timestamps, or custom time-zone syntax. Report malformed/unsupported scheduling syntax for actionable entries instead of guessing. A scheduled date without a time is malformed and creates neither a reminder nor a scheduled script execution; do not reinterpret it as an unscheduled script.
- Entry-local `:PROPERTIES:` / `:END:` drawers, `:KEY: value`. Preserve all original properties (including unrecognized keys) in SQLite. No property inheritance, including `ID`. Do not infer a reminder from a parent heading. Report malformed drawers and duplicate keys.
- Require a stable UUID `ID` for each actionable entry (an entry with a schedule, a TODO/DONE task with Millstone metadata, or an entry with a script). Non-actionable headings may omit ID. Normalize UUID representation consistently and reject duplicate IDs across files. Scheduled entries without the reminder flag can appear in the read-only agenda, but do not create reminders. A heading without a TODO keyword can have a schedule or a script, including an unscheduled initialization entry. DONE entries never trigger reminders or scripts. A task without scheduling information is valid when used for an unscheduled script; otherwise it cannot create a scheduled reminder.

### 5.1 Properties and defaults

Use explicit entry-local property values. Case-insensitive `true` and `false` are the only supported booleans (implementation default); a present but empty/invalid boolean is an error, not true. Whitespace around scalar values may be trimmed. Values are validated, not silently coerced. Invalid actionable entries are skipped with diagnostics. `MILLSTONE_SOUND` is the correct spelling; `MILLSTONEv_SOUND` is not a recognized alias.

| Property | Value / meaning | Default |
| --- | --- | --- |
| `ID` | UUID, stable task identity | Required |
| `MILLSTONE_REMINDER` | Boolean; explicitly opt in to reminders | `false` |
| `MILLSTONE_FULLSCREEN` | Boolean; request full-screen presentation | `false` |
| `MILLSTONE_SOUND` | Relative filename in `sounds/`, or `default` for system alert | System default |
| `MILLSTONE_VIBRATE` | Boolean | `true` |
| `MILLSTONE_SNOOZE` | Comma-separated positive durations, e.g. `5m,10m,15m` | `5m,15m` |
| `MILLSTONE_ACKNOWLEDGE` | Boolean; require explicit acknowledgment | `true` |
| `MILLSTONE_PRIORITY` | `low`, `normal`, `high` | `normal` |
| `MILLSTONE_SCRIPT` | Relative `.lua` filename in `inbox/` | None |
| `MILLSTONE_DURATION` | Positive duration; informational only | None |
| `MILLSTONE_TIMEOUT` | Positive duration until a presented, unanswered reminder is missed; `none` disables timeout | `none` |
| `MILLSTONE_SOUND_REPEAT` | Boolean; loop reminder sound while the supported presentation is active | `false` |
| `MILLSTONE_DND_OVERRIDE` | Boolean; request permitted DND interruption | `false` |
| `MILLSTONE_ENABLED` | Boolean; whether entry actions are enabled | `true` |

Implementation defaults for the four additional properties and duration syntax: accept positive integer seconds (`s`), minutes (`m`), hours (`h`) for elapsed durations; support `none` for timeout and for disabling snooze; reject an empty snooze list. Reject overflow and unreasonable values, document limits and validation. Calendar repeater units are separate from elapsed-duration units. An explicit false `MILLSTONE_REMINDER` must not schedule a reminder. A script can run independently of the reminder flag. Disabled entries are visible for inspection but trigger no new actions. Missing sound assets fall back to the default sound and log a diagnostic; missing script assets prevent that script from running but need not suppress an otherwise valid reminder. Record asset errors clearly.

Example fixture:

```org
* Millstone development
** TODO Write unit tests
SCHEDULED: <2026-12-07 Mon 09:00 ++1d>
:PROPERTIES:
:ID: 9ad24e8b-dbe0-44b4-bb85-85847f634d41
:MILLSTONE_REMINDER: true
:MILLSTONE_FULLSCREEN: true
:MILLSTONE_SOUND: reminder.wav
:MILLSTONE_VIBRATE: true
:MILLSTONE_SNOOZE: 5m,15m
:MILLSTONE_ACKNOWLEDGE: true
:MILLSTONE_PRIORITY: high
:MILLSTONE_SCRIPT: morning.lua
:MILLSTONE_DURATION: 45m
:END:
Write and run the unit tests for the parser.

* Initialize automation
:PROPERTIES:
:ID: 41fac95f-bce8-426a-8da6-068d51e44b20
:MILLSTONE_SCRIPT: initialize.lua
:END:
```

### 5.2 Time and recurrence

Do not implement time-zone selection, travel handling, or time-zone conversion in Org syntax. Interpret scheduled values using the device's current local wall clock (the initial device is set to Pacific time). Use `java.time` and Android time APIs; do not hardcode UTC-8. Store scheduled local date/time and resolved instant as appropriate; store event timestamps in UTC ISO 8601. Daily log filenames use the device's local calendar date at event capture. Use test clocks and document daylight-saving ambiguity/gap resolution. If the system clock changes, recover on next startup. No cross-time-zone behavior is promised.

Implement the Org repeater semantics for all three types and all five units. Calculate on completion locally:

- `+Nunit`: add one interval to the occurrence's scheduled local timestamp, even if the new occurrence is in the past.
- `++Nunit`: advance by at least one whole interval from the scheduled timestamp, and by additional whole intervals until the result is strictly later than the completion time, preserving the recurrence pattern where applicable.
- `.+Nunit`: advance relative to the actual completion time/date; for calendar units preserve the original scheduled time of day per Org semantics, and for hours use the actual completion time. Verify behavior against the upstream Org manual and, if available, Emacs fixtures; document the supported calendar month/year end behavior and test it.

Completion, not reminder acknowledgment, snooze, or stopping a session, advances a recurring task. A scheduled script runs once per occurrence independently of reminder delivery; script-only recurring entries may be completed through the Agenda if they need advancement. Never generate unbounded catch-up occurrences automatically. At most one open recurring occurrence per task is scheduled at a time. If completing `+` produces a past occurrence, make that occurrence due immediately, one at a time.

Persist a stable occurrence key (task UUID + original occurrence scheduled local timestamp; use a distinct persistent UUID for Lua-created reminders) and an occurrence/completion ledger. Keep the original imported schedule separate from the locally advanced schedule. If reimported source scheduling fields are unchanged, retain the locally advanced cursor and terminal occurrence state. If the desktop supplies a changed schedule or repeater, honor the desktop's definition, reconcile against already-recorded occurrence history and do not replay an already-completed occurrence. Document the behavior for explicit rescheduling to a previously completed timestamp. Implement a bounded recurrence algorithm and tests for late completion, leap years, month ends, repeated reimport, and completion after restart.

## 6. Persistence model

Use Room entities, DAOs, and repositories with indexes, uniqueness constraints, and appropriate foreign keys. The exact table naming is an implementation detail; document the schema and ownership explicitly. At minimum persist:

- Imported source file identity and fingerprint; imported task UUID, source path/line, heading hierarchy, title, TODO state, description, schedule, repeater, typed Millstone properties, raw properties, and script reference; script asset fingerprint and diagnostics.
- Locally persistent task occurrence ledger and recurrence cursors, reminder instances and delivery/acknowledgment/snooze/timeout state, task session intervals and state, and Lua-created reminders. Retain task identity/title snapshots independent of deletable imported definitions; never cascade-delete history when a definition is replaced.
- Event ledger (unique event ID, monotonic database sequence, UTC timestamp, local export date, type, correlation IDs, JSON payload), export progress, import run status and diagnostics.
- Settings/preferences, generated per-install device UUID, selected SAF URI, script enablement settings, script invocation ledger, script subscription descriptors, and script-specific key/value data.

All mutable persistent state belongs in Room except Android-owned grants/notification channels, caches, and native ephemeral state. Expose typed settings through a repository. Use database transactions for session transitions, reminder resolution, recurrence updates, and event writes. Do not export private DB files to shared storage. Use fake repositories and in-memory databases in tests. Do not store Lua closures or interpreter pointers in SQLite.

## 7. Reminder engine and UI

Schedule future reminders using one-shot `AlarmManager` alarms and explicit immutable `PendingIntent`s with stable unique identities. Prefer exact alarms when the user has granted `SCHEDULE_EXACT_ALARM` access; check `canScheduleExactAlarms()`, explain how to grant access, and handle revocation and denied access. Use a documented inexact fallback where possible and label timing degraded. Do not request policy-restricted `USE_EXACT_ALARM` solely to avoid user approval. Scheduled Lua actions use the same durable scheduling infrastructure, independent of the reminder flag. Receivers must remain bounded; dispatch longer work through a suitable Android-supported mechanism. Validate occurrence status and schedule generation on delivery to reject stale or duplicate alarms.

On startup, restore persisted desired alarms, queue unresolved reminders and any overdue pending occurrences immediately (no age/grace cutoff), including those missed while powered off. Do not mark an alarm as missed merely because the phone was powered off. Do not require automatic startup at reboot, a boot receiver, continuous foreground service, or guaranteed processing while the app is closed, force-stopped, screen is off, device is sleeping/Dozing, or OS kills the process. Ordinary OS-managed alarm delivery is best effort in these situations. User will launch Millstone after reboot. If permission or OS conditions prevent delivery, show this explicitly; never pretend a reminder was displayed when it was not.

Use a single active reminder presentation; queue additional due reminders by priority (`high`, `normal`, `low`), then scheduled time, then stable ID. Do not preempt an already displayed reminder. Record logical `reminder.triggered` when an occurrence becomes due and enters the queue, not on every activity creation. A snooze reschedules the same occurrence with a new delivery attempt; record the new trigger on each distinct attempt, not on duplicate OS delivery. Include original scheduled time and effective delivery time in event data.

For fullscreen requests, use a high-importance notification channel and supported full-screen notification intent, or the app's own UI when already foreground. Declare/check `USE_FULL_SCREEN_INTENT` where appropriate, use `NotificationManager.canUseFullScreenIntent()` and settings entrypoint, and request `POST_NOTIFICATIONS` when needed. If Android refuses full-screen launch, use a normal/high-importance notification with a tap/action opening the same persisted reminder. Android can show a heads-up notification while the device is unlocked. Do not launch activities illegally from the background or abuse overlays, accessibility services, device admin, launcher replacement, or hidden APIs. Do not interfere with emergency calls, Home/system navigation, screen lock security, or user exit. No kiosk or lock-task mode in this version.

Keep the full-screen interface simple: title, parent heading/context, scheduled time, expected duration if present, elapsed task time, large Start/Pause/Resume control, Snooze options, an explicit acknowledgment/dismiss button, and optional collapsed description. Provide Stop and Complete on the active task UI (and accessible from the reminder/task screen). Use a readable high-contrast layout and large touch targets. When full-screen presentation is active use supported keep-screen-on and show-when-locked/turn-screen-on APIs, without dismissing the keyguard or revealing sensitive descriptions on a locked device. Do not keep the screen awake outside active presentation. When acknowledgment is required, Back does not dismiss the pending reminder inside its activity, but Home and Android's system controls must remain available. Returning to Millstone reopens the pending reminder. A system notification dismissal or UI interruption is not equivalent to acknowledgment.

**Implementation defaults for action semantics:** Start implicitly acknowledges the active reminder and starts/resumes tracking; Acknowledge closes the reminder without starting work; Snooze closes it temporarily and schedules a new attempt without acknowledgment; Dismiss is available only when acknowledgment is not required, and records `reminder.dismissed`. Provide a safe explicit acknowledgment action in every required-acknowledgment screen. If a timeout is configured, it starts when the reminder is presented via app UI or successfully posted notification, not while queued; on expiration, record `reminder.missed`, stop alerts, and allow the user to access the task later. With timeout `none`, wait for explicit action. Persist the deadline and reconcile on resume/restart. Stop sound and vibration on acknowledgment, snooze, dismissal, timeout, or loss of an active playback lifecycle. Avoid duplicate playback on configuration changes. Do not let playback run indefinitely outside an OS-permitted component. If permission prevents any presentation, retain pending state, surface diagnostics, and retry when appropriate; do not start the timeout merely for a failed notification.

Honor each task's sound/vibration preferences and priority as far as Android permits. Notification channel sound, vibration, and importance settings are user-controlled once created; do not recreate channels to override the user's choices. Use stable appropriately configured channels and a controlled media/vibration service for active presentation when supported, avoiding double audio or vibration. A finite, user-initiated or alarm-associated foreground service may be used only if required and permitted; no permanent service. Use appropriate audio attributes, respect audio focus and DND, and handle Android 17 background audio restrictions. DND override is an opt-in request subject to user-granted notification policy access and channel/system settings; never change the user's global DND state or bypass Android restrictions. Report denied or degraded behavior.

## 8. Task execution and time tracking

Imported task definitions are read-only in Android. User may change local execution state. Provide Start, Pause, Resume, Stop, and Complete actions. At most one task may be running across the whole app; multiple paused sessions are allowed. Starting/resuming another task atomically pauses the current task and records both transitions. Do not auto-resume another task when the current one stops.

- Start creates a session UUID and an open running interval; record `task.started` with start time.
- Pause closes the running interval and records `task.paused`. Resume opens a new interval in the same session and records `task.resumed`.
- Stop ends the session without marking the occurrence done; record `task.stopped`. A later Start makes a new session for the same incomplete occurrence.
- Complete ends any active/paused session, marks the occurrence complete, records `task.completed` exactly once, cancels its outstanding reminders, and computes the next recurrence if applicable. Completing a task without starting it is permitted and creates no fabricated tracked time. Do not write DONE back to Org files. A one-off completed task remains locally completed on unchanged reimport.

Use persisted UTC wall timestamps for audit and monotonic elapsed time (`SystemClock.elapsedRealtime()`) within a boot for elapsed duration. Persist interval start metadata and accumulated durations. Account for reboot/clock discontinuities with a documented fallback; do not report negative elapsed time. Implementation default: if a running task survives reboot, continue counting via nonnegative wall-clock difference, and indicate estimated time in history if necessary. Time tracking continues when the UI closes or phone locks; no timer service is required. On reopening, derive current elapsed time from persisted state and the clock. Exclude paused intervals. Treat `MILLSTONE_DURATION` strictly as display information; expiration must not trigger a reminder, pause, stop, or completion.

## 9. Event schema and daily outbox export

Persist all listed events, including observed device events, in SQLite. Allow per-category outbox export settings (all categories enabled by default); disabling export does not suppress local event recording. Do not collect unrelated device data. Observe device changes only while supported, not by keeping an always-running process. Use typed payloads, versioned schema, stable IDs, and documented correlation fields.

Initial event types (record all when applicable):

```text
task.started
task.paused
task.resumed
task.stopped
task.completed
reminder.triggered
reminder.acknowledged
reminder.dismissed
reminder.snoozed
reminder.missed
script.started
script.completed
script.failed
sync.started
sync.completed
sync.failed
app.started
device.dnd.changed
device.charging.changed
device.screen.unlocked
device.network.changed
```

Example event (actual JSONL writes one compact UTF-8 JSON object per line ending in LF):

```json
{"schema_version":1,"event_id":"55ab17cd-e82b-4297-a12a-584c126f90b1","event":"task.started","timestamp":"2026-12-07T17:00:00.000Z","device_id":"android-01","task_id":"9ad24e8b-dbe0-44b4-bb85-85847f634d41","occurrence_id":"example-occurrence-id","session_id":"0e76b06f-ada5-4cff-b159-f078e7640f06","data":{"title":"Write unit tests","source":"user"}}
```

Use a generated per-install device UUID instead of the illustrative `android-01`. Include task/occurrence/session IDs only where relevant; include script identity, reminder ID, import ID or other correlation in data when relevant. Do not export raw script source, Wi-Fi SSIDs, network addresses, or hardware identifiers. Define required fields and payload schema for every event in `docs/event-schema.md`; do not change an existing schema silently. Record diagnostic errors in Logcat and appropriate event payloads without recursive logging loops.

Write one `YYYY-MM-DD.jsonl` file per local capture date to `outbox/`. The SQLite ledger is authoritative. Export automatically after event commit (batched where necessary) and retry pending exports at startup and when storage becomes accessible, with a single serialized writer. No periodic import or export service is required. Maintain an export checkpoint and stable IDs. Use SAF-compatible append/write behavior; validate the selected provider. Handle crash between writing a line and checkpointing, partial trailing lines, storage loss and interrupted writes without silently dropping committed events. If needed, inspect the existing day's complete records and repair/rebuild a damaged day's file from the database using a private temporary copy; never truncate/delete outbox logs as part of an import. Preserve valid existing records; document any provider-specific non-atomic behavior. At-least-once export is acceptable; the desktop must deduplicate by event UUID. Never claim exactly-once semantics across SQLite and a separate filesystem.

The developer will write the desktop Bash script; do not implement a desktop application or a sync acknowledgment protocol. Document `adb pull` usage and recommend copying the current day's file without deleting it while open for writes; tolerate an incomplete final line on the desktop and re-read it later. Closed-day files can be archived/removed by the desktop after successful ingest, provided export is complete. Do not recreate previously exported and deliberately removed files unless there are pending events for that date or an explicitly requested recovery. The app does not purge local event history or daily files automatically in this release.

## 10. Embedded Lua automation

### 10.1 Runtime and trust boundary

The developer alone authors scripts in this release; treat them as trusted user automation. No per-script approval workflow, marketplace, third-party scripting, remote downloads, or HTTP API. Nevertheless, protect the app from accidental script errors. Provide a global automation enable/disable setting, default enabled after the user selects the inbox; display errors and imported script status in the Automation screen. Execute Lua 5.4 embedded in C, via JNI, on a dedicated serial execution context. Use one isolated Lua state per active script identity (normalized filename; change in content replaces state), independent script key/value storage, explicit memory limits using an allocator, instruction/deadline checks via hooks, and protected execution. Implementation defaults: 16 MiB per script Lua heap, 2 seconds of Lua execution per invocation, bounded event queue/callback fanout, configurable documented asset limits. Limits are safeguards, not a security guarantee. Ensure the Kotlin bridge also bounds service calls; Lua hooks alone cannot interrupt a blocked JNI call. Use lifecycle cancellation and safe cleanup. Do not allow Lua errors or longjmp to cross JNI/Kotlin frames. Check JNI exceptions, reference lifetimes, thread ownership, and Unicode conversion. Avoid logging native stack secrets.

Load text chunks only. Expose only the standard Lua libraries necessary for math, strings, tables, UTF-8, and safe base operations. Do not expose unrestricted `os`, `io`, `debug`, `package`, `require`, `load`, `loadfile`, `dofile`, native module loading, or arbitrary Java/JNI access. Do not expose unbounded coroutine/thread creation. Access assets by validated logical name through Kotlin services. Reject unsupported types and malformed arguments. Ensure resource cleanup on script replacement/removal, timeout, app shutdown and errors. Document that this is a guardrail for trusted code, not a hardened sandbox for hostile third-party code.

### 10.2 Invocation and subscription lifecycle

Run a script associated with a scheduled actionable Org entry once per occurrence at the scheduled time, independent of whether `MILLSTONE_REMINDER` is true. If overdue at startup, execute once after successful initialization/import. A valid unscheduled script runs once after its initial successful import and again only when its relevant entry content or script bytes change. Use an execution ledger keyed by task UUID plus occurrence or fingerprint as appropriate. Repeated imports of unchanged content do not repeat the script. Persist invocation start and outcome. Do not automatically retry an invocation that may have performed side effects before a crash; record it as interrupted/failed and expose the result. Exactly-once external side effects cannot be guaranteed. Disable scripts removed from the current definitions, DONE, or disabled entries.

**Implementation default for script file contract:** a script is a Lua text module returning a table with optional `register` and `run` functions. Loading the file defines functions only; it must not cause automation side effects. Register callbacks via `millstone.event.on` inside `register`. Call `register` when a referenced enabled script is first loaded or reconstructed after restart/content change, once per script identity, not once per referring task. `run(context)` is invoked only for the task-specific scheduled/import execution. This separation prevents subscription restoration from replaying one-time actions. Persist registration descriptors (script identity, version, event name); recreate function references by reloading source and calling `register`, not by attempting to serialize Lua closures. Remove stale callbacks when script changes, becomes disabled or is no longer referenced. Script storage remains under its stable logical filename across content updates. On startup import definitions, load enabled registrations, dispatch `app.started` once per normal process initialization (including initial setup when possible) and post-commit `sync.completed`, then run due/changed scripts with documented deterministic ordering. Do not replay historical device events automatically.

Example `inbox/morning.lua`:

```lua
return {
    register = function()
        millstone.event.on("device.dnd.changed", function(event)
            if event.data.enabled then
                millstone.device.set_wallpaper("focus.png")
            end
        end)
    end,
    run = function(context)
        millstone.reminder.create({
            title = "Take a break",
            delay = 300,
            fullscreen = true,
            sound = "reminder.wav"
        })
        millstone.audio.play("reminder.wav")
        local count = millstone.storage.get("execution_count", 0)
        millstone.storage.set("execution_count", count + 1)
        millstone.log.info("Script executed successfully")
    end
}
```

Define context fields, event table shape (same names as the event envelope), and an explicit API error contract. Implementation default: invalid programmer arguments raise a Lua error, while expected OS/permission failures return `nil, error_message`; successful actions return a suitable value (`true` or ID). Failed script/callback must record `script.failed` without crashing the app or stopping unrelated callbacks. During register, permit only subscription registration, logging, and read-only storage access; reject reminder creation, audio, wallpaper changes, and persistent writes. Do not run callbacks inside Room transactions or on Android main thread. A callback receives a detached immutable-by-convention copy of the event data. Track originating event and causal depth; prevent unbounded event feedback and diagnostic self-triggering. Do not silently drop a durable application event when a callback is skipped; log the callback limitation.

### 10.3 Initial API only

Implement real, tested functionality for these six namespaces. Do not include fake success methods for later namespaces.

| Namespace | Minimum API |
| --- | --- |
| `millstone.event` | `on(event_name, callback)` registers a callback during `register`; validate supported names |
| `millstone.reminder` | `create(options)` creates and persists an independent reminder, returning its UUID. Options include required title, nonnegative delay in seconds, optional fullscreen, sound, vibrate, snooze, acknowledge, priority, timeout, sound_repeat, dnd_override; apply equivalent defaults and validation. Use a stable persisted due instant and standard queue/notification engine. |
| `millstone.device` | `set_wallpaper(filename)` sets home-screen/system wallpaper using supported Android wallpaper APIs, not lock-screen wallpaper. Permission/state failures must be reported. |
| `millstone.audio` | `play(filename)` plays a finite sound from `sounds/` when allowed by Android; no arbitrary filesystem/URI or indefinite background audio. Return failures clearly. |
| `millstone.log` | `debug(message)`, `info(message)`, `warn(message)`, `error(message)` to Logcat with script context and bounded messages. |
| `millstone.storage` | `get(key, default)`, `set(key, value)` persistent script-isolated key/value store; support bounded JSON-compatible scalars and tables, reject cycles/functions/userdata; document nil/delete semantics. |

The following namespaces are deferred: `millstone.task`, `millstone.clock`, `millstone.timer`, `millstone.notification`, `millstone.journal`, `millstone.ui`, `millstone.http`.

### 10.4 Subscribable events

Support the originally requested event subscriptions:

```text
reminder.triggered
reminder.acknowledged
reminder.snoozed
reminder.missed
task.started
task.completed
device.dnd.changed
device.charging.changed
device.screen.unlocked
device.network.changed
sync.completed
app.started
```

Other event types in section 9 are still recorded, but are not required as Lua subscriptions in this release. Use Android-supported observation mechanisms: notification interruption filter change, power connection/disconnection, user-present/unlock signals, and ConnectivityManager callbacks with necessary permission. Distinguish charging state from plug state in payload; define DND enabled as a non-ALL interruption filter; report network available/type transitions without SSIDs or IP addresses. Register/unregister safely and suppress duplicate reports of unchanged state. Do not synthesize device events that were not observed; initial queried state is distinct from a transition. While Millstone is not running, these events may be unavailable; no permanent background service, boot listener, or guarantee of complete event capture. Document which events work in foreground and while process is alive on the actual target.

## 11. Application screens

Create minimal functional Compose screens, with clear empty/error states and navigation. Use real state and actions, no placeholder dashboards or fake data in production.

- Dashboard: current active task and upcoming reminders; quick access to pending reminder.
- Agenda: imported scheduled tasks, hierarchy, status and details, read-only definitions; local Start/Resume/Complete actions as appropriate.
- Active task: title, expected duration, elapsed time, Start/Pause/Resume/Stop/Complete; show paused tasks for resumption.
- History: task sessions, durations, and chronological event history (filterable by task/event category if practical).
- Automation: scripts, enabled status, subscriptions, last invocation/outcome, failures, global automation setting.
- Synchronization: selected root, last import/export status, import counts and error details with source filename and line. No manual import button.
- Settings: Room-backed defaults where configurable, directory selection, permission status/settings links (notifications, exact alarms, full-screen intents, DND access), export category toggles, and script enablement. Display platform restrictions and degraded capability rather than silently claiming permissions were granted.
- Reminder activity/screen described in section 7.

No editing of imported titles, schedules, descriptions, properties, or scripts. Acknowledging or completing a task changes local state only.

## 12. Documentation and deliverables

Create and maintain:

- `AGENTS.md`: concise repository instructions for Codex/agents, build commands, standards, testing, source-of-truth spec, stage gates, no fabricated results.
- `README.md`: prerequisites, pinned toolchain, build/install commands, first-run storage and permissions, sample ADB workflow and troubleshooting.
- `docs/architecture.md`: components, dependencies, threading, event flow and state transitions.
- `docs/build-standards.md`: Kotlin, C99, JNI, dependencies, build flags and naming.
- `docs/database-schema.md`: entities, migration policy, retention, imported versus persistent ownership.
- `docs/org-format.md`: grammar, properties, supported repeater behavior and examples, errors.
- `docs/lua-api.md`: API contracts, module lifecycle, limits, examples and supported events.
- `docs/event-schema.md`: envelope and all event payloads, versioning and deduplication.
- `docs/sync-protocol.md`: root directories, ADB entrypoint and completion status, import/reconciliation rules, export/pull behavior.
- `docs/testing.md`: automated tests, manual Pixel/emulator procedures, commands and results.
- `docs/roadmap.md`: ten implementation stages, completed work, deferred features, assumptions and known limitations.

Include representative `.org` and `.lua` fixtures plus sample event JSONL in a documented `examples/` directory. Use synthetic IDs/data and do not bundle private user data. Include third-party license/provenance notices. Keep the master spec and stage prompts in `docs/` if the developer supplies them there; do not silently rewrite requirements. Documentation must distinguish implemented functionality from planned functionality.

## 13. Acceptance criteria for the full initial release

1. Debug APK builds using the pinned toolchain; installs via ADB on Pixel 8 Android 17 when available; native Lua loads on the intended ABIs; lint and unit tests pass. Report unavailable physical/emulator checks separately.
2. Onboarding selects the shared root and persists access. Startup and a documented debug-only ADB import successfully load example files; release build has no debug import surface. No manual import or periodic scan.
3. Valid Org entries, nesting, local properties, TODO/DONE, explicit opt-in and all supported repeaters parse correctly. Missing/duplicate ID, date-only timestamp, invalid date/property and unsupported syntax have actionable diagnostics. DONE/disabled entries produce no actions, and parents do not confer reminder settings.
4. ADB snapshot replacement removes deleted definitions, cancels obsolete alarms, preserves history/preferences/script storage/outbox, and repeated imports do not duplicate reminders or unscheduled runs. A failed filesystem read preserves last good snapshot. Recurrence reconciliation retains local advances unless a changed desktop schedule overrides them.
5. Reminders queue in priority order; a due enabled reminder has exactly one logical trigger per delivery attempt; acknowledge/snooze/dismiss/timeout state survives recreation. Full-screen/notification and audio behavior are verified on target as permissions permit, and fallback paths are tested. Back handling does not disable system navigation. Overdue reminders appear at the next application startup after reboot; no arbitrary age cutoff. No claim of guaranteed background operation.
6. Task Start/Pause/Resume/Stop/Complete transitions and automatic pause of another task work atomically; tracked elapsed time excludes pauses, survives screen lock and process recreation, and expected duration has no side effects. Completion advances repeating tasks exactly once.
7. Every listed observable event is recorded with unique identity and exported to the appropriate daily UTF-8 JSONL file by default; category toggles, failed export, crash/retry, partial final line, daily rollover and reimport preservation are tested. Repeated desktop copies can be deduplicated.
8. Lua executes scheduled and changed unscheduled scripts; registration survives process restart without replaying run actions. Six initial namespaces work through JNI; wallpaper/audio/reminders honor Android permissions. Invalid code, runaway scripts, bad arguments, missing assets, memory limits and feedback loops do not crash the application; failures are observable. Removed scripts stop receiving events.
9. Every required screen uses real persisted data, and imported task definitions are read-only. No fake implementation of deferred capabilities.
10. Documentation, samples, schema, and tests reflect actual behavior; the stage report includes limitations, decisions, build/test commands, and any remaining manual checks. No unverified claim of Play Store approval, kiosk capability, or background reliability.

## 14. References and scope notes

Consult official documentation and verify behavior against installed SDK/device when implementing platform features:

- Android 17 SDK: https://developer.android.com/about/versions/17/setup-sdk
- SAF: https://developer.android.com/training/data-storage/shared/documents-files
- ADB: https://developer.android.com/tools/adb
- Alarms: https://developer.android.com/develop/background-work/services/alarms
- Full-screen intent restrictions: https://developer.android.com/about/versions/14/behavior-changes-14
- Notification channels: https://developer.android.com/develop/ui/compose/notifications/channels
- Dedicated-device lock task (out of scope): https://developer.android.com/work/dpc/dedicated-devices/lock-task-mode
- Org repeaters: https://orgmode.org/manual/Repeated-tasks.html
- Lua 5.4 reference: https://www.lua.org/manual/5.4/

This is a development specification, not a claim that any code has already been built or tested. Future features are intentionally excluded: desktop sync protocol beyond ADB, in-app Org editing, user-configured time zones/travel behavior, third-party scripts, expanded Lua namespaces, continuous background event monitoring, managed-device kiosk mode, cloud services and Play Store publication.
