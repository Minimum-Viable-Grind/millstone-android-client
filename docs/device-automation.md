# Android device automation

Millstone observes Android system signals during its process lifetime. It registers receivers and a default-network callback when the process initializes and unregisters on observation shutdown. Starting observation seeds available state without writing event history. Android can defer broadcasts while the process is cached. An alarm can start a fresh process with fresh baselines. [Android broadcast delivery](https://developer.android.com/develop/background-work/background-tasks/broadcasts)

| Signal | Observation and payload |
| --- | --- |
| Do Not Disturb | Requires user-granted Do Not Disturb access. Grant or revocation sets a new baseline. Once granted, interruption-filter changes report `mode` and whether DND is `enabled`. Millstone reads this policy to respect it during playback. |
| Charging and plug state | Android battery and power broadcasts provide `charging` and `plugged` independently. A full or paused battery can be plugged in without actively charging. Changes in either value produce an event. |
| User present | Android's `ACTION_USER_PRESENT` is recorded while the screen is interactive and the device reports it is unlocked. Repeated broadcasts in the same wake period are deduplicated. Screen-off rearms observation. This signal describes user presence after wake. |
| Default network | Captures Android's default network availability and coarse transport. `available` means the default network advertises internet capability. A captive portal can still block access. VPNs and unrecognized transports are `other`. Network identifiers, SSIDs, addresses and credentials are outside the payload. |

The observer uses the normal `ACCESS_NETWORK_STATE` permission. DND access is configurable in **Settings**, which also shows wallpaper permission and network registration status. An observed transition is committed to Room and delivered through the same dispatcher and export controls as task and reminder events. [Event schema](event-schema.md) · [Default-network callbacks](https://developer.android.com/develop/connectivity/network-ops/reading-network-state) · [DND broadcast access](https://developer.android.com/reference/android/app/NotificationManager#ACTION_INTERRUPTION_FILTER_CHANGED)

## Shared media actions

Lua accepts a relative filename such as `focus.png` or `prompts/timer.wav`. It resolves that name under `wallpapers/` or `sounds/` in the script's selected SAF tree. It validates directory membership, document identity, readability, and size. A duplicate filename, provider failure or missing file returns a stable error code. Absolute paths, URIs and parent traversal raise an argument error.

- **Home wallpaper.** `millstone.device.set_wallpaper(name)` accepts JPEG, PNG and WebP up to 8 MiB, 4,096 pixels on either side and 8,388,608 total pixels. It checks Android's wallpaper capability and setter policy before decoding and submitting the image with `FLAG_SYSTEM`. A positive wallpaper ID is required for success. Device or profile policy can deny wallpaper changes. [Android WallpaperManager](https://developer.android.com/reference/android/app/WallpaperManager)
- **Audio.** `millstone.audio.play(name)` accepts one local audio-only clip up to 4 MiB and 30 seconds. It checks Millstone activity visibility, DND media policy, stream mute and volume, and Android audio focus. Playback ends on completion, visibility loss, focus loss, cancellation or its duration limit. `true` reports a successful playback start. The OS controls whether the clip is audible on the active route. One script clip can play at a time.

Android 17 restricts background playback and focus. API 37 apps generally need a foreground service with while-in-use capability for background audio. The exact-alarm exception applies to alarm audio in an eligible foreground service. Millstone plays short script media clips through the visible activity path and returns `audio_requires_visible_activity` for a background script. Task reminder sounds retain their existing notification and active reminder paths. [Android 17 background audio](https://developer.android.com/about/versions/17/changes/bg-audio) · [Reminder delivery](reminders.md#android-delivery)

Lua can log an expected denial and continue.

```lua
local ok, reason = millstone.audio.play("prompts/timer.wav")
if not ok then millstone.log.warn(reason) end
```

## Verification on a disposable device or profile

1. Grant DND access in Settings, change the system mode, and look for one event per observed filter transition in History and the outbox.
2. Connect and disconnect power, unlock after screen-off, and change the default network. Confirm state changes appear only when delivered to the live observer.
3. Set a known lock wallpaper and use a script to apply a different home wallpaper. Verify both screens. A disposable device or profile allows this check while preserving a personal wallpaper.
4. Play a short clip while Millstone is visible. Leave the activity during playback and verify audio stops. Trigger the same call while the process is in the background and check for `audio_requires_visible_activity`.
