# Companion events

GameNative can tell other apps on the same device what the running game is doing, so a
second-screen helper (tracker, notebook, map) can follow along live. Everything comes from
data GameNative already handles; nothing inspects the game itself:

| Event | Source inside GameNative |
|---|---|
| `game_started` / `game_stopped` | launch / exit of the X server session |
| `achievement_unlocked` | Goldberg `achievements.json` watcher, or the headless Steam host's unlock feed |
| `stat_changed` | Goldberg `GSE Saves/<appId>/stats/<name>` files (what the game stored via `SetStat`/`StoreStats`), typed from `steam_settings/stats.json` |
| `save_changed` | the game's Steam Cloud save paths (UFS patterns), polled every 2 s |
| `cloud_sync` | result of the launch download and the exit upload |
| `perf` | FPS, CPU/GPU/battery temperature, battery %, every 10 s |

Rich Presence is not available: under Goldberg it is dropped, and the headless Steam host only
exposes the `connect` key.

## Receiving: broadcast

Declare a receiver for the action in your manifest. GameNative looks up every installed app
that has one and sends each event **explicitly** to that package (so it also reaches apps that
only register the receiver at runtime, as long as the manifest entry exists).

```xml
<receiver android:name=".GameEventsReceiver" android:exported="true">
    <intent-filter>
        <action android:name="app.gamenative.companion.EVENT" />
    </intent-filter>
</receiver>
```

Extras: `json` (String, the event), `type` (String), `seq` (long).

## Receiving: ContentProvider

Authority is `<applicationId>.companion`, so `app.gamenative.companion` for the store build and
`app.gamenative.bridge.companion` for the side-by-side test build. Add both to `<queries>`:

```xml
<queries>
    <provider android:authorities="app.gamenative.companion" />
    <provider android:authorities="app.gamenative.bridge.companion" />
</queries>
```

* `content://<authority>/state`: one row `(seq, json)`, the current snapshot.
* `content://<authority>/events?after=<seq>`: buffered events (last 500) with a larger seq.
* `content://<authority>/saves`: rows `(mtime, json)`, one per Steam Cloud save file of the current or
  last game: `{appId, file, mtime, size}` (`file` is the same short path as in `save_changed`).
* `content://<authority>/save?file=<file>`: `openInputStream` on it gives that save file, read-only.
  Only files listed by `saves` are served, so a companion can read progress even when the game is
  installed in GameNative's private storage.

Use the provider to catch up after your app was started or GameNative restarted; use the
broadcast for live updates. Deduplicate on `(boot, seq)`.

## Opening with the game

On a device with a second screen, GameNative opens the matching companion there when its game
starts, then returns input focus to the game. Declare which games the activity is for, as a
comma-separated list of `<source>:<appId>`:

```xml
<activity android:name=".MainActivity" android:exported="true" android:launchMode="singleTask">
    <meta-data android:name="app.gamenative.companion.games" android:value="STEAM:480" />
    <intent-filter>
        <action android:name="app.gamenative.companion.OPEN" />
        <category android:name="android.intent.category.DEFAULT" />
    </intent-filter>
</activity>
```

## Event format (v1)

```json
{"v":1,"seq":12,"boot":"6f0c…","ts":1766160000000,"type":"achievement_unlocked",
 "appId":480,"name":"Spacewar","store":"STEAM",
 "data":{"name":"ATruth","displayName":"The Truth","icon":"https://…","unlockTime":1766160000}}
```

`data` by type:

* `game_started`: `startedAt`
* `game_stopped`: `reason`, `startedAt`, `playedSec`. Always the last event of a session, also when the
  start failed (`launch_failed`) or was called off (`launch_cancelled`)
* `achievement_unlocked`: `name` (API name), `displayName`, `icon`, `unlockTime` (unix s)
* `stat_changed`: `name`, `type`, `value`, `previous`
* `save_changed`: `files: [{file, mtime, size, created} | {file, deleted:true}]`
  (paths shortened to `C:/users/...` or the game folder)
* `cloud_sync`: `phase` (`launch`/`exit`), `result` (SyncResult name; on exit `Done` only when the saves
  are in the cloud, else `Failed`), on exit also `detail` (SyncResult name or `NotRun`)
* `mod_state`: the data of the game's companion mod (below); empty when the mod stopped answering
* `perf`: `fps`, `cpuTempC`, `gpuTempC`, `batteryTempC`, `batteryPct` (each optional)

