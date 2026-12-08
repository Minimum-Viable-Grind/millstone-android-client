# Millstone Android roadmap

Bootstrap and Stages 01–09 are complete. Stage 10 awaits an explicit request. The [master prompt](millstone-android-master-prompt.md) defines product behavior and the [stage prompts](millstone-android-stage-prompts.md) define the gates.

## Bootstrap findings

Inspected 2026-12-07 on Linux x86_64. The Git working tree was clean on `main` before bootstrap. The repository contained a README, a Git ignore file and the two specifications. The app module, wrapper, build outputs and test suite are Stage 01 deliverables.

| Area | Observed locally | Effect on Stage 01 |
| --- | --- | --- |
| JDK | System OpenJDK 21.0.13.1 has no `javac` on PATH. Android Studio bundles JetBrains Runtime 25.0.4.1 with working `javac` at `/opt/android-studio/jbr`. The older Studio has JBR 21.0.5 with `javac`. | Set `JAVA_HOME` to the proposed full JDK locally. |
| Gradle and AGP | Gradle is absent from PATH. The local cache still contains Gradle 8.11.1 and AGP 8.9.0. Authorized host HTTP checks reached the Gradle 9.4.1 distribution, AGP 9.2.0 metadata, the Compose compiler plugin marker and representative dependencies. The published AGP POM declares Kotlin Gradle plugin 2.2.10. | Fetch the wrapper distribution and resolve the full plugin and dependency graph in Stage 01. The sandbox's network restrictions require approval for host access. |
| Android SDK | `/opt/android` contains `platforms/android-37.0`, revision 2, with an `android.jar`, release codename `REL` and preview SDK 0. It also contains API 24. SDK environment variables are unset. | Point `ANDROID_HOME` or untracked `local.properties` at the SDK. API 37 is available. |
| SDK Build Tools | 36.0.0 is installed under `/opt/android/build-tools/36.0.0` alongside 35.0.0 and 35.0.1. The package revision, `aapt2`, `d8` and `apksigner` version commands, and `zipalign` support for `-P 16` were verified after the developer upgraded the SDK. | The missing Build Tools blocker is resolved. |
| Native tools | NDK r30 (`30.0.16248370`) with Clang 21.0.0, host CMake 3.28.3, and Ninja 1.11.1 are present. There is no SDK-managed CMake installation. | Use pinned host CMake and Ninja. Confirm that AGP locates them and builds both ABIs in Stage 01. |
| ADB and Pixel | ADB Platform-Tools 37.0.3. The sandbox denied ADB's listener. The authorized `adb devices -l` query listed a Pixel 8. Read-only `getprop` and `getconf PAGE_SIZE` confirmed Android 17, API 37 and 4096-byte pages. | The Pixel is available for authorized smoke tests. A 16 KiB runtime check needs a suitable device or emulator configuration. |
| Emulator | Emulator 37.3.10 lists `Medium_Phone_API_35`. No emulator was connected, no API 37 AVD was listed, and `/dev/kvm` was absent in the inspected environment. | API 37 emulator and 16 KiB runtime coverage remain pending. |

