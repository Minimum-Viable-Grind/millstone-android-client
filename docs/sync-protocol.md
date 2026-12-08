# Millstone file synchronization

## First run

Install the debug APK and open Millstone on the authorized Android device. Put the shared root in a local folder such as `/sdcard/Millstone`. In Millstone, open **Settings**, choose **Choose folder**, browse to that folder in the system picker, and confirm read/write access. Choose the Millstone folder itself. Android restricts selection of certain storage roots. [Storage Access Framework](https://developer.android.com/training/data-storage/shared/documents-files#grant-access-directory)

```sh
adb shell mkdir -p /sdcard/Millstone/inbox
adb push examples/inbox/tasks.org /sdcard/Millstone/inbox/tasks.org
```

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

The receiver releases its broadcast token after eight seconds at most. The process-scoped import has a 20-second staging limit with interruptible storage I/O. Android can terminate the process after the broadcast. The next initialization marks a leftover running row as failed with `interrupted`. Providers can block or return incomplete listings. A successful import requires a complete listing and a committed transaction.

## Snapshot behavior

- The app enumerates direct lowercase `.org` and `.lua` files in filename order. It checks available size and modification metadata and re-enumerates the inbox before commit. Org bounds are in the [format guide](org-format.md). Lua sources have a 256 KiB per-file limit, an 8 MiB total limit and a 256-file limit. The provider directory limit is 2,048 entries.
- Missing or unreadable roots, incomplete listings, file read failures, changed transfer metadata and invalid UTF-8 fail an import and preserve the last good snapshot. A complete, empty inbox deliberately clears imported definitions. A stable, syntactically valid partial transfer can look like an intentional snapshot, so the desktop should finish transfers before requesting import.
- Invalid headings and duplicate IDs produce file/line diagnostics while valid headings are imported. A missing sound falls back to the default and adds a warning. A missing script adds an error and suppresses script scheduling while retaining a valid reminder. Lua source files are fingerprinted as bytes. Script execution belongs to Stage 08.
- Snapshot replacement and local reconciliation share the completion transaction. Unchanged schedules preserve local advancement and existing reminder attempts. Desktop schedule edits select the new logical occurrence. An exact match to a completed occurrence preserves its completed state.
- Removing or disabling a task archives its open occurrence, preserves sessions and history, and records cancellation for pending reminders and desired alarms. Re-enabling a cancelled reminder for an open occurrence starts a new attempt. Stale script subscriptions are removed. The [alarm engine](reminders.md) applies desired schedule and cancellation records after the import commits. Committed event and script data provide the inputs for later export and automation.

Source files, prior outbox files, local sessions and history, user settings and script storage remain under their respective owners. Stage 07 adds JSONL export and the desktop pull instructions.
