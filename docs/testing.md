# Android test instructions

## Local checks

```sh
./gradlew assembleDebug testDebugUnitTest lintDebug
```

The JVM tests exercise launcher state while a fake smoke check is pending and after it succeeds or fails. Results are under `app/build/test-results/testDebugUnitTest/`. The HTML lint report is `app/build/reports/lint-results-debug.html`.

## Device checks

```sh
adb devices -l
adb shell getprop ro.build.version.sdk
adb shell getconf PAGE_SIZE
./gradlew connectedDebugAndroidTest
```

Run on an authorized device. `LauncherSmokeTest` launches the real activity and requires the Compose status to report success from the app's packaged native library. This covers the device ABI. A Pixel 8 on API 37 is the primary target. Repeat on an x86_64 emulator and a 16 KiB Android configuration when available. For a launcher and Logcat check without the test runner, use the [README commands](../README.md#build-and-run).

## Native packaging

Set `ANDROID_HOME` to the SDK. Use the pinned SDK and NDK tools to verify the debug and release APKs on Linux x86_64.

```sh
readelf="$ANDROID_HOME/ndk/30.0.16248370/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-readelf"
scratch=$(mktemp -d)
for apk in app/build/outputs/apk/debug/app-debug.apk app/build/outputs/apk/release/app-release-unsigned.apk; do
    "$ANDROID_HOME/build-tools/36.0.0/zipalign" -c -P 16 -v 4 "$apk"
    unzip -Z1 "$apk" | awk '/^lib\/.*\.so$/' | while IFS= read -r library; do
        unzip -p "$apk" "$library" > "$scratch/probe.so"
        "$readelf" -h -lW "$scratch/probe.so"
    done
done
```

Confirm `libmillstone_smoke.so` and `libmillstone_lua.so` appear for both ABIs and every packaged library's `LOAD` segment has alignment of at least `0x4000`. Each segment's virtual address and file offset should agree modulo `0x4000`. ZIP and ELF alignment checks establish packaging compatibility. Runtime coverage requires the device checks above.

## Stage 01 results

Verified on 2026-12-07 with JBR 25.0.4.1, SDK Platform 37.0 and Build Tools 36.0.0. Gradle used an isolated user home and the versions pinned in [build standards](build-standards.md).

| Command or check | Observed result |
| --- | --- |
| `./gradlew --no-daemon --console=plain assembleDebug testDebugUnitTest lintDebug assembleRelease connectedDebugAndroidTest` | Exit 0. Two JVM tests passed. Lint reported zero errors and eight available-version warnings for the pinned baseline. One Compose/JNI instrumentation test passed on the physical Pixel 8 (API 37, arm64-v8a, 4096-byte pages). |
| `apksigner verify app/build/outputs/apk/debug/app-debug.apk` | Exit 0. Debug APK signature verified. |
| `zipalign -c -P 16 -v 4 <apk>` and NDK `llvm-readelf --program-headers` | Passed on the debug and release artifacts. Both ABIs are packaged uncompressed with 16 KiB ZIP alignment and all ELF `LOAD` segments aligned to `0x4000`. |

The initial instrumentation run failed during Espresso initialization with `NoSuchMethodException: InputManager.getInstance`. The explicit Espresso Core 3.7.0 pin resolved the failure and the same test passed. Reports are under `app/build/reports/androidTests/connected/debug/` and `app/build/reports/lint-results-debug.html`.

The artifacts are `app/build/outputs/apk/debug/app-debug.apk` and `app/build/outputs/apk/release/app-release-unsigned.apk`. Runtime checks on x86_64 and a 16 KiB Android configuration remain pending.

## Stage 02 results

Verified on 2026-12-07 with the pinned tools and the physical Pixel 8 on Android 17, API 37, with 4 KiB pages.

| Command or check | Observed result |
| --- | --- |
| `./gradlew --no-daemon --console=plain assembleDebug testDebugUnitTest lintDebug assembleRelease connectedDebugAndroidTest` | Exit 0. Debug and unsigned release APKs built. Six JVM tests and eight Pixel instrumentation tests passed. Lint had zero errors and twelve available-version warnings for pinned tools and libraries. |
| Room instrumentation | Covered snapshot round-trip and replacement, preserved history and settings, duplicate import and event rollback, one running session under concurrent writes, invocation deduplication, file-backed settings reopen and opening the exported v1 schema. The launcher/JNI smoke test also passed. |
| `apksigner verify app/build/outputs/apk/debug/app-debug.apk` and `zipalign -c -P 16 -v 4 app/build/outputs/apk/debug/app-debug.apk` | Debug signature and 16 KiB ZIP alignment passed for both packaged native libraries. |

