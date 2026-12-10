# Joy-Con 2 support (personal patch)

Nintendo Switch 2 controllers as a gamepad inside a running game, with no helper app and no Shizuku.
This is a patch kept on the `joycon2` branch, on top of GameNative's `master`.

## How it works

Android can't pair these controllers from its Bluetooth settings: they speak Nintendo's own protocol over
Bluetooth LE. While a game runs, `JoyCon2Session` scans for a controller with SYNC held, connects to it
directly and writes its input into the game's virtual XInput pad through
`WinHandler.sendVirtualGamepadState`, the same path the Steam Controller driver uses. A left and a right
Joy-Con 2 are two Bluetooth devices and become one gamepad.

The protocol values come from [JoeGeC/joycon2android](https://github.com/JoeGeC/joycon2android) (GPL-3.0),
`docs/protocol.md`.

## Using it

1. Settings > Interface > turn on **Joy-Con 2 / Switch 2 Pro Controller** and allow the permissions.
2. Start a game.
3. Hold the SYNC button on each Joy-Con 2 until its player light stays on. Each one clicks when it connects.

SYNC has to be held each session. A button press only wakes a controller towards the console it is synced
to, and Android cannot connect as that console.

The legacy build targets Android 9, so Android only gives it scan results with the Location permission and
with Location turned on. The modern build needs neither.

## What is mapped

| Joy-Con 2 | Xbox pad |
|---|---|
| B (bottom), A (right), Y (left), X (top) | A, B, X, Y (by position) |
| L, R | LB, RB |
| ZL, ZR | LT, RT (full press) |
| −, + | Back, Start |
| Stick clicks | L3, R3 |
| D-pad, both sticks | D-pad, both sticks |

Not mapped yet: Home, Capture, C, SL, SR, rumble, gyro, the mouse sensor.

## The patch

New files, which GameNative updates never touch:

- `app/src/main/java/app/gamenative/joycon2/`
- `app/src/test/java/app/gamenative/joycon2/`
- `app/src/main/res/values/joycon2_strings.xml`
- `app/src/dm/res/values/strings.xml` (the app's name)
- `.github/workflows/joycon2-build.yml`
- `docs/joycon2.md`

Edits to GameNative's own files, the only places an update can conflict:

| File | Edit |
|---|---|
| `app/src/main/AndroidManifest.xml` | `BLUETOOTH_SCAN` permission |
| `app/src/legacy/AndroidManifest.xml` | location permissions for the legacy build |
| `app/src/main/java/app/gamenative/ui/screen/xserver/XServerScreen.kt` | `JoyCon2Session.start(...)` at game launch, `JoyCon2Session.stop()` on leaving |
| `app/src/main/java/app/gamenative/ui/screen/settings/SettingsGroupInterface.kt` | `JoyCon2SettingsItems()` |
| `app/build.gradle.kts` | the `dm` build type (app ID `app.gamenative.dm`) |
| `ubuntufs/build.gradle.kts` | the matching `dm` build type |

## Updating to a new GameNative

```sh
git fetch upstream
git switch master && git merge upstream/master && git push origin master
git switch joycon2 && git rebase master && git push --force-with-lease origin joycon2
```

Pushing `joycon2` builds an APK (workflow **Joy-Con 2 Build**) and publishes it as a prerelease.

The build is its own app, `app.gamenative.dm`, signed with the key in the fork's `DEV_KEYSTORE_B64` secret.
Game downloads belong to that app ID, and Android only updates an app in place when the key matches, so
neither may ever change.

## Troubleshooting

Settings > Interface > **Share Joy-Con 2 log** sends what happened in the last game session.
