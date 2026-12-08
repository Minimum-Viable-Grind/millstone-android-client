# Millstone reminders

## Queue and actions

The Dashboard lists upcoming persisted reminders and the running task. While Millstone is open, the current reminder opens in the app. **Start** acknowledges a task reminder and starts or resumes its session. **Acknowledge** closes it without changing task state. A configured snooze option starts a later delivery attempt for the same reminder. **Dismiss** is offered for reminders with acknowledgment disabled. Back leaves a required reminder pending. Home, Android navigation, the keyguard and emergency access remain available. See [task tracking](task-tracking.md).

Millstone queues due reminders by priority, effective due time and stable ID. An active presentation stays in place until acknowledged, snoozed, dismissed, timed out or cancelled. The timeout begins when the app renders the reminder or Android confirms the notification was posted. A reminder queued because presentation is unavailable has no running timeout. Swiping away a notification leaves its reminder state alone. Reopening Millstone restores the pending reminder.

Room commits the trigger event with each new queued attempt, and commits acknowledgment, snooze, dismissal or timeout events with their state changes. Original scheduled time, effective due time, attempt and event capture time are recorded. On cold launcher startup, Millstone first tries the selected-folder import, then processes overdue reminders and restores future alarms from durable state.

## Android delivery

- **Exact alarms.** Settings opens Android's special access screen. Millstone uses one-shot exact alarms when allowed and inexact alarms otherwise. Android can batch inexact alarms, especially in Doze. Both paths use explicit immutable pending intents. Reminder ID and alarm generation checks reject stale deliveries. The foreground also refreshes at due times and timeout deadlines.
- **Notifications and full screen.** Grant notifications from Settings. A high-importance channel and full-screen access permit a full-screen request. Android chooses the presentation based on device state and channel settings. A notification tap opens the same reminder attempt. The reminder panel shows a generic title while Android keyguard is showing, including swipe-only lock screens, or the current profile requires authentication. The activity keeps the screen awake only during the active full-screen reminder. [Android full-screen intent restrictions](https://developer.android.com/about/versions/14/behavior-changes-14#secure-fsi) · [Android keyguard states](https://developer.android.com/reference/android/app/KeyguardManager)
- **Sound and vibration.** A new foreground presentation uses its chosen sound or the system alarm sound, with audio focus and a finite vibration if requested. Repeating sound lasts only while that foreground presentation is active. Leaving the presentation stops app playback. Notification-first delivery uses the channel's system alarm sound and vibration settings, and opening its panel avoids a second app audio alert. Notification channels are stable and user-controlled. [Android 17 audio hardening](https://developer.android.com/about/versions/17/changes/bg-audio)
- **Do Not Disturb.** An opted-in reminder can use a permitted notification channel after notification policy access is granted. Channel overrides remain under Android and user control. In-app playback respects the interruption filter. Millstone leaves the global DND setting alone.

Open Millstone after a reboot to restore alarms. Ordinary closed-process alarm delivery is best effort, and a force-stopped app may need a manual launch. Scheduled Lua scripts use the same one-shot alarm infrastructure and a separate occurrence claim. See the [automation lifecycle](lua-api.md#lifecycle).

## Verification checklist

1. With exact alarms off, check the inexact status in Settings. Grant access and check that exact status returns. Confirm the version of Android and the device's real delay before evaluating timing.
2. Import an overdue item with a timeout while notifications are denied and Millstone is backgrounded. Open Millstone, check that the reminder appears, and wait for the timeout or acknowledge it.
3. With notifications allowed and full-screen access denied, check that a full-screen request yields a normal notification. Tap it and verify the matching item. Repeat with access granted and the device locked.
4. Use a known local sound and vibration setting on an unlocked foreground reminder. Test snooze, acknowledgment, optional dismissal and Home. Check that sound and vibration stop after the active presentation leaves the screen.
5. Import a replacement that removes a future reminder. Verify that the obsolete delivery is cancelled and that the local history remains available to the app.
