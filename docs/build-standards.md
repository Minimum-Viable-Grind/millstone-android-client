# Android build standards

## Build pins

| Component | Version or setting |
| --- | --- |
| Gradle and Android Gradle Plugin | Gradle wrapper 9.4.1 and AGP 9.2.0 |
| Java and Kotlin | JBR 25.0.4.1 for Gradle, Java/Kotlin JVM target 17, AGP built-in Kotlin 2.2.10 |
| Compose | Compose compiler plugin 2.2.10 and Compose BOM 2025.09.01 |
| AndroidX | Activity Compose 1.11.0 and Lifecycle 2.9.4 |
| Coroutines and JUnit | Coroutines Android/Test 1.10.2 and JUnit 4.13.2 |
| Instrumentation | AndroidX Test Runner 1.7.0, Ext JUnit 1.3.0, Espresso Core 3.7.0 and Compose UI Test from the BOM |
| Persistence | Room runtime, compiler, Gradle plugin and testing 2.8.4 with KSP 2.3.6 |
| Android SDK | Compile and target 37, minimum 34, SDK Platform 37.0 revision 2 and Build Tools 36.0.0 |
| Native tools | NDK 30.0.16248370 (r30, Clang 21.0.0), CMake 3.28.3 and Ninja 1.11.1 |
| Embedded Lua | Lua 5.4.9, statically linked into `libmillstone_lua.so` through the project-owned C99 bridge |

Check in the upstream wrapper scripts and JAR with a distribution SHA-256 in the wrapper properties. The wrapper JAR for this pin has SHA-256 `55243ef57851f12b070ad14f7f5bb8302daceeebc5bce5ece5fa6edb23e1145c`. Verify both checksums when changing versions. [Gradle release checksums](https://gradle.org/release-checksums/)

Keep dependencies pinned in Gradle Kotlin DSL. Apply the Compose compiler plugin at the same version as the built-in Kotlin compiler. Keep the SDK, JDK and host CMake paths local to the build environment. Use the default debug signing key for sideloading. The release variant is non-debuggable, unsigned and unminified in Stage 01. Keep signing material out of the repository.

Espresso Core 3.7.0 explicitly overrides the older version pulled in by Compose UI Test. This removes the reflective input manager lookup that fails on Android 17. [AndroidX Test release notes](https://developer.android.com/jetpack/androidx/releases/test)

Keep Room exports under `app/schemas/` and include them with schema migrations and instrumentation tests. See the [database schema](database-schema.md#ownership-and-versioning).

Constrain the shared serialization core to 1.8.1, the version required by the Room 2.8.4 schema reader. Pin the Stage 07 JSON library to the same version. Instrumentation can load the app's SavedState runtime, so align the app dependency and the schema reader.

## Kotlin and native conventions

- Use descriptive Kotlin names, manual injection, structured concurrency and lifecycle-aware Flow collection. Perform database, file and native work off the main thread.
- Use `Millstone` followed by a component suffix for Logcat tags. `MillstoneNative` reports JNI failures and unexpected smoke protocol values. Keep task text, scripts and private payloads out of routine logs.
- Build portable C99 with NDK Clang and CMake. Use `-Wall -Wextra -Wpedantic -Werror` on project-owned C targets. Keep JNI exports narrow and keep package/class names aligned between Kotlin and C. Preserve those JNI entry points if release shrinking is introduced.
- Package uncompressed shared libraries for `arm64-v8a` and `x86_64`. Verify both ELF load segment alignment and APK ZIP entry alignment. Run on a 16 KiB device or emulator to verify runtime behavior. [Android 16 KiB page guidance](https://developer.android.com/guide/practices/page-sizes)
- Keep the Lua source unmodified and verify its archive checksum before changing versions. The bridge and runtime are separate from the launcher smoke library. See the [upstream license and provenance](../THIRD_PARTY_NOTICES.md).
