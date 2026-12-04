# Tasker and automation

JadOO DSP can be driven from Tasker, or any app that can send a broadcast,
through two intents. Nothing else is exposed.

## Turn the DSP on, off or flip it

| | |
|---|---|
| Action | `com.jadoo.amp.action.POWER` |
| Extra `state` (string) | `on`, `off` or `toggle` (any case, surrounding spaces ignored) |
| Target | Broadcast receiver: package `com.jadoo.amp`, class `com.jadoo.amp.automation.PowerBroadcastReceiver` |

Tasker, Action "Send Intent":

- Action: `com.jadoo.amp.action.POWER`
- Package: `com.jadoo.amp`
- Class: `com.jadoo.amp.automation.PowerBroadcastReceiver`
- Target: Broadcast Receiver
- Extra: `state:on`

Use `state:off` for the off action and `state:toggle` to flip it. An unknown
value is ignored and logged as `PowerBroadcastReceiver`.

## Get a notice when the power changes

JadOO sends a broadcast after every change of the master power, from the app,
the Quick Settings tile or a Tasker command.

- Action: `com.jadoo.amp.action.POWER_CHANGED`
- Extra `enabled` (boolean): `true` after it turned on, `false` after it turned off

In Tasker, add a profile with Event > Intent > Intent Received and set the
action to `com.jadoo.amp.action.POWER_CHANGED`. The extra is a boolean.
Not checked on a device: how Tasker exposes the `enabled` extra to a task. Look at
the event's variables when you set it up.

## Quick Settings tile

Add the "JadOO DSP" tile from the Quick Settings edit screen. Tap turns the
DSP on or off. Long-press opens the app. The tile shows On or Off, and
follows changes made in the app while the shade is open.

If JadOO is not running (after a reboot, before the app has been opened), the
tile shows Off and a tap opens the app. Open the app once after a reboot if
Tasker commands seem to do nothing: a broadcast cannot always start the
service in the background on Android 12 and later.

## Security

The receiver is exported, so any app on the phone can send these commands.
They only switch the master power, and nothing is read back except the
`POWER_CHANGED` broadcast, which carries only the on/off state. Nothing
here changes the sound design. Power goes through the same path as the power
button on the Dashboard.
