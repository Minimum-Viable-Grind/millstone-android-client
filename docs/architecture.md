# Millstone Android architecture

## Stage 01 scaffold

The single `:app` module uses `com.minimumviablegrind.millstone` as its namespace and application ID. Source packages are introduced as their stages need them.

- `MillstoneApplication` is the manual composition root. It creates the JNI adapter and supplies the launcher ViewModel factory.
- `ui.MainActivity` hosts Compose. `ui.LauncherViewModel` calls the injected `NativeSmokeCheck` service and exposes a read-only `StateFlow`. Compose collects it with the activity lifecycle.
- `nativebridge.JniNativeSmokeCheck` loads and calls the library on an injected coroutine dispatcher, using a serial IO lane in production. `NativeSmokeBridge` owns the JNI declaration. The native library returns an integer smoke protocol version.

The launcher begins in `Checking`, moves to `Ready` when the returned version matches, and moves to `Unavailable` on a linking failure or unexpected version. The ViewModel survives activity recreation. Native loading and execution happen off the main thread. A JVM fake can provide completion or failure without loading the shared library.

## Later stage boundaries

The [master specification](millstone-android-master-prompt.md) governs interfaces and behavior. Compose screens will call domain use cases through their ViewModels. Repositories will own Room transactions, commit state changes and durable events together, then dispatch after commit. SAF, alarms, and device observation will live behind platform adapters. Embedded Lua will run on its own thread-confined serial execution context through a narrow JNI bridge. The smoke adapter is stateless and its serial IO lane does not provide thread affinity.
