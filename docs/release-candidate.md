# Millstone Android release candidate

Stage 10 was verified on December 8, 2026 with the pinned Linux toolchain and an authorized Pixel 8 running Android 17, API 37, on `arm64-v8a` with 4,096-byte pages. The release candidate uses Room schema 4. The pinned dependencies and minimum SDK 34 remain the build baseline. [Build standards](build-standards.md) · [Master acceptance criteria](millstone-android-master-prompt.md#13-acceptance-criteria-for-the-full-initial-release)

## Artifacts and commands

| Variant | Artifact | Signing |
| --- | --- | --- |
| Debug | `app/build/outputs/apk/debug/app-debug.apk` | Debug signature verified with `apksigner verify --verbose`. |
| Release | `app/build/outputs/apk/release/app-release-unsigned.apk` | Unsigned, with a non-debuggable manifest. |

The build used JBR 25.0.4.1, SDK Platform 37.0, Build Tools 36.0.0, Gradle 9.4.1 and NDK 30.0.16248370. The offline command uses the populated local cache from Stage 01. Use an available Gradle cache or allow dependency resolution on a new build host.

The full command exited successfully. All 50 JVM tests and all 44 Pixel instrumentation tests passed. Debug lint reported zero errors and 12 dependency-version warnings. [JVM results](../app/build/test-results/testDebugUnitTest/) · [Pixel test report](../app/build/reports/androidTests/connected/debug/index.html) · [Lint report](../app/build/reports/lint-results-debug.html)

```sh
JAVA_HOME=/opt/android-studio/jbr ANDROID_HOME=/opt/android \
  GRADLE_USER_HOME=/tmp/millstone-stage01.NgVwF6/gradle \
  ./gradlew --offline --no-daemon --max-workers=1 --console=plain \
  assembleDebug testDebugUnitTest lintDebug assembleRelease connectedDebugAndroidTest

adb devices -l
adb shell getprop ro.build.version.sdk
adb shell getprop ro.product.cpu.abi
adb shell getconf PAGE_SIZE
adb install app/build/outputs/apk/debug/app-debug.apk
adb shell am start -W -n com.minimumviablegrind.millstone/.ui.MainActivity
```

For an end-to-end check, follow the [sample setup, explicit import and daily log pull](sync-protocol.md). Use a dedicated shared folder and a test installation. For the elapsed-time check, start a task from an overdue reminder, force-stop and relaunch Millstone, open **Active task**, then pause, resume and complete the session. For an import failure check, add a synthetic Org file containing invalid UTF-8, send a fresh request ID, and inspect both Synchronization and Agenda. Remove the invalid file before importing again.

## Hardening decisions

- Cancelled imports settle with `interrupted` when the run is still active. Cancelling folder preparation releases the unused grant. Import staging and the import request lock remain bounded, subject to storage provider responsiveness.
- Each import records its source tree URI privately. Automation reads the committed run and snapshot together and validates the selected tree at script claims and host service calls. An upgraded installation needs a fresh successful import to establish the source for automation. An import failure retains the last good snapshot.
- First-run folder selection is available on Synchronization. Settings opens existing script controls. History filters ledger events by category before pagination. Both reminder surfaces redact the title and details on a visible swipe or secure keyguard.

## Acceptance matrix

| # | Master criterion | Status and evidence |
| --- | --- | --- |
| 1 | Pinned build, Pixel install, JNI, lint and tests | **Pass** for the Pixel 8 `arm64-v8a` target and host packaging checks for both ABIs. **Not run** for native execution on `x86_64` or a 16 KiB device. |
| 2 | Persisted SAF onboarding, startup and debug-only ADB import | **Pass** for system folder selection, grant reuse after process restart, sample import and explicit shell requests. An unprivileged sender was denied. Production UI exposes folder selection and status. Startup and folder setup drive automatic import. The release manifest and DEX exclude the Millstone receiver and import action. |
| 3 | Org validation, actionable diagnostics and recurrence parsing | **Pass** for the JVM parser and recurrence fixtures covering nesting, local properties, explicit opt-in, TODO/DONE, disabled entries, invalid and duplicate inputs and all repeater modes/units. Pixel exercised the sample Org files and a fatal UTF-8 diagnostic. |
| 4 | Snapshot replacement, cancellation and local state retention | **Pass** for Room and Pixel checks of unchanged reimport, duplicate IDs, removed definitions, alarm cancellation records, last-good retention, schedule changes and cursor reconciliation. Room checks retain local sessions, preferences and script storage. The physical smoke checks existing outbox bytes. |
| 5 | Durable reminder delivery, queue, actions and fallback | **Pass** for priority, delivery attempts, recreation, actions, timeouts and stale alarm rejection with fake and real Android adapters. Stage 05 on the Pixel observed screen-off exact delivery, redacted full-screen presentation, notification-denied queuing, fallback notification posting and foreground audio/vibration traces. **Not run** for the physical reboot path, swipe-only keyguard presentation, manual notification tap, custom sound and DND override. [Stage 05 results](testing.md#stage-05-results) |
| 6 | Atomic sessions, elapsed time and one-time completion | **Pass** for concurrent transitions, pauses, elapsed-time and expected-duration rules, recurrence and process recreation. The Pixel smoke starts directly from a reminder and resumes the same persisted session after force-stop. **Not run** for a physical screen-lock elapsed-time check and reboot during a running session. Clock discontinuity and reboot fallback have automated coverage. |
| 7 | Event ledger, default outbox, retry and deduplication | **Pass** for the versioned event envelope, unique IDs, capture-time category switches, date rollover, retry, torn-line repair and retention on replacement. Android descriptor tests and a real shared-folder pull cover UTF-8 and stable event IDs. Live DND and unlock delivery remain **Not run**. |
| 8 | Lua execution, six namespaces, limits and permissions | **Pass** for Pixel JNI execution of scheduled and unscheduled tasks, restart, unchanged and removed scripts, malformed code, validation, heap/time limits, failures and feedback bounds. Tests exercise all six namespaces. Stage 09 observed foreground SAF audio and missing-asset handling. **Not run** for actual home-wallpaper replacement and live DND or unlock callbacks. [Stage 08 results](testing.md#stage-08-results) · [Stage 09 results](testing.md#stage-09-results) |
| 9 | Persisted Compose screens and read-only imported definitions | **Pass** for the seven launcher pages and reminder surface. The audit traced their state to Room, native readiness, SAF and platform permission sources. Pixel tests exercise task and reminder actions. The device smoke exercises the folder picker, History filter and script settings navigation. |
| 10 | Documentation, examples, schemas and verification report | **Pass** for build/install instructions, synthetic examples, source and license notices, exported schemas 1–4, test reports and explicit remaining checks. |

## Pixel end-to-end smoke

The install used an empty test app and an isolated `/sdcard/MillstoneStage10Probe` folder. The Android Files picker supplied the grant. The initial import produced an overdue task reminder and ran scheduled and unscheduled Lua through JNI. Starting from the reminder acknowledged it and created one session. After `adb shell am force-stop com.minimumviablegrind.millstone` and relaunch, the task was running and displayed 15 seconds of elapsed time. Pause, Resume and Complete updated the same session. Agenda displayed the next local daily occurrence. History filtered the event list by category.

The explicit shell broadcast completed and a repeated UUID returned `duplicate_request`. A separately installed instrumentation probe ran under its own UID, confirmed it lacked `DUMP`, saw the exported component and sent the same explicit broadcast. The request produced neither an import result nor a ledger start. The shell then succeeded with that UUID and created exactly one run. Unchanged reimports and the process restart preserved the original Lua execution claims.

An invalid UTF-8 file returned `invalid_utf8` while Agenda and prior daily bytes retained the last successful state. A replacement removed obsolete definitions, the upcoming reminders and the scripted asset while keeping finished history. The next export repaired an injected torn tail and preserved all complete preceding bytes. Importing the three checked-in sample files ran the example Lua module. Two `adb pull` copies of the daily file were valid UTF-8 JSONL and deduplicated to 39 event IDs. The two temporary installations and the synthetic device folder were removed.

## Manifest and packaging

For both APKs, `aapt2 dump badging` reported minimum 34, target 37 and only the seven application-requested platform permissions declared in the main manifest, plus AndroidX's signature-scoped dynamic receiver permission. MainActivity is the public launcher. AndroidX ProfileInstaller is present in both variants and its exported receiver requires `DUMP`. The debug APK additionally exports the Millstone receiver with `DUMP`. ReminderActivity, the alarm receiver, the startup provider and the Room service are private. The release lacks `USE_EXACT_ALARM`, broad storage access and internet access.

```sh
tools="$ANDROID_HOME/build-tools/36.0.0"
debug=app/build/outputs/apk/debug/app-debug.apk
release=app/build/outputs/apk/release/app-release-unsigned.apk
"$tools/apksigner" verify --verbose "$debug"
"$tools/aapt2" dump xmltree "$debug" --file AndroidManifest.xml
"$tools/aapt2" dump xmltree "$release" --file AndroidManifest.xml
for apk in "$debug" "$release"; do
    "$tools/zipalign" -c -P 16 4 "$apk"
    unzip -Z1 "$apk" | awk '/^lib\/.*\.so$|^assets\/licenses\/lua/'
done
```

All six libraries per APK were stored uncompressed. The two Millstone libraries and the AndroidX graphics library for each ABI passed the ELF machine-type and load-segment checks. Every `LOAD` segment had alignment of at least `0x4000` and matching virtual-address and file-offset residues modulo `0x4000`. Both APKs include the Lua 5.4.9 license. DEX string checks found `ImportReceiver`, the explicit action and `IMPORT_RESULT` only in the debug APK. [Full native verification commands](testing.md#native-packaging) · [Third-party notices](../THIRD_PARTY_NOTICES.md)

## Remaining release checks

| Check | Status and procedure |
| --- | --- |
| `x86_64` runtime and 16 KiB runtime | **Not run**. The only configured AVD, `Medium_Phone_API_35`, failed headless startup because its SDK system image is missing. Hardware acceleration also reported an absent `/dev/kvm`. Run the launcher and JNI instrumentation on an `x86_64` AVD with an installed system image and on an available 16 KiB Android configuration. Confirm `getconf PAGE_SIZE` before testing. Pixel 8 can expose the Android developer option to boot in 16 KiB mode, which requires a reboot. [Android page-size testing](https://developer.android.com/guide/practices/page-sizes#enable-16-kb-mode-on-a-device-using-developer-options) |
| Physical reboot and lock | **Not run**. On a disposable target, start a task and schedule a reminder to become overdue. Check elapsed time after locking and unlocking. Reboot with the task running and open Millstone after the due time. Confirm elapsed time includes the estimated interval and exactly one pending reminder attempt appears. |
| Notification tap and lock-screen redaction | **Not run** for the Stage 10 manual paths. With notifications granted and full-screen access denied, tap the fallback notification and verify its persisted reminder attempt. With full-screen access granted, repeat on swipe-only and credential locks. Confirm private details appear only after the keyguard clears. Check Home and Back. |
| Custom sound, DND, unlock and wallpaper | **Not run** for real custom alarm audio, DND override, live DND and unlock signals, and home-wallpaper application. On a disposable profile, exercise the documented reminder and device checks. Verify home wallpaper changes and lock wallpaper is preserved. [Reminder checklist](reminders.md#verification-checklist) · [Device automation checklist](device-automation.md#verification-on-a-disposable-device-or-profile) |

Daily export requires a SAF provider that supports seek, truncate and sync. Copy live files without modifying them, and deduplicate by `event_id`. Android controls alarm precision, background notifications, media focus, DND and delivery of process-lifetime device signals. The app restores overdue state when it is opened. Stage 09's background power probe did not receive the expected transition during its test window. Play distribution and release signing are outside this release candidate.