`state` JSON: `{v, boot, source, seq, running, game:{appId, containerId, store, name,
startedAt, achievements:[{name, earned, displayName?, unlockTime?}], stats:{name:value},
lastSave, lastSync, perf, mod?}}`.

## Sending input (gamepad macros)

A companion can press controller buttons for the player, e.g. "open the menu, switch tab with RB,
move down twice, confirm". The buttons are merged into Player 1's pad state inside GameNative
(`WinHandler`), the same path a real controller uses; nothing touches the game or Wine processes.

Security model:

* The caller is identified by its uid (`Message.sendingUid`), not by anything it claims.
* The first request from an app shows a GameNative notification "<app> wants to control your
  game" with **Allow** / **Deny**; until the user allows it every request returns `not_allowed`.
* Only while a game is running; one macro at a time; at most 64 steps, 15 s per macro and
  20 macros per minute per app; steps shorter than 30 ms are stretched.
* A toast names the app when it starts sending input (at most every 15 s), and each macro is
  published as a `companion_input` event (`package`, `id`, `label`, `steps`).
* Do not use macros in online modes with anti-cheat or rules against macros (e.g. MGSV FOB).

Bind to `<applicationId>/app.gamenative.companion.CompanionInputService` with a `Messenger`
(add `<package android:name="app.gamenative"/>` / `app.gamenative.bridge` to `<queries>`):

| `what` | request | bundle |
|---|---|---|
| 1 | RUN | `json`: macro |
| 2 | CANCEL | (cancels your running macro) |
| 3 | STATUS | |
| 5 | MOD | `json`: `{id, cmd, arg?, label?}`, a named command for the game's companion mod (below) |
| 4 | FOCUS | gives gamepad focus back to the running game, e.g. after typing in the companion (needs no permission) |

Replies arrive on `msg.replyTo` with `what=100`, bundle `id`, `status`, `error?`.
Status: `started`, then `done` / `cancelled` / `failed`; or immediately `not_allowed`, `no_game`,
`busy`, `rate_limited`; STATUS answers `ready` / `busy` / `no_game` / `not_allowed`.

Macro:

```json
{"id":"supply-1","label":"Supply drop","steps":[
  {"down":"Y","ms":700}, {"up":"Y"},
  {"tap":"RB","ms":100,"gap":150},
  {"tap":"DOWN"}, {"tap":"DOWN"},
  {"tap":"A","ms":120,"gap":200},
  {"wait":300},
  {"tap":"B"}
]}
```

* `tap`: press, hold `ms` (default 100), release, wait `gap` (default 80).
* `down` / `up`: hold or release, then wait `ms` (default 0). Everything still held is released at the end.
* `wait`: milliseconds.
* `stick`: `"L"`/`"R"` with `x`, `y` in -1..1 and `ms`; `{"stick":"L","x":0,"y":0}` re-centres.
* Buttons: `A B X Y LB RB LT RT BACK START L3 R3 UP DOWN LEFT RIGHT` (`DPAD_` prefix accepted).
  A string or an array (chord) is accepted.

## Talking to a mod in the game

If the user installed a mod that supports it, a companion can ask the game to do something by name
instead of pressing buttons, and read live data. The mod opts in by having a folder `gn_companion`
in the game's folder (Steam games only for now). GameNative touches two files there and no others:

* `command.txt`, written by GameNative: one line `<seq>|<name>|<argument>|`. The mod runs it once per
  new `seq`, and ignores what it finds on its first look.
* `state.json`, written by the mod: one JSON object, rewritten at least every 15 s while the game runs.
  `ack: {"seq":"…","ok":true|false,"why":"…"}` answers the last command. Everything else is up to
  the mod and reaches companions as `game.mod` in `state` and as `mod_state` events. Max 64 KB.

A file that is half written or being replaced is not taken for a missing one: companions keep seeing the last
complete state for up to 20 s. Commands are sent one at a time, each after the answer to the one before.

Both files are removed when the game starts. Names and arguments may only contain letters, digits
and `_`. The same **Allow** and the same limit of 20 per minute apply as for macros. MOD answers
`started`, then `done` or `failed` (`error` = the mod's `why`, or `no_answer` after 4 s), or `no_mod`.

Test from adb with the test receiver:

```
adb shell am start -n app.gamenative.eventlog/.MacroActivity --es target app.gamenative.bridge \
  --es json '{"id":"t1","steps":[{"tap":"A"}]}'
adb logcat -s GNEventLog
```
