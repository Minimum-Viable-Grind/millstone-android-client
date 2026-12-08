# Millstone Lua automation

Put Lua modules directly in the selected root's `inbox/`. Reference the exact lowercase `.lua` filename from an enabled Org entry with an `ID` and `MILLSTONE_SCRIPT`. The module returns a table with optional `register` and `run` functions. Keep the top level to definitions. The Automation screen lists imported files, enablement, active subscriptions and the latest invocation outcome. **Script settings** in Settings opens the same controls. [Example Org entry](../examples/inbox/automation.org) · [Example module](../examples/inbox/automation-counter.lua)

## Lifecycle

- `register()` runs once per loaded script identity, including after process startup or a source revision. It may register callbacks, log and read storage. Millstone rebuilds function references from checksum-matching source and saves the subscription descriptors in Room.
- `run(context)` runs for the referenced task. A scheduled entry gets one attempt per occurrence, independent of its task reminder setting. Startup processes overdue scheduled entries after a successful import. A completed or imported-away occurrence is ineligible.
- An unscheduled entry runs for each new combination of task UUID, relevant definition fingerprint and Lua content fingerprint. The definition fingerprint uses the title, parent headings, description, TODO state and persisted properties. Source relocation and line-number changes alone preserve the fingerprint.
- After successful startup import, Millstone first reconstructs enabled registrations in filename order. It dispatches the process's `app.started` to those callbacks when automation is enabled, then dispatches the committed `sync.completed`. Due scripts follow in scheduled-time and occurrence-ID order, then eligible unscheduled scripts in filename and task-ID order. On first setup, the process startup event waits for an enabled import.
- After a folder change, automation waits for a committed snapshot from the selected folder. A delayed completion event from the old folder cannot start scripts using the new folder's assets.
- A script action starts only after its invocation record and `script.started` event commit. Millstone records the terminal outcome with its event. A process interruption leaves a durable claim and the next startup marks it interrupted. A previously claimed task execution can already have changed state, so it stays consumed.
- Disabling automation, disabling a file, or removing its last enabled reference releases its callbacks. Source changes replace the Lua state. Stored values remain scoped to the logical filename. An explicit re-enable can reconstruct enabled registrations. Schedules use the same Android one-shot alarm infrastructure as reminders. Alarm delivery while the app is closed is best effort. [Reminder delivery](reminders.md#android-delivery)

`run(context)` receives a table with `kind` (`scheduled` or `unscheduled`), `invocation_id`, `task_id`, `script_filename`, `title`, `description`, and `heading_path`. `expected_duration_seconds` is present when set. Scheduled runs also receive `occurrence_id` and UTC `scheduled_at`.

## Calls and results

Programmer errors such as a wrong value type, an unknown event, a cyclic table or a write from `register` raise a Lua error. Expected service failures return `nil, error_code`, including `service_timeout`, `script_no_longer_enabled` and `response_limit`. Check the returned value before relying on an action.

| API | Arguments and result |
| --- | --- |
| `millstone.event.on(name, callback)` | Call during `register` once per event name in a script. Accepts a supported name and a function, and returns `true`. |
| `millstone.reminder.create(options)` | Persists a standalone reminder and returns its UUID string. Requires a nonblank title of at most 160 characters. `delay` is whole seconds from now, from 0 through 31,536,000, and defaults to 0. |
| `millstone.device.set_wallpaper(filename)` | Applies one local image from `wallpapers/` to the home screen. Returns `true` on Android success or `nil, error_code` when unavailable. |
| `millstone.audio.play(filename)` | Starts one finite clip from `sounds/` while Millstone is visible and Android permits playback. Returns `true` on start or `nil, error_code` when denied. |
| `millstone.storage.get(key, default)` | Reads one value for this script. Returns `default` for a missing key. Keys are 1–128 characters without control characters. |
| `millstone.storage.set(key, value)` | Stores one JSON-compatible value and returns `true`. Passing `nil` deletes the key. Use `millstone.storage.null` for JSON null. Tables are string-keyed objects or contiguous arrays starting at 1. An empty literal table is an object. Decoded empty arrays keep their array representation. |
| `millstone.log.debug/info/warn/error(message)` | Writes a bounded message with the filename under `MillstoneLua` in Logcat. Returns `true`. |

The reminder fields `fullscreen`, `vibrate`, `acknowledge`, `sound_repeat`, and `dnd_override` accept booleans. By default vibration and acknowledgment are enabled. `sound` defaults to `default` and can refer to a relative path under `sounds/`. `priority` accepts `low`, `normal`, or `high`. `snooze` accepts up to 16 positive whole-second choices and defaults to 300 and 900 seconds. Use an empty table to disable snoozing. `timeout` accepts positive whole seconds or `none` and defaults to no timeout. Positive durations are at most one year. Android's normal reminder permissions and playback policy apply. [Reminder settings](reminders.md)

The callback parameter is a detached copy of the exported event envelope, including the `data` table. Supported subscriptions are `app.started`, `sync.completed`, `task.started`, `task.completed`, `reminder.triggered`, `reminder.acknowledged`, `reminder.snoozed`, `reminder.missed`, `device.dnd.changed`, `device.charging.changed`, `device.screen.unlocked`, and `device.network.changed`. Android controls device event delivery. Wallpaper and audio actions remain unavailable during `register`. [Event schema](event-schema.md) · [Device permissions, media limits and error handling](device-automation.md)

## Resource limits and failure recovery

The embedded interpreter is Lua 5.4.9 with a dedicated serial thread. Active filenames have isolated states with 16 MiB of Lua heap each and 64 MiB total across states. Protected operations have a five-million-instruction limit and a two-second monotonic deadline checked during execution and around JNI service calls. Host calls have a 250 ms suspend timeout, with up to 1.5 seconds for wallpaper and audio startup. A timed-out wallpaper request may already have reached Android. Each protected operation can make 32 host calls and create four reminders. JNI values use standard UTF-8, at most 48 KiB, at most 512 entries per table, and at most 16 levels of nesting. Each stored JSON value is at most 16 KiB.

The interpreter accepts text chunks up to 256 KiB. It exposes math, tables, UTF-8 and selected base and string operations. String search is plain-text. File access, dynamic loading, coroutine creation, Lua error-catching functions, pattern matching and arbitrary Java access are outside this runtime. The supported trust model is developer-authored automation. [Lua reference manual](https://www.lua.org/manual/5.4/manual.html)

The dispatcher reads committed events in bounded batches. It caps callbacks at eight scripts per event, skips ordinary callbacks more than 128 ledger records behind, and stops callback chains at causal depth three. Standalone reminders created by callbacks persist their cause so that a delay or process restart does not reset the depth. Diagnostic script events stay in the ledger and are outside the subscribable event set. Callback skips are logged and leave event history available.

An invocation error is recorded and its Lua state is released. Later eligible invocations may reconstruct the module and its registrations. Registration syntax and module failures are reported and held for the current source revision in that process. A load from changed SAF bytes waits for a new fingerprinted import. Routine runtime diagnostics expose a bounded failure code and filename. Developer-authored `millstone.log` messages are capped at 512 characters per call.
