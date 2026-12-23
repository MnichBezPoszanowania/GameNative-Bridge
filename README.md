<div align="center">

# GameNative Bridge

**PC games on the top screen of your AYN Thor Max. Their companion app on the bottom one.**

GameNative, tuned for the AYN Thor Max: start a game and its companion (tracker, notebook, map, remote) opens on the second screen, follows the game live and can press buttons for you.

<sub>Not related to the separate project nono5822/GameNativeDuo. This fork was briefly called “GameNative Duo”; the package id has always been `app.gamenative.bridge`.</sub>

[![Device](https://img.shields.io/badge/made%20for-AYN%20Thor%20Max-B14BE4?style=flat-square)](#made-for-the-ayn-thor-max)
[![License](https://img.shields.io/badge/license-GPL%203.0-blue?style=flat-square)](LICENSE)
[![Upstream](https://img.shields.io/badge/based%20on-GameNative-5865F2?style=flat-square&logo=github)](https://github.com/utkarshdalal/GameNative)

</div>

> **This is an unofficial fork** of [GameNative](https://github.com/utkarshdalal/GameNative) by utkarshdalal and contributors. All credit for GameNative itself goes to them. This fork only adds the companion bridge described below. It is not affiliated with or endorsed by the GameNative project, AYN, Valve, or any game developer. For GameNative itself (downloads, support, Discord), please use the [upstream project](https://github.com/utkarshdalal/GameNative).

> **Status:** the first downloadable release is being prepared. Companions opening with their game is new in it and still being tested.

## Made for the AYN Thor Max

This fork is developed and tested on one device, the Thor Max:

| | AYN Thor Max | How the fork uses it |
|---|---|---|
| **Top screen** | 1920×1080, up to 120 Hz | The PC game |
| **Bottom screen** | 1240×1080, 60 Hz, touch | The companion app |
| **Controls** | Built-in gamepad | Always the game's: opening a companion hands input focus back |
| **Chip** | Snapdragon 8 Gen 2 class (reports as QCS8550) | 64-bit ARM build only |
| **Memory and storage** | 16 GB RAM, 1 TB | |
| **System** | Android 13 | |

**Other devices:** the code has no Thor-only lock. Other Thor models and other dual-screen handhelds with Android 10 or newer and a 64-bit ARM chip may work, but they are untested. On a single screen it behaves like regular GameNative, without the automatic companion.

### Quick start on the Thor Max

1. Install GameNative Bridge with Obtainium (see [below](#install-and-update-with-obtainium)).
2. Sign in to Steam and download a game. Data is separate from regular GameNative.
3. Install a companion app that supports that game.
4. Start the game. The companion opens on the bottom screen.

Companion apps are separate and are not included here. To write one, see [For companion developers](#for-companion-developers).

## What it adds

### 1. Live game events for companion apps

GameNative already knows a lot about the running game. The bridge shares that with other apps on the same device — **without inspecting the game itself** (no memory reading, no code injection):

| Event | Where it comes from |
|---|---|
| `game_started` / `game_stopped` | launch / exit of the game session |
| `achievement_unlocked` | Steam achievements GameNative already tracks |
| `stat_changed` | Steam stats the game stores (`SetStat` / `StoreStats`) |
| `save_changed` | the game's Steam Cloud save files |
| `cloud_sync` | result of the cloud download on launch and upload on exit |
| `perf` | FPS, CPU / GPU / battery temperature, battery % |

Companions receive events as a **broadcast** (live) and can read a **ContentProvider** (`/state` snapshot and `/events` history) to catch up.

### 2. Companions open with their game

On a device with a second screen, starting a game opens the companion that declares it on the bottom screen, then returns input focus to the game. See [Opening with the game](docs/companion-events.md#opening-with-the-game).

### 3. Gamepad macro channel (opt-in)

A companion can press controller buttons for the player — e.g. *open the menu → switch tab → move down twice → confirm* — so one tap on the bottom screen can do a multi-step action in the game.

Safety by design:
- **Per-app approval:** the user allows each companion once via a notification.
- **Only while a game is running**, rate-limited, cancellable, with a done / failed result.
- **Visible indicator** in GameNative whenever a companion sends input.
- Input goes through the same virtual-gamepad path as a real controller. Nothing touches game or Wine processes.
- Not intended for online / competitive play; respect each game's rules.

## Side-by-side install

The `bridge` build variant uses the package name **`app.gamenative.bridge`**, so it installs **next to** the regular GameNative instead of replacing it. Its data is separate, so you sign in to Steam and download games again inside the bridge.

## Install and update with Obtainium

Add `https://github.com/MnichBezPoszanowania/GameNative-Bridge` in [Obtainium](https://github.com/ImranR98/Obtainium) and install the latest release.

## Building

Same requirements as upstream GameNative (Android SDK, JDK). Build the bridge variant:

```bash
./gradlew assembleModernBridge
```

On machines with 16 GB RAM, limit Gradle memory in `gradle.properties` (for example `org.gradle.jvmargs=-Xmx6g` and `org.gradle.workers.max=2`).

## For companion developers

- Full API and event format: **[docs/companion-events.md](docs/companion-events.md)**
- Minimal test receiver app: [`tools/companion-test-receiver`](tools/companion-test-receiver)

### Bottom-screen layout tips

- Design for 1240×1080, close to square, not for a phone.
- Keep the companion touch-only. The gamepad belongs to the game.
- Keep text entry rare: the keyboard takes focus away from the game.

## Branches

- `companion-events` — GameNative Bridge for the Thor Max (this README)
- `master` — mirror of upstream GameNative

Updates from upstream are merged into `companion-events` from time to time.

## License

GPL-3.0, same as GameNative. See [LICENSE](LICENSE). If you distribute builds of this fork, you must also make the corresponding source available under the same license.
