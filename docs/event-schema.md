# Millstone event schema

The SQLite ledger is the authoritative history. Millstone records the event and its corresponding state change in the same Room transaction. A committed sequence tells the dispatcher which records are available. A capture stores the UTC time and the device's local calendar date at that moment.

## JSONL envelope

Each event is one compact UTF-8 JSON object followed by LF. See the [synthetic daily log](../examples/outbox/2026-12-07.jsonl).

| Field | Type and meaning |
| --- | --- |
| `schema_version` | Required integer. The current wire version is `1`. |
| `event_id` | Required UUID string. Stable across file writes and retries. |
| `event` | Required event name from the table below. |
| `timestamp` | Required ISO 8601 UTC timestamp with a `Z` offset. |
| `device_id` | Required UUID string generated once per installation and persisted in Room. |
| `task_id` | Org task UUID when the event involves a task. |
| `occurrence_id` | Local occurrence UUID when the event involves a task occurrence. |
| `session_id` | Session UUID when a task action involves a session. |
| `data` | Required object with the event fields and additional correlations below. |

Identifiers in `data` are UUID strings except `script_filename`. A sync event has `import_id`. A reminder event has `reminder_id`. Task transitions from a reminder also link to it through `reminder_id`. Script events tie execution to `invocation_id` and `script_filename`. Future causally linked events may include `origin_event_id` and a positive integer `causal_depth`. Optional fields are omitted when absent.

## Payloads

| Event | Fields in `data` |
| --- | --- |
| `task.started`, `task.paused`, `task.resumed`, `task.stopped`, `task.completed` | `title` string, `source` (`user`, `reminder`, or `task_switch`), `recorded_at` UTC timestamp. All have task and occurrence IDs. Completion without a live session omits the session ID. Automatic pause uses `task_switch`. |
| `reminder.triggered`, `reminder.acknowledged`, `reminder.dismissed`, `reminder.missed` | `original_scheduled_at`, `effective_due_at` and `recorded_at` UTC timestamps, `attempt` positive integer, and the reminder ID. Task reminders also have task and occurrence IDs. |
| `reminder.snoozed` | Same reminder fields plus `snoozed_until` UTC timestamp for the next attempt. |
| `sync.started`, `sync.completed`, `sync.failed` | Import ID, `trigger` (`startup` or `adb`), `status` (`running`, `completed`, `partial`, or `failed`), and nonnegative integers `source_count`, `entry_count`, `script_count`, and `error_count`. A failure may include a stable `failure_code`. Partial imports use `sync.completed` with `status=partial`. |
| `app.started` | Empty object. Recorded once when the app process starts. |
| `script.started`, `script.completed` | Script correlations above and task/occurrence IDs where applicable. Recorded for registration, task runs and callbacks. |
| `script.failed` | Same script correlations plus `failure_code` (`runtime`, `interrupted`, `resource_limit`, `invalid_return`, or `unavailable`). |
| `device.dnd.changed` | `mode` (`off`, `priority`, `alarms`, or `total_silence` from the Android observer), and `enabled` boolean for a known mode. |
| `device.charging.changed` | `charging` boolean for an actively charging battery and `plugged` boolean for a power connection. |
| `device.screen.unlocked` | Empty object. Recorded on Android user presence after wake, with duplicates in one wake period suppressed. |
| `device.network.changed` | `network` (`offline`, `wifi`, `cellular`, `ethernet`, or `other`), and `available` boolean for a default network with internet capability. |

Stage 08 records script events and carries causal IDs and depth on reminder events from script callbacks. Stage 09 records device transitions from live Android signals after baselining. Network data is coarse and excludes SSIDs, addresses and hardware identifiers. Script failures use codes instead of source text. Pre-Stage 07 records retain their original payloads and identifiers. Earlier task records can lack `title`. [Device observation policy](device-automation.md)

## Delivery

The writer uses the captured local date for `outbox/YYYY-MM-DD.jsonl` and appends in committed sequence order for that date. Clock changes can move a later record's timestamp backward. History and dispatch continue to see all recorded events. The export switches in Settings apply to new events from the moment a change commits. An event captured while disabled remains local, including after re-enabling the category. Previously eligible events keep their export eligibility across outages.

The writer serializes each batch, syncs the daily file through SAF, then saves the checkpoint in Room. During recovery it preserves LF-terminated records and removes a torn final line before retrying. A failure between file write and checkpoint can repeat complete lines with the same UUID. Delivery is at least once across SQLite and the file provider. See [pull and deduplication](sync-protocol.md#outbox-pull).
