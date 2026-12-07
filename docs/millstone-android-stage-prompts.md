# Millstone Android client - Staged Codex implementation prompts

## How to use these prompts

1. Initialize an empty Git repository. Copy `millstone-android-master-prompt.md` and this file into `docs/` in that repository. Keep the filenames unchanged.
2. Send the bootstrap prompt below to Codex once. Review its environment report and plan.
3. Send one stage prompt at a time, in order, after reviewing the preceding stage's results. Each prompt is standalone with the master specification in the repository. Do not send all ten stages as a single implementation request.
4. After each stage, inspect the changes and run any missing device checks. Commit your reviewed changes yourself if desired. If a stage is incomplete, ask Codex to fix that stage before moving on.

## Bootstrap prompt (planning only)

> Read `docs/millstone-android-master-prompt.md` and `docs/millstone-android-stage-prompts.md` completely. The master file is the functional source of truth; stage prompts define the current implementation boundary. Inspect the repository, Git status, JDK, Gradle, Android SDK, NDK, CMake, and ADB availability. Determine whether API 37 and a compatible toolchain are installed and whether a device/emulator is available. Do not install system-wide tools or modify the device without authorization. Propose compatible pinned toolchain and dependency versions, a package layout, and the ten-stage plan. Create or update `AGENTS.md` and `docs/roadmap.md` to preserve the build, stage, and testing instructions. Do not scaffold feature code or claim a build has passed yet. Report assumptions, missing tools, material platform constraints, and questions that genuinely block Stage 1. Stop after planning.

## Stage 01 - Project scaffolding

> Read `docs/millstone-android-master-prompt.md`, `AGENTS.md`, and `docs/roadmap.md`. Implement Stage 01 only: establish a reproducible Android project in the existing repository, using the package, Kotlin/Compose/MVVM conventions, Gradle Kotlin DSL, manual injection, and C99/NDK/JNI/CMake build standards from the master spec. Set up the Gradle wrapper, pinned compatible dependencies, app module, debug/release build configuration, JVM and instrumentation test frameworks, Logcat conventions, and a minimal launcher screen. Add a small native smoke-test function and test bridge; do not implement the Lua runtime yet. Configure intended ABIs and record SDK/NDK versions and page-size compatibility. Add a meaningful unit test and instrumentation smoke test. Create/update the README, build standards, architecture skeleton, testing documentation, and AGENTS instructions. Build, run JVM tests and lint, and run instrumentation only when a device is available. Report exact commands/results and the APK location. Stop before Stage 02.

Acceptance gate:
- `assembleDebug`, `testDebugUnitTest`, and `lintDebug` pass with the selected toolchain, or a concrete environment blocker is documented.
- App launches and JNI smoke call works on a supported device if available; otherwise the manual verification is explicitly pending.
- No functional feature code beyond scaffolding and smoke tests; no secrets or machine-specific paths committed.

## Stage 02 - SQLite persistence and domain foundations

> Read the master spec and existing project instructions. Implement Stage 02 only. Define domain models, repository interfaces, typed settings, testable clocks, and Room entities/DAOs for imported definitions, source/script metadata, occurrence/recurrence state, reminder instances, sessions/intervals, event ledger, export state, import diagnostics, script storage and invocation/subscription descriptors. Keep replaceable imported data separate from persistent local state; protect history from cascades and use durable IDs, constraints, and indexes. Implement database creation, migration discipline, schema export, and atomic repository operations needed by later stages. Establish the durable event-writing contract without implementing full dispatch/export. Document table ownership and relationships. Add JUnit tests and Room instrumentation tests covering CRUD, transaction rollback, uniqueness, persisted preferences, and replacement without loss of history. Update documentation and run stage checks. Stop before Stage 03.

Acceptance gate:
- The schema and domain contracts support every master-spec feature without destructive whole-database replacement.
- Duplicate IDs/state violations are rejected; a transaction rollback preserves existing data.
- Historical records remain valid when imported definitions are replaced or removed.

## Stage 03 - Org parser and recurrence rules

> Read the master spec, particularly section 5. Implement Stage 03 only: a pure Kotlin UTF-8 Org parser and recurrence calculator, with no dependency on Android storage or Room. Support nested headings, TODO/DONE, explicit scheduled local date/time, entry-local property drawers, plain text descriptions, every named property and default, unknown property retention, and the three Org repeater types with h/d/w/m/y units. Provide structured diagnostics with file/line, strict actionable entry ID validation, duplicate ID detection across the snapshot, and no inheritance. Distinguish unscheduled scripts from malformed scheduled entries. Verify recurrence behavior against the Org manual (and Emacs if available). Add comprehensive JUnit fixtures/tests for valid files, invalid dates and durations, duplicate IDs, nested headings, source/example blocks, opt-in reminders, DONE/disabled entries, calendar/month-end behavior and late completion. Document the grammar and supported syntax, including decisions. Run stage checks. Stop before Stage 04.