The first device run after the tests compiled passed seven tests and failed the exported-schema test with a serialization `AbstractMethodError`. Aligning the app's serialization core with Room's schema reader at 1.8.1 resolved the failure. No prior database version exists for an upgrade-path test. See the [migration policy](database-schema.md#ownership-and-versioning).

The artifacts and report paths are the same as in Stage 01. The test APK includes the version 1 schema asset. Runtime checks on x86_64 and a 16 KiB device remain pending.

## Stage 03 results

Verified on 2026-12-07 with the pinned toolchain.

| Command or check | Observed result |
| --- | --- |
| `./gradlew --offline --no-daemon --console=plain assembleDebug testDebugUnitTest lintDebug assembleDebugAndroidTest` | Exit 0. All 24 JVM tests passed, including 18 Org and recurrence tests. Lint reported zero errors and twelve newer-version warnings. The debug and instrumentation APKs built. |
| `TZ=UTC emacs -Q --batch --eval …` | Emacs 30.1 with Org 9.7.11 reproduced all eight Emacs outputs in the [reference fixture](../app/src/test/resources/org/repeater-reference.tsv), using fixed completion dates and times with `org-todo "DONE"`. Millstone's intentional calendar differences are documented in [Org format](org-format.md#recurrence-and-local-time). |
| `apksigner verify app/build/outputs/apk/debug/app-debug.apk` and `zipalign -c -P 16 -v 4 app/build/outputs/apk/debug/app-debug.apk` | Debug signature and both ABI ZIP alignment checks passed. |
| `./gradlew --offline --no-daemon --console=plain connectedDebugAndroidTest` | Exit 0 on the USB Pixel 8 after ADB access was restored. All eight tests passed on Android 17 (API 37, arm64-v8a, 4 KiB pages), including seven Room tests and the launcher/JNI smoke test. The [HTML report](../app/build/reports/androidTests/connected/debug/index.html) is generated locally. |

The debug APK is `app/build/outputs/apk/debug/app-debug.apk`. The instrumentation APK is `app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk`.

## Stage 04 results

Verified on 2026-12-07 with the pinned toolchain and a physical Pixel 8 running Android 17, API 37, with 4 KiB pages.

| Command or check | Observed result |
| --- | --- |
| `./gradlew --offline --no-daemon --console=plain assembleDebug testDebugUnitTest lintDebug assembleRelease connectedDebugAndroidTest` | Exit 0. Debug and unsigned release built. 29 JVM tests and 14 device tests passed. Lint reported zero errors and twelve newer-version warnings. |
| System SAF picker and `adb shell am start -W -n com.minimumviablegrind.millstone/.ui.MainActivity` | Selected a temporary local root. The app created required folders and imported one Org file with three headings. A later cold launcher start reused the persisted grant and imported the same data. |
| `adb shell am broadcast` and `adb logcat -d -v raw -s MillstoneImport:I` | Verified completion for a matching caller UUID, including a request after force-stop. Missing setup and invalid UTF-8 produced correlated failures. An accessible empty inbox imported zero headings and preserved a test outbox file byte-for-byte. |
| `adb shell dumpsys package com.android.shell` and separate app sender | The Pixel shell held `android.permission.DUMP`. A temporary, separately installed app with a visible target receiver, its own UID and no DUMP grant sent the explicit broadcast and received no matching import result. Both temporary app installs and the test files were cleaned up. |
| `aapt2 dump xmltree <apk> --file AndroidManifest.xml` and `dexdump -l plain <release-apk>` | Debug manifest declares the receiver with DUMP protection. Release manifest and DEX exclude the import receiver. The signed debug APK passed `apksigner verify` and the 16 KiB ZIP alignment check for both ABIs. |

The [synchronization guide](sync-protocol.md) lists the first-run and ADB commands. The debug APK is `app/build/outputs/apk/debug/app-debug.apk`.

## Stage 05 results

Verified on December 7–8, 2026 with a physical Pixel 8 running Android 17, API 37, with 4 KiB pages.

| Command or check | Observed result |
| --- | --- |
| `./gradlew --offline --no-daemon --console=plain assembleDebug testDebugUnitTest lintDebug assembleRelease connectedDebugAndroidTest` | Exit 0. Debug and unsigned release built. All 36 JVM tests and 17 Pixel tests passed. Lint reported zero errors and twelve dependency-version warnings. |
| Fake clock and alarm tests | Verified queue priority, stable delivery identity, duplicate and stale rejection, inexact fallback, startup reconciliation, timeout and action semantics, and the scheduled-script consumer contract. |
| Pixel instrumentation | Exercised immutable one-shot alarm creation and cancellation, actual permission queries, and the foreground Compose surface. Back left a required reminder pending, acknowledgment committed one event, and the screen-awake flag cleared after resolution. |
| Pixel test fixture via the [debug ADB import](sync-protocol.md#adb-import) | A screen-off exact alarm listed by `adb shell dumpsys alarm` fired at the scheduled minute and opened the redacted full-screen surface. With notifications denied, an overdue reminder stayed queued with no deadline. Granting notifications with full-screen access denied posted a standard notification and started the configured timeout. |
| `adb logcat -d -s MillstoneAlert:I` and `adb shell dumpsys vibrator_manager` | The unlocked foreground fixture logged media playback starting, and the vibrator service recorded a completed alarm pulse. |
| APK checks | The debug signature and 16 KiB ZIP alignment passed. Release inspection confirmed the debug import receiver and `USE_EXACT_ALARM` permission were absent. |

The fallback notification appeared on the device. A manual shade tap remains to be checked because UI automation could not obtain an idle notification shade. The playback and vibration checks use platform traces. Custom sound quality, DND override behavior and presentation on other devices remain manual checks. See the [reminder checklist](reminders.md#verification-checklist).

## Stage 06 results

Verified on December 8, 2026 with a physical Pixel 8 running Android 17, API 37, with 4 KiB pages.

```sh
./gradlew --offline --no-daemon --max-workers=1 --console=plain \
  assembleDebug testDebugUnitTest lintDebug assembleRelease connectedDebugAndroidTest
```

| Check | Observed result |
| --- | --- |
| Build and lint | Debug and unsigned release APKs built. Lint reported zero errors and twelve dependency-version warnings. The single-worker run cleared an internal lint failure in the first parallel run. |
| JVM tests | All 39 passed. Clock tests covered same-boot wall-clock jumps, changed and unknown boot counts, backward readings and exclusion of paused time. |
| Room on Pixel | Concurrent starts maintained one running session. Duplicate actions, paused and restarted sessions, archived sessions, stale reminder attempts, recurrence completion, reimport and alarm generations were exercised. File-backed Room reopen preserved the running interval and a simulated reboot produced a durable estimate. |
| Compose on Pixel | Starting from a reminder acknowledged it and opened Active task. Activity recreation restored the session. Pause, Resume and Complete updated the persisted state, Agenda status and History. All 25 Pixel tests passed. |

The APKs are `app/build/outputs/apk/debug/app-debug.apk` and `app/build/outputs/apk/release/app-release-unsigned.apk`. The debug signature and 16 KiB ZIP alignment checks passed. Release manifest inspection confirmed the debug import receiver and `USE_EXACT_ALARM` permission were absent. Room's schema export remains version 1.

Reboot recovery used a changed boot-count reading and a reopened database. A physical reboot and force-stop/relaunch while a task is running remain manual checks. See the [time policy](task-tracking.md#time).

## Stage 07 results

Verified on December 8, 2026 with a physical Pixel 8 running Android 17, API 37, with 4 KiB pages.

```sh
./gradlew --offline --no-daemon --max-workers=1 --console=plain \
  assembleDebug testDebugUnitTest lintDebug assembleRelease connectedDebugAndroidTest
```

| Check | Observed result |
| --- | --- |
| Build and lint | Debug and unsigned release APKs built. Lint reported zero errors and twelve dependency-version warnings. |
| JVM | All 43 tests passed. Outbox tests covered UTF-8 and escaping, Pacific midnight rollover, ledger order after a wall-clock jump, repeated pulls, long torn tails, write-before-checkpoint retry, missing and revoked storage, and archived dates. |
| Room and Android descriptor | All 28 Pixel tests passed. Tests verified the version 1 to version 2 migration, retention of local history and checkpoints, capture-time category settings, coalesced post-commit dispatch, process startup events, and seek/truncate/sync on a real Android file descriptor. |
| Local SAF and ADB | A temporary debug installation selected a synthetic shared root through the system picker. Three `adb pull` copies of the same daily file verified startup backlog export, preservation of all complete lines after an injected torn tail, UUID stability, and the UTF-8 task title after Start in Agenda. The temporary app and device files were removed. |

The debug APK is `app/build/outputs/apk/debug/app-debug.apk`. The unsigned release APK is `app/build/outputs/apk/release/app-release-unsigned.apk`. The debug signature and 16 KiB ZIP alignment passed. Release manifest inspection confirmed exclusion of the debug import receiver and the restricted exact-alarm permission.

Provider testing used the local Android Files provider. The revocation and recovery test used a fake grant to simulate an unavailable provider. See [provider requirements and desktop deduplication](sync-protocol.md#outbox-pull).

## Stage 08 results

Verified on December 8, 2026 with a physical Pixel 8 running Android 17, API 37, with 4 KiB pages.

```sh
./gradlew --offline --no-daemon --max-workers=1 --console=plain \
  assembleDebug testDebugUnitTest lintDebug assembleRelease connectedDebugAndroidTest
```

| Check | Observed result |
| --- | --- |
| Build and lint | Debug and unsigned release APKs built. Lint reported zero errors and twelve dependency-version warnings. |
| JVM | All 45 passed. New JVM tests verify bounded data encoding, malformed inputs and standard UTF-8 with supplementary characters and embedded NUL. |
| Native Android tests | All 36 Pixel tests passed. Eight new tests exercised real JNI execution, state isolation, Unicode, text-only loading, restricted APIs, wall-clock and instruction limits, heap limits, service timeouts, persistent Room storage and reminders, unchanged and changed imports, removal, interrupted claims, callback reconstruction and bounded reminder feedback. |
| SAF integration on Pixel | Imported one overdue and one unscheduled script task through the system picker. The outbox recorded both native runs and an `app.started` callback. Force-stop and relaunch restored the callback and preserved both task claims. The Automation tab displayed the imported script. The test installation and synthetic folder were removed. |

Both APKs package the Lua license alongside `libmillstone_lua.so` for `arm64-v8a` and `x86_64`. The debug APK signature, APK ZIP alignment and ELF load-segment alignment passed. The release manifest excludes the debug import receiver and the restricted exact-alarm permission. The exported Room version 3 schema and upgrade tests are in the repository.

Native execution was verified on the Pixel's arm64 runtime. x86_64 and 16 KiB runtime coverage remains pending. Future exact alarm delivery remains subject to the previously documented Android reminder limitations. See the [Lua lifecycle](lua-api.md#lifecycle).

## Stage 09 results

Verified on December 8, 2026 with a physical Pixel 8 running Android 17, API 37, with 4 KiB pages.

```sh
./gradlew --offline --no-daemon --max-workers=1 --console=plain \
  assembleDebug testDebugUnitTest lintDebug assembleRelease connectedDebugAndroidTest
```

| Check | Observed result |
| --- | --- |
| Build, JVM and lint | Both APK variants built. All 50 JVM tests passed. Lint reported zero errors and twelve dependency-version warnings. New tests covered observer seeding, deduplication, capture time, observer cancellation, and asset validation. |
| Pixel instrumentation | All 41 tests passed. New checks used the real default-network registration and Android wallpaper permission APIs. They verified observer teardown, home-only wallpaper targeting with a recording backend, invalid-image and permission handling, visibility-gated audio, and Lua success and error responses. |
| Pixel SAF audio and wallpaper probe | Lua played a short WAV from the selected tree while Millstone was visible and returned `asset_not_found` for a missing wallpaper. |
| Pixel device-event probe | The Android battery service simulated plugged-in, full power. The outbox recorded `plugged=true` and `charging=false` and the Lua callback completed. Disabling and restoring Wi-Fi produced default-network handoff callbacks and daily-file records. Both test settings were restored and the temporary fixture and installation were removed. |

The initial power probe, with Millstone backgrounded, did not deliver the expected change during the test window. The foreground probe verified the same path. The Pixel already had DND active, so live DND transitions were skipped. Real screen unlock and home-wallpaper replacement on a disposable profile remain pending. See [device verification](device-automation.md#verification-on-a-disposable-device-or-profile).

## Stage 10 results

Verified on December 8, 2026 with the pinned toolchain and a Pixel 8 running Android 17, API 37, on `arm64-v8a` with 4 KiB pages. The [release candidate report](release-candidate.md) records the full Gradle command, artifact paths, ten acceptance criteria, device evidence and remaining manual checks.

- All 50 JVM tests passed. Debug lint reported zero errors and twelve dependency-version warnings. Both APK variants built.
- All 44 Pixel instrumentation tests passed. Room migration exercised a file seeded from the exported version 1 schema through version 4, verifying retention of import history, event IDs, export progress and script storage. New device regressions cover cancellation during import and folder preparation, and import event delivery during a root switch.
- The separate Pixel smoke used Android Files and the debug ADB receiver to exercise startup, restart, recurring task execution, Lua, unprivileged sender rejection, snapshot replacement and real SAF outbox recovery. Two pulls deduplicated to 39 distinct event IDs. The smoke used a temporary installation and synthetic data.
- APK ZIP alignment and ELF load-segment checks passed for both variants and ABIs. The release DEX and manifest excluded the Millstone debug entrypoint. Native runtime was verified on the Pixel. The emulator's missing system image and unavailable KVM left `x86_64` runtime pending. [Remaining release checks](release-candidate.md#remaining-release-checks)

The debug APK signature and 16 KiB ZIP-alignment checks passed. The release manifest includes the normal network-state and wallpaper permissions and excludes the debug receiver, the restricted exact-alarm permission, internet access and broad external-storage access. Both variants use Room schema version 3.
