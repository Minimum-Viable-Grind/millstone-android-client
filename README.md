# Millstone Android

Millstone is an Android client for task reminders, time tracking and local automation. The current build imports Org snapshots from a shared folder and displays import status in Compose. See the [Room schema](docs/database-schema.md) and [Org format](docs/org-format.md).

## Build and run

Use a full JDK 25 (verified baseline JetBrains Runtime 25.0.4.1), Android SDK Platform 37.0, SDK Build Tools 36.0.0, NDK 30.0.16248370, CMake 3.28.3 and Ninja 1.11.1. The wrapper downloads Gradle 9.4.1. See [build standards](docs/build-standards.md) for plugin and library pins.

Set `JAVA_HOME` to the JDK and `ANDROID_HOME` to the SDK. Put CMake and Ninja on `PATH`. If needed, set `cmake.dir` in an untracked `local.properties` file.

```sh
./gradlew assembleDebug testDebugUnitTest lintDebug
```

The debug APK is `app/build/outputs/apk/debug/app-debug.apk`. It supports `arm64-v8a` and `x86_64` devices on Android 14 or later. Use an authorized API 37 device for target-platform verification.

```sh
adb devices -l
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -W -n com.minimumviablegrind.millstone/.ui.MainActivity
```

The launcher shows **Native library ready** after its JNI smoke check. If it shows **Native library unavailable**, inspect `adb logcat -d -s MillstoneNative`. Use `adb -s SERIAL` when multiple devices are connected.

For first-run setup, push the [sample Org file](examples/inbox/tasks.org) and select the shared Millstone folder in **Settings**. The [synchronization guide](docs/sync-protocol.md) covers the folder layout, ADB request and Logcat result. See the [roadmap](docs/roadmap.md), [architecture](docs/architecture.md) and [test instructions](docs/testing.md).