Acceptance gate:
- Parsing can be tested without Android and produces deterministic results and diagnostics.
- Date-only timestamps create no actions; parent properties are not inherited; only explicitly enabled reminders qualify.
- Recurrence tests cover each type/unit, early/late completion, leap year and month boundaries. Verify at least one interval for `++` even when completion precedes the current occurrence.

## Stage 04 - File synchronization and import reconciliation

> Read the master spec, particularly sections 4-6. Implement Stage 04 only: first-run SAF directory selection/persisted access, shared tree adapters, deterministic inbox reading, import coordination on cold startup and explicit debug ADB request, and atomic replacement of imported definitions. Implement diagnostics, duplicate conflicts, recurrence/occurrence reconciliation contracts, desired-schedule change records, and preservation of local history, preferences, script storage and outbox. Serialize/coalesce imports. Provide a secure debug-only ADB entrypoint with machine-readable completion/failure status; verify it is unavailable in the release manifest. Add a minimal real Synchronization UI, settings for selecting the root, and example Org files. No manual import button, periodic scanner, file watcher, or desktop transfer implementation. Use tests for fake storage and Room plus device SAF/ADB tests when available. Document exact commands, storage grant behavior, status correlation, and import failure policies. Run stage checks. Stop before Stage 05.

Acceptance gate:
- Startup and ADB import use the same snapshot semantics; a repeated unchanged import does not reset local occurrence state.
- Missing/deleted tasks are removed from desired scheduling; an unreadable file/root preserves the last good snapshot; empty accessible inbox intentionally clears definitions.
- Debug trigger is protected and has no release surface; delivery of the trigger is distinguishable from successful import completion.

## Stage 05 - Scheduled reminders and presentation

> Read the master spec, particularly sections 5-7. Implement Stage 05 only: persistent reminder occurrence/delivery state, priority queue, desired-alarm reconciliation, one-shot AlarmManager integration, exact-alarm permission and inexact fallback, notification channels/permission checks, full-screen intent support and a minimal Compose reminder screen. Implement acknowledge/snooze/dismiss/timeout and sound/vibration lifecycle with the stated semantics. Keep the screen awake only during the reminder, respect system navigation and DND permissions, and restore pending/overdue reminders on startup without requiring a permanent service or reboot receiver. Integrate basic dashboard/agenda display of reminders. Provide the scheduling interface for scheduled scripts, without executing Lua yet. Record reminder events durably using the prior event repository. The task-start action should be wired in Stage 06; do not claim a nonfunctional control works. Add fake alarm/clock tests, queue/state/idempotency/timeout tests, and Android permission and presentation tests if a device is available. Document known OS restrictions and manual checks. Run stage checks. Stop before Stage 06.

Acceptance gate:
- One logical trigger per distinct delivery attempt, stable alarm identity, obsolete alarm cancellation, priority ordering, persisted snooze and timeout, and immediate startup delivery of unresolved overdue reminders.
- Full-screen denial and exact-alarm denial degrade visibly rather than crashing or silently losing data; system Home and emergency access remain available.
- Actual lock-screen, unlocked, sound, and vibration behavior verified on Pixel/emulator when possible; otherwise explicitly pending.

## Stage 06 - Task execution and time tracking

> Read the master spec, particularly section 8. Implement Stage 06 only: persisted Start/Pause/Resume/Stop/Complete state machine, single running task invariant, automatic pause when switching, session intervals and elapsed-time calculation, restart/clock-discontinuity recovery, and recurring-task advancement on completion. Integrate reminder Start/acknowledgment with time tracking; add real Active task, Agenda and History functionality. Keep definitions read-only and expected duration informational. Ensure every state transition and event is atomic and recurrence changes update desired alarms; keep historical snapshots for removed definitions. Test multiple sessions, paused/resumed elapsed durations, auto-pause, duplicate actions, recurrence and reimport, removal while active, process recreation, and clock discontinuities. Document state machine and time policy. Run stage checks. Stop before Stage 07.

Acceptance gate:
- Two tasks cannot be running at once; switching automatically pauses the previous task and records it.
- Paused time is excluded; time survives app closure; Stop is not Complete; Complete advances a recurrence exactly once.
- No automatic action occurs at expected-duration expiration. No Org file is edited.

## Stage 07 - Event dispatch and daily outbox

> Read the master spec, particularly section 9. Implement Stage 07 only: typed event envelope/payloads, durable state/event transaction integration, post-commit event dispatcher, per-install device UUID, export category settings, and serialized daily JSONL export through SAF. Wire existing app/task/reminder/import events; define payloads for later script and device events without fabricating them. Implement retry/checkpoint/recovery semantics and local capture-date naming. Preserve all outbox logs across imports, tolerate partial writes and duplicate deliveries, never claim exactly-once cross-filesystem behavior, and expose export status. Add tests for UTF-8, chronological ordering, same-event retries, partial trailing lines, day rollover, disabled category, unavailable storage and recovery, current-day repeated pulls, and local-history preservation. Document JSON schema, desktop deduplication and `adb pull` workflow. Run stage checks. Stop before Stage 08.

