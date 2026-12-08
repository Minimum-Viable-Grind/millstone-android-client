# Millstone task tracking

**Agenda** shows imported schedules, hierarchy, details and local status. For repeating tasks it shows the current local occurrence, which may be later than the date in the source file. **Active task** shows the running session and any paused sessions. **Dashboard** shows the running session and upcoming reminders. **History** shows finished sessions and ledger events, with older records available in batches. Use **Event category** to filter the event list. Task titles and script filenames appear where the ledger captured them.

## Actions

| Action | Local change |
| --- | --- |
| Start | Opens a new session and its first running interval for an open occurrence. |
| Pause | Closes the current interval and keeps the session available for resumption. |
| Resume | Opens another running interval in the same paused session. |
| Stop | Finishes the session and leaves the occurrence open. Starting it again creates a new session. |
| Complete | Finishes any live session, records local completion, cancels pending reminder and script alarms, and advances a repeating occurrence when applicable. Completing directly from Agenda without a session creates only a completion record and event. |

Start and Resume pause any other running session in the same database transaction and record the automatic pause before the start or resume event. Several sessions can be paused. Stopping or completing the running session leaves other sessions paused. Room serializes actions with imports and enforces one running session across the app, one live session per occurrence and one open interval per session.

**Start** on a task reminder acknowledges that reminder attempt and starts or resumes the task in one transaction. If its session is already running, **Open active task** acknowledges the attempt and opens the existing session. The explicit **Acknowledge** button only closes the reminder. Start rejects expired, queued, resolved and superseded attempts. The lock-screen surface maintains reminder redaction.

## Time

Session and interval timestamps use UTC wall time. An open interval also stores elapsed realtime and the boot count when available. Within the same identified boot, elapsed realtime counts time spent while the app is closed, the screen is locked or the device is asleep. Wall-clock edits during that boot can change the audit timestamp while leaving tracked time intact.

If the boot count changes, is unavailable, or elapsed realtime goes backward, Millstone uses the nonnegative wall-time difference from the interval start. This elapsed time is marked estimated, including after the interval closes. Paused periods contribute no duration. A running display derives from the persisted intervals and a fresh clock reading. Only the visible UI refreshes the display periodically.

Expected duration is informational. A session snapshots the title and expected duration at Start. Exceeding the expected duration leaves the task state and its schedules alone.

## Completion and reimport

Complete commits the occurrence, session ending, event, cursor and desired alarm changes together. Each occurrence can be completed once. One successor is opened from the separate imported repeater, using the rules in [Org format](org-format.md). If reminders are enabled, an overdue successor enters the normal reminder queue after commit. If the calculation lands on a completed local timestamp, Millstone steps through the repeater to find an available key, with a search bounded by the task's existing ledger. If the next time exceeds the supported date range, the completed occurrence remains terminal.

An unchanged imported schedule retains the local cursor and any terminal occurrence. If the desktop explicitly changes a schedule or repeater to a previously completed local time, that occurrence stays completed and its reminders and scripts stay resolved. A newly imported schedule with a different occurrence key can be actionable. Pending alarm changes use the same stable IDs and generations as import reconciliation.

Removing or disabling an entry archives its open occurrence and cancels pending actions. A running archived session can be paused, stopped or completed. A paused archived session can be stopped or completed. Completing an archived session records its history without advancing the archived schedule. Millstone performs these changes in local storage and leaves Org files read-only.