Stage 01 resolved the pinned Gradle distribution, plugins and dependencies, built both variants, and passed the JVM and Pixel smoke tests. See [Stage 01 test results](testing.md#stage-01-results) for evidence and remaining runtime checks.

## Toolchain and dependency pins

The scaffold, Room/KSP and Lua pins are verified. Keep the target at API 37. See [build standards](build-standards.md) for the implemented configuration.

| Use | Proposed pin |
| --- | --- |
| Android API | `compileSdk = 37`, `targetSdk = 37`, `minSdk = 34`. Use installed API 37.0 revision 2. |
| Build | Gradle wrapper 9.4.1, Android Gradle Plugin 9.2.0, SDK Build Tools 36.0.0 (the AGP release's minimum and default). |
| Java | JBR 25.0.4.1 to run Gradle, with Java and Kotlin bytecode targets set to 17. |
| Kotlin and Compose | AGP built-in Kotlin 2.2.10 and matching `org.jetbrains.kotlin.plugin.compose` 2.2.10. Compose BOM 2025.09.01 for UI, Material 3 and Compose tests. |
| AndroidX and coroutines | Activity Compose 1.11.0, Lifecycle 2.9.4, Coroutines 1.10.2 for Android and test. Introduce libraries as a stage needs them. |
| Persistence | Room runtime, compiler, testing and Gradle plugin 2.8.4 with KSP 2.3.6 (KSP2). Generated code and version 1 export verified on the Pixel. |
| Tests | JUnit 4.13.2, AndroidX Test Runner 1.7.0, AndroidX Test Ext JUnit 1.3.0 and Espresso Core 3.7.0. |
| Native | NDK `30.0.16248370`, CMake 3.28.3 and Ninja 1.11.1, for `arm64-v8a` and `x86_64`. Find CMake on PATH or use an untracked local `cmake.dir` override. Check ELF load segment alignment and APK alignment (`zipalign -c -P 16 -v 4 <apk>`) for both ABIs. |
| Embedded Lua (Stage 08) | Upstream Lua 5.4.9, verified archive SHA-256 `2335b6c582a52654f94612bf10d2f4672805d05329aa6568b1d8cd9e5c6fb8e6`. See [source and license notices](../THIRD_PARTY_NOTICES.md). |

Toolchain references include the [API level compatibility table](https://developer.android.com/build/releases/about-agp#api-level-support), [AGP 9.2 compatibility](https://developer.android.com/build/releases/agp-9-2-0-release-notes), [Gradle Java compatibility](https://docs.gradle.org/current/userguide/compatibility.html#java), [built-in Kotlin](https://developer.android.com/build/migrate-to-built-in-kotlin), [CMake configuration](https://developer.android.com/studio/projects/install-ndk#vanilla_cmake), [Room releases](https://developer.android.com/jetpack/androidx/releases/room), [KSP 2.3.6](https://github.com/google/ksp/releases/tag/2.3.6), [16 KiB page guidance](https://developer.android.com/guide/practices/page-sizes) and the [Lua source archive index](https://www.lua.org/ftp/).

## Planned architecture

Use one `:app` module initially. Keep Android-free code testable on the JVM through package boundaries and introduce packages in their owning stage.

| Package under `com.minimumviablegrind.millstone` | Responsibility |
| --- | --- |
| Root and `ui` | Application composition root, navigation, Compose screens, ViewModels and lifecycle-aware Flow collection. |
| `domain`, `clock`, `org` | Domain contracts, execution and recurrence rules, wall/monotonic clock ports, and pure Org parsing and validation. |
| `data`, `events` | Room schema, repositories, atomic state/event writes, typed post-commit dispatch and durable export progress. |
| `sync`, `reminder` | SAF and snapshot import, daily file writer, desired alarms, reminder queue and Android presentation adapters. |
| `task` | Session state transitions, elapsed time, and the data shown in Agenda, Active task and History. |
| `automation`, `device` | Script lifecycle, JNI/service adapters and Android device observers. C99 sources and native build definitions live in `app/src/main/cpp/`. |

ViewModels call use cases. Repositories commit state and durable events before platform work and post-commit dispatch. Imported definitions can be replaced independently of local history and durable desired schedules. Serialize import reconciliation, outbox writing and native execution at their respective boundaries. Keep JNI and platform I/O off the main thread.

## Implementation stages

Stages 01–09 are complete. Stage 10 is pending. Apply the acceptance checks in the stage prompts and record results before moving on.

| Stage | Deliverable and evidence |
| --- | --- |
| 01 Project scaffolding | Complete. Wrapper, Kotlin DSL app, Compose launcher, C99/JNI check and developer docs. Debug and unsigned release built, JVM and lint tasks passed, both ABIs passed packaging checks, and the launcher and JNI smoke test passed on Pixel 8. |
| 02 Persistence and domain | Complete. Room schema v1, domain and clock contracts, typed settings and atomic state/event writes. The Pixel verified rollback, uniqueness, durable preferences and history retention after snapshot replacement. See [schema](database-schema.md) and [results](testing.md#stage-02-results). |
| 03 Org and recurrence | Complete. Pure Kotlin parser and calculator with validation, snapshot diagnostics and bounded catch-up. The JVM fixtures and Emacs reference comparison passed. See [Org format](org-format.md) and [test results](testing.md#stage-03-results). |
| 04 Import and reconciliation | Complete. SAF setup, cold-start and protected ADB import, atomic snapshot replacement and local reconciliation, diagnostics and a sample Org file. Verified on Pixel with release exclusion checked. See [synchronization](sync-protocol.md) and [test results](testing.md#stage-04-results). |
| 05 Reminders | Complete. Durable queue, snooze and timeout, alarm reconciliation, notifications and Compose presentation. Pixel verified exact delivery, the redacted full-screen surface and permission fallback posting. See [reminders](reminders.md) and [test results](testing.md#stage-05-results). |
| 06 Task execution | Complete. Durable task actions, atomic reminder Start and task switching, Agenda, Active task and History. Pixel tests verified recurrence advancement, archived sessions and Room reopen. See [task tracking](task-tracking.md) and [test results](testing.md#stage-06-results). |
| 07 Events and outbox | Complete. Typed event producers, post-commit dispatch, Room migration, category settings and serialized daily export. Pixel tests covered migration and export eligibility. The local SAF provider and repeated ADB pulls verified UTF-8 and torn-tail recovery. See [event schema](event-schema.md), [pull workflow](sync-protocol.md#outbox-pull), and [test results](testing.md#stage-07-results). |
| 08 Lua runtime | Complete. Embedded Lua 5.4.9, bounded native execution, durable task runs and callbacks, storage, reminder creation and Automation settings. Pixel tests exercised native limits and lifecycle. A SAF import and force-stop/relaunch confirmed startup callback restoration and one-time task runs. See the [Lua API](lua-api.md) and [test results](testing.md#stage-08-results). |
| 09 Device automation | Complete. Process-lifetime device observers, home-wallpaper and finite script-audio actions, and permission status. A Pixel probe verified Lua playback plus power and default-network transitions through the outbox and Lua. Device checks for home-wallpaper replacement, DND and unlock are tracked in the test results. See [device automation](device-automation.md) and [test results](testing.md#stage-09-results). |
| 10 Release candidate | Audit all master acceptance criteria, complete real screens, verify release manifests, migrations, outbox recovery and alignment, and run authorized end-to-end checks. Record the acceptance matrix, test evidence, APK path and outstanding manual checks. |

Validation from Stage 01 uses `./gradlew assembleDebug testDebugUnitTest lintDebug` and, with an authorized target, `./gradlew connectedDebugAndroidTest`. Later stages update their applicable manuals and keep fixtures under `examples/` synthetic. Document actual build, install, import and pull commands as they become available.

## Assumptions, platform limits and decisions

- Use the master prompt's defaults, including minSdk 34, the device's local wall clock for Org schedules, Room-backed app state, user-authored Lua and ADB-first development. Defer Play publication, kiosk controls, cloud or remote sync, Org editing, travel/time-zone handling, continuous monitoring and expanded Lua APIs.
- Stage 04 must verify that the local `Millstone` subfolder is selectable in the system picker and accessible both through persisted SAF and ADB. Verify the debug receiver's shell permission (candidate `android.permission.DUMP`), sender rejection and the resulting import status. Use debug instrumentation if receiver protection cannot be verified. [SAF directory restrictions](https://developer.android.com/training/data-storage/shared/documents-files#access-restrictions)
- Exact alarms depend on special access. Full-screen presentation depends on notifications, channel importance, user settings and OS behavior. DND override depends on policy access and channel settings. Exercise denied paths and reconcile overdue state at startup. For API 37 background playback, verify the required foreground-service lifecycle and while-in-use capabilities or the exact-alarm permission exception for alarm audio. [Alarm scheduling](https://developer.android.com/develop/background-work/services/alarms) · [Full-screen intent limits](https://developer.android.com/about/versions/14/behavior-changes-14#secure-fsi) · [Android 17 audio hardening](https://developer.android.com/about/versions/17/changes/bg-audio)
- Later-stage decisions include DST and month-end policies backed by Org fixtures, shared-provider append and repair behavior, the bounded background execution mechanism, and concrete asset limits. Use the master defaults and settle these at their owning stages, with tests and documentation.
- No product question blocked Stage 01. Future build environments need access to the pinned artifacts or populated Gradle caches. Pixel installation and instrumentation require device authorization.