Acceptance gate:
- Every implemented event type is recorded with UUID, timestamp and valid payload, and exported by default to the correct `YYYY-MM-DD.jsonl` file.
- Durable event state survives import and retry; no committed event is silently lost due to export failure.
- Export settings affect files, not the local audit ledger. No permanent background exporter is introduced.

## Stage 08 - Embedded Lua engine and automation lifecycle

> Read the master spec, particularly section 10. Implement Stage 08 only: pinned Lua 5.4 sources and license, C99 interpreter/JNI bridge, thread-confined script states, custom memory allocator, instruction/deadline limits, protected calls, restricted libraries, and safe cleanup. Implement the `register`/`run` module contract, durable invocation and subscription descriptors, fingerprint/idempotency policy, post-commit event dispatch and bounded feedback, script enablement, script logs/storage, and the `millstone.event`, `millstone.reminder`, `millstone.storage`, and `millstone.log` APIs. Integrate scheduled and unscheduled invocations, startup callback reconstruction, and the Automation screen. Define typed interfaces for device/audio functions to be implemented in Stage 09; use test doubles, and do not expose unsupported production functions as successes. Add sample scripts and tests for the JNI boundary, actual Lua execution, persistent storage, reminder creation, subscriptions, changed/unchanged imports, restart restoration, removal, malformed scripts, timeout, memory limit, Unicode, recursion and failure handling. Document actual native versions, license, API and limitations. Run stage checks. Stop before Stage 09.

Acceptance gate:
- Lua runs through the actual native library (not a Kotlin imitation); native execution checks on a device are clearly distinguished from JVM tests.
- An unchanged unscheduled script is not rerun on import; scheduled execution has an occurrence ledger; callbacks reconstruct without replaying one-time effects.
- Failure is observable, isolated, and cannot hang the UI or cause unbounded callback recursion. All unfinished platform APIs are accurately reported.

## Stage 09 - Device automation and remaining Lua API

> Read the master spec, particularly sections 7, 9 and 10. Implement Stage 09 only: Android-supported DND change, charging/plug change, screen unlock/user-present, and network-change adapters. Register/unregister according to lifecycle, record observed transitions, and dispatch supported Lua events. Implement real `millstone.device.set_wallpaper` for home-screen wallpaper and `millstone.audio.play` with validated shared assets and Android permission/audio policy handling. Complete all six initial Lua namespaces, permission status displays, and event export integration. Do not request unrelated sensitive permissions or create a permanent service. Test with fake adapters and instrument the actual Android behavior where a device is available; include failures, missing assets, duplicate events, and process shutdown. Document what is observable only while the process runs and the actual limits of Android 17 background audio. Run stage checks. Stop before Stage 10.

Acceptance gate:
- All required initial Lua namespaces and supported event subscriptions have real implementations or a documented platform-denied result, never fake success.
- Observed device changes appear in the durable event log; permission failures do not crash the app. No false event history is generated while inactive.
- Wallpaper changes affect the home screen only, and sound plays when Android permits.

## Stage 10 - Integration, hardening, and release candidate

> Read the full master spec, existing implementation, all documentation, and prior stage reports. Implement Stage 10 only: audit each full-release acceptance criterion, close defects in the specified scope, finish all required real Compose screens and settings, test complete flows, harden concurrency and permission/error handling, verify debug-only ADB protection and release manifest, verify Room migration policy and event/outbox recovery, and verify native packaging/ABI/page-size compatibility. Run the complete build, JVM tests, lint, and available instrumentation tests. If a Pixel 8 or compatible emulator is connected and authorized, perform the documented ADB install and end-to-end smoke tests. Do not factory reset, enroll device owner, disable system protections, upload scripts, or publish to Play Store. Provide a manual test checklist for unavailable device checks. Update all required documents and examples to match the implementation. Produce a final acceptance matrix with pass/fail/not-run status, commands, artifact path, known limitations, remaining issues and recommended fixes. Do not claim completion for tests you could not run. Stop after delivering the release candidate report.

Acceptance gate:
- All master-spec acceptance criteria have explicit evidence or a documented outstanding blocker.
- Release build contains no unprotected development import surface. No deferred feature is represented as implemented.
- The developer has exact install/setup/import/pull instructions and a real debug APK, if the toolchain allowed building it.

## Follow-up prompt for a failed stage

> Stay within the current implementation stage. Review the previous stage report and the actual failing build/test outputs. Identify the root cause, make the smallest appropriate fix consistent with the master spec, and add or update a regression test. Run the failed checks again and the normal stage checks. Report the actual results and remaining blockers. Do not advance to the next stage until I explicitly request it.
