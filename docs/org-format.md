# Millstone Org format

## Input and headings

The Stage 03 parser reads caller-supplied UTF-8 bytes in case-sensitive filename order. It accepts LF, CRLF and CR line endings and an optional UTF-8 BOM. Each file gets a SHA-256 fingerprint of its original bytes. Limits are 256 Org files, 2 MiB per file and 16 MiB total. Invalid UTF-8, a duplicate source filename or a size limit violation rejects the snapshot. An empty input is a valid empty snapshot.

Headings start at column one with one or more stars followed by a space or tab. The parser records the source filename, one-based line, depth, nearest ancestor line and ancestor titles. Only leading, uppercase TODO and DONE are recognized as states. Custom state sequences leave those words in the title. Text outside planning and drawers forms the plain description. Comment lines, COMMENT subtrees, directives and block contents are omitted. Blocks include source, example, export, quote and dynamic blocks. An unclosed block hides its contents through end of file and produces a warning.

A heading owns at most one `:PROPERTIES:` drawer. Keys are matched case-insensitively and duplicates are errors. Raw properties retain key spelling and text after the delimiter padding. Known scalar values are trimmed before validation. A heading gets its properties only from its own drawer. Close drawers with `:END:` before the next heading. Other drawers, such as `:LOGBOOK:`, are omitted from the description. [Org property syntax](https://orgmode.org/manual/Property-Syntax.html) · [Org drawers](https://orgmode.org/manual/Drawers.html)

```org
* Personal
** TODO Replace filter
SCHEDULED: <2026-12-07 Mon 09:00 ++1m>
:PROPERTIES:
:ID: 9ad24e8b-dbe0-44b4-bb85-85847f634d41
:MILLSTONE_REMINDER: true
:MILLSTONE_SNOOZE: 5m,15m
:END:
Check the spare filter before starting.
```

## Schedules and validation

Use a line beginning with `SCHEDULED:` and an active timestamp of the form `<YYYY-MM-DD HH:MM>`. A recognized English weekday name or abbreviation can appear before or after the time. Weekday text is informational. The date and 24-hour time must be real, with year 0001–9999 and two-digit hours and minutes. An optional repeater follows the time and optional weekday. Only `+`, `++` and `.+` with an integer 1–10,000 and unit `h`, `d`, `w`, `m` or `y` are recognized.

At most one `SCHEDULED:` clause is allowed per heading. Planning lines may also contain `CLOSED:`, which is omitted with the planning line. Deadline clauses on actionable entries are diagnosed as unsupported. Date-only timestamps, inactive timestamps, ranges, warning cookies, diary expressions and time-zone syntax are invalid scheduling inputs. A script heading with a malformed schedule is rejected.

A schedule, a script declaration, or a TODO/DONE heading with `MILLSTONE_` metadata requires an entry-local UUID in canonical 8-4-4-4-12 form. Hexadecimal digits may use either case. The parser normalizes typed IDs and rejects every heading claiming a duplicate UUID, including claims from invalid headings. Non-actionable headings may omit ID. Errors include the owning filename and line where available. A malformed heading is excluded while other valid headings are returned. Children retain their source ancestry even if an ancestor failed validation.

## Properties

| Property | Accepted values and default |
| --- | --- |
| `ID` | UUID. Required for actionable headings. |
| `MILLSTONE_REMINDER` | Boolean. Default `false`. |
| `MILLSTONE_FULLSCREEN` | Boolean. Default `false`. |
| `MILLSTONE_SOUND` | Relative path below `sounds/` or `default` for the system sound. Default `default`. |
| `MILLSTONE_VIBRATE` | Boolean. Default `true`. |
| `MILLSTONE_SNOOZE` | One to sixteen comma-separated durations, or `none`. Default `5m,15m`. |
| `MILLSTONE_ACKNOWLEDGE` | Boolean. Default `true`. |
| `MILLSTONE_PRIORITY` | `low`, `normal`, `high`. Default `normal`. |
| `MILLSTONE_SCRIPT` | Direct `.lua` filename below `inbox/`. Absent by default. |
| `MILLSTONE_DURATION` | Informational elapsed duration. Absent by default. |
| `MILLSTONE_TIMEOUT` | Elapsed duration or `none`. Default `none`. |
| `MILLSTONE_SOUND_REPEAT` | Boolean. Default `false`. |
| `MILLSTONE_DND_OVERRIDE` | Boolean. Default `false`. |
| `MILLSTONE_ENABLED` | Boolean. Default `true`. |

Only case-insensitive `true` and `false` are booleans. Elapsed durations are positive integers with units `s`, `m` or `h`, up to 365 days in total per value. Script references are single names. Sound paths can use slash-separated nonempty components. Asset references reject absolute paths, dot components, backslashes, colons and control characters. Import checks the referenced assets and warns when a missing sound falls back to the default.

Unknown properties remain in the raw map and have no action semantics. `MILLSTONEv_SOUND` remains an unknown key. Reminder eligibility requires a valid schedule and explicit reminder opt-in. Script eligibility is independent and supports an unscheduled entry when `SCHEDULED:` is absent. DONE and disabled entries remain available for inspection with neither action eligible.

## Recurrence and local time

The calculator receives the original imported schedule, the current occurrence's logical local timestamp, the actual completion instant and a zone. It returns a logical local timestamp and resolved instant. A one-off schedule has no next occurrence.

- `+` adds one interval to the current occurrence's local timestamp, even when the result is overdue. Month and year arithmetic clamps to the last day of shorter months.
- `++` picks the first of one or more whole intervals whose resolved instant is strictly after completion. Exponential and binary search keep work logarithmic in the number of skipped intervals. Monthly and yearly catch-up use the original scheduled day where valid and clamp in shorter months. For example, a January 31 monthly cadence reaches February 28 and then March 31.
- `.+` adds calendar units to the completion date in the supplied zone, using the original scheduled time of day. Hour intervals are elapsed hours from the completion instant.

At a daylight-saving gap, a local timestamp takes the first valid instant after the gap. At an overlap, a scheduled wall time uses its earlier offset. Hourly `.+` keeps its elapsed-time result even when it falls in the later offset of an overlap. The returned logical timestamp remains the occurrence identity input. Stages 04 and 06 use the durable ledger when a computed or explicitly rescheduled local key was already completed. The existing completion stays terminal.

The [Org repeater manual](https://orgmode.org/manual/Repeated-tasks.html) defines single shift, pattern catch-up and completion-relative shift. Local Emacs 30.1 with Org 9.7.11 was also checked in UTC by completing synthetic tasks with fixed completion dates/times. [Reference fixtures](../app/src/test/resources/org/repeater-reference.tsv) record both implementations. For same-day catch-up, Millstone follows the master's time-of-day rule and can pick a later time on the completion day. That Org version can advance to the following day. Its month/year shifts can roll overflow days into the following month. Millstone clamps them as described above.
