# Millstone Android architecture

## Stage 01 scaffold

The single `:app` module uses `com.minimumviablegrind.millstone` as its namespace and application ID. Source packages are introduced as their stages need them.

- `MillstoneApplication` is the manual composition root. It creates the JNI adapter and supplies the launcher ViewModel factory.
- `ui.MainActivity` hosts Compose. `ui.LauncherViewModel` calls the injected `NativeSmokeCheck` service and exposes a read-only `StateFlow`. Compose collects it with the activity lifecycle.
- `nativebridge.JniNativeSmokeCheck` loads and calls the library on an injected coroutine dispatcher, using a serial IO lane in production. `NativeSmokeBridge` owns the JNI declaration. The native library returns an integer smoke protocol version.

The launcher begins in `Checking`, moves to `Ready` when the returned version matches, and moves to `Unavailable` on a linking failure or unexpected version. The ViewModel survives activity recreation. Native loading and execution happen off the main thread. A JVM fake can provide completion or failure without loading the shared library.

## Stage 02 persistence

`domain` owns data models and repository interfaces. `data` implements them with Room, and `clock.AndroidMillstoneClock` supplies wall and monotonic readings, the local zone and an optional Android boot count. The composition root supplies both lazily. The launcher continues to use only the native smoke check.

The persistence layer keeps snapshot definitions apart from local task state and uses an append-only event ledger. Both runtime and import mutations can write state and events in one transaction. Callers receive durable records after commit. See [database ownership, constraints and migration policy](database-schema.md).

## Later stage boundaries

The [master specification](millstone-android-master-prompt.md) governs interfaces and behavior. Compose screens will call domain use cases through their ViewModels. The dispatcher will consume committed records. SAF, alarms, and device observation will live behind platform adapters. Embedded Lua will run on its own thread-confined serial execution context through a narrow JNI bridge. The smoke adapter is stateless and its serial IO lane does not provide thread affinity.
