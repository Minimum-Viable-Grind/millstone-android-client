# Millstone Android repository instructions

## Scope and workflow

- Use [the master prompt](docs/millstone-android-master-prompt.md) as the functional specification and [the stage prompts](docs/millstone-android-stage-prompts.md) for scope and acceptance gates. Read [the roadmap](docs/roadmap.md) for current status and toolchain decisions.
- Work within the stage the developer explicitly requests. Preserve working earlier stages, update the affected docs and roadmap, and stop at the current stage boundary. Ask a focused question if a material product decision blocks progress.
- Inspect the working tree and toolchain before changes. Keep machine-specific paths, secrets, and build outputs out of Git. Obtain authorization before system-wide installs or device changes. Leave commits and pushes to the developer unless requested.

## Build and architecture

- Use Gradle Kotlin DSL, a checked-in wrapper with a distribution checksum, and pinned versions. Keep the application ID and namespace `com.minimumviablegrind.millstone`, SDK levels from the master prompt, and `arm64-v8a` and `x86_64` builds. Document compatibility blockers and any proposed SDK changes.
- See [build standards](docs/build-standards.md) for the current pins, JNI and Logcat conventions. Use the [README](README.md) for local setup and [test instructions](docs/testing.md) for platform checks.
- Use Kotlin, Compose, MVVM, Coroutines and Flow, and manual injection from one application composition root. Keep file I/O, database work and JNI off the UI thread. Keep parsing and domain rules independent of Android and Room.
- Use Room for durable app state. Export schemas and write migrations. Commit state changes with their durable events, then dispatch after commit. Preserve history and other local state across imported definition replacement.
- Follow the [schema and transaction policy](docs/database-schema.md). Keep Room's generated versioned exports in `app/schemas/`.
- Build project-owned C99 with NDK Clang and CMake. Use a narrow JNI boundary, serial native execution, and strict warnings on project-owned C. Verify native alignment. Vendor only the pinned, checksum-verified upstream Lua source and license in Stage 08.

## Verification

- From Stage 01 onward, run `./gradlew assembleDebug testDebugUnitTest lintDebug`. Run `./gradlew connectedDebugAndroidTest` when a supported target is available and device work is authorized. Report exact commands, results and artifact paths, with unrun checks marked pending.
- Use deterministic clocks and test doubles for JVM tests. Use instrumentation for Room, Compose, JNI and Android integrations. Record physical-device evidence separately from emulator and JVM results. Keep the debug APK installable and runnable after each stage, or document the concrete build blocker.
- Verify permission-denied and interrupted-work behavior where relevant. Report actual platform limitations and supported fallbacks. Keep import triggering restricted to debug builds, and verify both sender authorization and release manifest exclusion.
