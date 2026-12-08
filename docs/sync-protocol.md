# Millstone file synchronization

## First run

Install the debug APK and open Millstone on the authorized Android device. Use a dedicated local folder such as `/sdcard/Millstone`. In **Synchronization** or **Settings**, choose **Choose folder**, browse to the Millstone folder in the system picker, and confirm read/write access. Android restricts selection of certain storage roots. [Storage Access Framework](https://developer.android.com/training/data-storage/shared/documents-files#grant-access-directory)

```sh
adb shell mkdir -p /sdcard/Millstone/inbox
adb push examples/inbox/tasks.org examples/inbox/automation.org \
  examples/inbox/automation-counter.lua /sdcard/Millstone/inbox/
```

The sample dates are fixed. Edit the copies before import if you want a reminder at a specific local time. The Lua sample creates a local reminder five minutes after its first successful task run.

The picker URI is saved in Room and the read/write grant is persisted by Android. Millstone creates missing `inbox/`, `outbox/`, `sounds/` and `wallpapers/` directories. Settings shows unavailable grants and lets the user choose a root again. Choosing a new root or restoring a revoked grant starts an import. A fresh launcher process imports the saved root once. An explicit debug request that starts the process serves as that process's import.

## ADB import

Push the current files before sending the request. Use a new UUID for each request. The debug receiver requires the sender's `android.permission.DUMP` and accepts the explicit Millstone import action. The release APK excludes the receiver.

```sh
import_id=$(uuidgen | tr '[:upper:]' '[:lower:]')
adb shell am broadcast -a com.minimumviablegrind.millstone.IMPORT \
  -n com.minimumviablegrind.millstone/.debug.ImportReceiver \
  --es import_id "$import_id"
```

Wait for a matching `IMPORT_RESULT` line under the `MillstoneImport` Logcat tag. For example, use a bounded stream with `jq` to select the terminal result for the request ID.

```sh
timeout 35s adb logcat -v raw -s MillstoneImport:I \
  | sed -u -n 's/^IMPORT_RESULT //p' \
  | jq --unbuffered -nc --arg id "$import_id" 'first(inputs | select(.import_id == $id))'
```

The result has `import_id`, `status` (`completed`, `partial` or `failed`), `error_count` and an optional `code`. The broadcast result itself acknowledges delivery. Synchronization shows the last durable run, counts and diagnostics. The app rejects a simultaneous request with `busy` and a reused UUID with `duplicate_request`. These responses leave the current run unchanged.

On the tested Pixel 8 with an existing folder grant, the explicit request also completed after `adb shell am force-stop com.minimumviablegrind.millstone`. If a request times out, open the app, check Synchronization, and send a new request ID as needed.

The receiver releases its broadcast token after eight seconds at most. The process-scoped import has a 20-second staging limit with interruptible storage I/O. A cancelled in-process import records `interrupted` if it was still running. After process termination the next initialization settles leftover running rows. Providers can block or return incomplete listings. A successful import requires a complete listing and a committed transaction. A new folder can supply Lua actions once a snapshot from that folder commits.

## Snapshot behavior

- The app enumerates direct lowercase `.org` and `.lua` files in filename order. It checks available size and modification metadata and re-enumerates the inbox before commit. Org bounds are in the [format guide](org-format.md). Lua sources have a 256 KiB per-file limit, an 8 MiB total limit and a 256-file limit. The provider directory limit is 2,048 entries.
- Missing or unreadable roots, incomplete listings, file read failures, changed transfer metadata and invalid UTF-8 fail an import and preserve the last good snapshot. A complete, empty inbox deliberately clears imported definitions. A stable, syntactically valid partial transfer can look like an intentional snapshot, so the desktop should finish transfers before requesting import.
- Invalid headings and duplicate IDs produce file/line diagnostics while valid headings are imported. A missing sound falls back to the default and adds a warning. A missing script adds an error and suppresses script scheduling while retaining a valid reminder. Millstone fingerprints Lua source bytes at import and verifies them again before Lua loads a script. See the [Lua lifecycle](lua-api.md#lifecycle).
- Snapshot replacement and local reconciliation share the completion transaction. Unchanged schedules preserve local advancement and existing reminder attempts. Desktop schedule edits select the new logical occurrence. An exact match to a completed occurrence preserves its completed state.
- Removing or disabling a task archives its open occurrence, preserves sessions and history, and records cancellation for pending reminders and desired alarms. Re-enabling a cancelled reminder for an open occurrence starts a new attempt. Stale script subscriptions are removed. The [alarm engine](reminders.md) applies desired schedule and cancellation records after the import commits.

Source files, prior outbox files, local sessions and history, user settings and script storage remain under their respective owners.

## Outbox pull

The **Synchronization** tab displays outbox progress and storage errors. Millstone retries automatically at process startup, on committed events, when selecting a folder, and when returning to the launcher. Use **Retry export** for a storage issue that clears while the app is already open. Logs use the event's local capture date. Category switches under **Export new events** in Settings govern eligibility at capture. See the [event schema](event-schema.md).

For a local shared root at `/sdcard/Millstone`, pull one day into a desktop staging directory. Substitute the phone's local date and the selected path.

```sh
adb pull /sdcard/Millstone/outbox/2026-12-07.jsonl ./2026-12-07.jsonl
```

Copy the current day's log as often as needed and leave the source file in place while it can receive writes. Process only complete LF-terminated lines. If a copy ends in an incomplete line, read the file again later. Keep a durable set of imported `event_id` values and deduplicate across every pull, including retries of a batch already written to the phone. Filename, byte offset and timestamp alone are insufficient for deduplication. Archive or remove a closed-day file only after ingest and successful export. Millstone leaves archived dates alone unless there are eligible pending records for that date.

Use a provider that preserves exact filenames and supplies a seekable, synchronizable read/write descriptor. The local Android Files provider is the primary target. A pipe-only provider or rejected seek/write leaves the export pending with an issue code. During append, a desktop reader can observe a partial last line. File sync and the Room checkpoint are separate, and provider-specific persistence beyond the descriptor remains subject to the provider. A folder change directs eligible unexported records to the new root. Previously checkpointed records stay in the old location. [Android file descriptor modes](https://developer.android.com/reference/android/content/ContentResolver#openFileDescriptor(android.net.Uri,%20java.lang.String))
