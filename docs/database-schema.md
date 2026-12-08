# Millstone database schema

## Ownership and versioning

Room owns the private `millstone.db` file. The Room Gradle plugin exports [version 1](../app/schemas/com.minimumviablegrind.millstone.data.MillstoneDatabase/1.json), [version 2](../app/schemas/com.minimumviablegrind.millstone.data.MillstoneDatabase/2.json), [version 3](../app/schemas/com.minimumviablegrind.millstone.data.MillstoneDatabase/3.json) and [version 4](../app/schemas/com.minimumviablegrind.millstone.data.MillstoneDatabase/4.json). Version 2 adds `exportEligible` and its index. Version 3 adds nullable cause and depth fields to reminders, nullable depth to invocations, and a callback lookup index. Version 4 adds the nullable `sourceTreeUri` column on import runs. Upgraded runs retain unknown provenance until a new import commits. Existing rows, payloads, event IDs and checkpoints survive migrations. The application composition root creates the store lazily. Room queries and writes use suspending APIs and transactions.

Keep every released schema export. Any schema change after version 1 must increment the version, register an explicit migration path in `MillstoneDatabase.open`, and test the migration with exported schemas and representative local data. Include any JSON codec or enum representation changes in the migration design. Unknown upgrade or downgrade paths fail through Room. The builder has no destructive fallback. [Room migration guidance](https://developer.android.com/training/data-storage/room/migrating-db-versions)

## Tables

| Table | Data and relationships |
| --- | --- |
| `imported_sources` | Replaceable Org filename, content fingerprint and size. |
| `imported_entries` | Replaceable headings keyed by source filename and line. Stores hierarchy, optional task UUID and TODO state, title/description, schedule/repeater, typed Millstone properties and raw properties. Task UUIDs are unique when present. Deleting a source cascades to its headings. A script reference can be present even when its asset is missing. |
| `imported_scripts` | Replaceable logical filename, fingerprint, size and asset diagnostic. |
| `import_runs`, `import_diagnostics` | Durable run IDs, trigger, source tree URI, timing and counts/status, with ordered source diagnostics referencing a run. The URI stays in the private database. |
| `occurrences`, `recurrence_cursors` | Durable task UUID and title, original local occurrence time, resolved instant and completion state. The cursor retains the imported baseline schedule and references the current durable occurrence. |
| `reminder_instances`, `desired_alarms` | Durable reminder IDs, optional occurrence, presentation options, due time, attempt and trigger/presentation/timeout/resolution state. Each desired alarm identifies a reminder, reminder timeout or scheduled script occurrence and records its generation and applied generation. A null desired time is a cancellation record. |
| `task_sessions`, `session_intervals` | Durable occurrence/session references, task/title/duration snapshots, session lifecycle and tracked intervals. An interval stores wall time, monotonic start time, optional boot count, elapsed milliseconds and whether the result was estimated. |
| `event_ledger`, `export_checkpoints` | Append-only event UUIDs with an auto-incremented sequence, install device ID, UTC timestamp, local capture date, schema version, type, correlations, JSON object payload and export eligibility at capture. Per-date checkpoints track completed export progress and storage failure codes. |
| `app_settings` | A singleton holds the stable install UUID, SAF tree URI, automation switch and per-category export preferences. Android owns the URI permission grant. |
| `script_invocations`, `script_subscriptions` | Durable registration, task run and callback attempts with script/entry fingerprints and task, occurrence or triggering event identity. Callback invocations include causal depth. Subscription descriptors hold filename, fingerprint and event type. Lua reloads function references from verified source. |
| `script_preferences`, `script_storage` | Script-specific enablement and JSON-compatible values keyed by logical filename and storage key. These survive script byte changes and definition removal. |

Only the three `imported_*` tables are replaced by import. Durable task, session, reminder, event and automation records have no foreign keys to those replaceable rows. Relationships between durable occurrences, cursors, reminders, sessions and intervals use foreign keys without delete cascades. Historical event correlation IDs are preserved even when the corresponding definition has disappeared.

The occurrence identity is the task UUID plus its canonical original local timestamp. An empty timestamp key represents that task's unscheduled occurrence. Partial participation in unique indexes is modeled with nullable slots. These guard one open occurrence per task, one active session per occurrence, one running session app-wide and one open interval per session. A task reminder is unique per occurrence. Independent reminders have their own UUID and a null occurrence ID. Script invocation uniqueness uses occurrence ID for scheduled runs and task UUID plus entry and script fingerprints for unscheduled runs.

UUIDs and local dates/times use canonical text. UTC instants use epoch milliseconds, and chronological event traversal uses sequence. Durations use ISO-8601 text. The schedule/repeater and reminder option columns use explicit JSON codecs. Heading paths and raw properties use JSON arrays and objects. Enum names used in SQLite and event wire names are distinct persisted conventions.

## Repository transactions

- `SettingsRepository` initializes the install identifier once and applies typed preference edits in a transaction. Observers get committed settings.
- `ImportRepository.beginImport` writes a run and its `sync.started` event together. `replaceSnapshot` reads the previous snapshot and local state within the same transaction as definition replacement, supplied reconciliation edits, diagnostics and the completion event. `failImport` records the outcome while retaining definitions. A constraint failure rolls back the entire attempted completion and keeps the run available for a failure outcome.
- `RuntimeRepository.commit` plans from current Room state inside the write transaction. Supply all corresponding events in the same `RuntimeUpdate` as the state edits. Apply slot releases before acquisitions within an update list. New rows use conflict-aborting inserts and edits must target existing rows. Desired alarm generation advances when its due time changes. Keep transaction planning to local reads and pure decisions.
- Returned ledger records are available after commit. The standalone `EventRepository.append` is for events with no state edit. The dispatcher observes committed sequence changes and reads records in bounded batches. The export checkpoint can advance only to an event on its own date, and advancing it leaves the ledger intact.

Stage 04 supplies validated Org snapshots and applies occurrence and desired-schedule reconciliation within `replaceSnapshot`. Stage 05 consumes these records, validates Android alarm generations and records reminder lifecycle events in the same transactions as the corresponding state changes. See the [reminder guide](reminders.md).

Stage 06 uses the existing version 1 tables for live and finished sessions, interval durations and local completion. Task switching, reminder Start and recurrence advancement use the runtime transaction with event writes. Agenda and History are Room queries over the existing tables. See the [task-tracking guide](task-tracking.md).

Stage 08 creates invocation claims before native execution. A scheduled claim consumes the desired alarm in the same transaction. An interrupted claim stays consumed. Both invocation outcomes and registration descriptors are persisted. Standalone reminders made by a callback persist the source event ID and causal depth, which their reminder events reuse. See the [automation lifecycle](lua-api.md#lifecycle).

Stage 09 writes observed device transitions through the existing event ledger. Initial device observations seed process-local state. The coarse payloads and capture-time export settings use the existing version 3 schema. See the [device event definitions](event-schema.md#payloads).

Stage 10 reads the latest successful run and snapshot in one Room transaction. Automation uses the run's source tree to validate the snapshot against the selected folder.
