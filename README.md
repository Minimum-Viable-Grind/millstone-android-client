# Millstone Android

Millstone is an Android client for task reminders, time tracking and local automation. The current build imports Org snapshots from a shared folder, presents reminders, tracks task execution, exports daily event logs and runs user-authored Lua modules. See the [Room schema](docs/database-schema.md) and [Org format](docs/org-format.md).

## Build and run

Use a full JDK 25 (verified baseline JetBrains Runtime 25.0.4.1), Android SDK Platform 37.0, SDK Build Tools 36.0.0, NDK 30.0.16248370, CMake 3.28.3 and Ninja 1.11.1. The wrapper downloads Gradle 9.4.1. See [build standards](docs/build-standards.md) for plugin and library pins.

Set `JAVA_HOME` to the JDK and `ANDROID_HOME` to the SDK. Put CMake and Ninja on `PATH`. If needed, set `cmake.dir` in an untracked `local.properties` file.

```sh
./gradlew assembleDebug testDebugUnitTest lintDebug assembleRelease
```

The debug APK is `app/build/outputs/apk/debug/app-debug.apk`. It supports `arm64-v8a` and `x86_64` devices on Android 14 or later. Use an authorized API 37 device for target-platform verification. The release build produces an unsigned APK at `app/build/outputs/apk/release/app-release-unsigned.apk`. See the [release candidate report](docs/release-candidate.md) for verification and remaining checks.

```sh
adb devices -l
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -W -n com.minimumviablegrind.millstone/.ui.MainActivity
```

The launcher shows **Native library ready** after its JNI smoke check. If it shows **Native library unavailable**, inspect `adb logcat -d -s MillstoneNative`. Use `adb -s SERIAL` when multiple devices are connected.

For first-run setup, push the synthetic Org and Lua samples and select the shared Millstone folder from **Synchronization** or **Settings**. The [synchronization guide](docs/sync-protocol.md) covers the folder layout, sample files and ADB workflow. The [reminder guide](docs/reminders.md) covers notification, full-screen and exact-alarm access. The [task-tracking guide](docs/task-tracking.md) explains Agenda, Active task and History. See the [roadmap](docs/roadmap.md), [architecture](docs/architecture.md) and [test instructions](docs/testing.md).

Use Synchronization to check daily export progress and Settings to control which new events are eligible. See the [event schema](docs/event-schema.md) and [ADB pull instructions](docs/sync-protocol.md#outbox-pull).

Automation shows enabled Lua files, subscriptions and invocation results. See the [Lua API](docs/lua-api.md), [example module](examples/inbox/automation-counter.lua) and [third-party notices](THIRD_PARTY_NOTICES.md).

Settings shows device observation and media capabilities. Lua can observe supported device transitions, set home wallpaper, and play finite audio while Millstone is visible. See [Android device automation](docs/device-automation.md).
