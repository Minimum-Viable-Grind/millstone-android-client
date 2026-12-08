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

Set `ANDROID_HOME` to the SDK. Use the pinned SDK and NDK tools to verify the debug APK on Linux x86_64.

```sh
apk=app/build/outputs/apk/debug/app-debug.apk
"$ANDROID_HOME/build-tools/36.0.0/zipalign" -c -P 16 -v 4 "$apk"
readelf="$ANDROID_HOME/ndk/30.0.16248370/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-readelf"
scratch=$(mktemp -d)
for abi in arm64-v8a x86_64; do
    unzip -p "$apk" "lib/$abi/libmillstone_smoke.so" > "$scratch/$abi.so"
    "$readelf" --program-headers "$scratch/$abi.so"
done
```

Confirm both libraries appear in the APK and every `LOAD` segment has alignment at least `0x4000`. ZIP and ELF alignment checks establish packaging compatibility. Runtime coverage requires the device checks above.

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
