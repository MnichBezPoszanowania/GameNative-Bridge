<div align="center">

# GameNative Duo

**GameNative with a companion bridge: let a second-screen app follow your PC game live — and press buttons for you.**

<sub>Formerly “GameNative Bridge”. Package id stays `app.gamenative.bridge` (build variant `bridge`), so existing installs, logins and companion apps keep working.</sub>

Built for dual-screen Android handhelds like the AYN Thor: the game runs on the top screen in GameNative, a companion app (tracker, notebook, map, iDroid-style remote) runs on the bottom screen.

[![License](https://img.shields.io/badge/license-GPL%203.0-blue?style=flat-square)](LICENSE)
[![Upstream](https://img.shields.io/badge/based%20on-GameNative-5865F2?style=flat-square&logo=github)](https://github.com/utkarshdalal/GameNative)

</div>

> **This is an unofficial fork** of [GameNative](https://github.com/utkarshdalal/GameNative) by utkarshdalal and contributors. All credit for GameNative itself goes to them. This fork only adds the companion bridge described below. It is not affiliated with or endorsed by the GameNative project, Valve, or any game developer. For GameNative itself (downloads, support, Discord), please use the [upstream project](https://github.com/utkarshdalal/GameNative).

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

### 2. Gamepad macro channel (opt-in)

A companion can press controller buttons for the player — e.g. *open the menu → switch tab → move down twice → confirm* — so one tap on the bottom screen can do a multi-step action in the game.

Safety by design:
- **Per-app approval:** the user allows each companion once via a notification.
- **Only while a game is running**, rate-limited, cancellable, with a done / failed result.
- **Visible indicator** in GameNative whenever a companion sends input.
- Input goes through the same virtual-gamepad path as a real controller. Nothing touches game or Wine processes.
- Not intended for online / competitive play; respect each game's rules.

## Side-by-side install

The `bridge` build variant uses the package name **`app.gamenative.bridge`**, so it installs **next to** the regular GameNative instead of replacing it. Its data is separate, so you sign in to Steam and download games again inside the bridge.

## Building

Same requirements as upstream GameNative (Android SDK, JDK). Build the bridge variant:

```bash
./gradlew assembleBridge
```

On machines with 16 GB RAM, limit Gradle memory in `gradle.properties` (for example `org.gradle.jvmargs=-Xmx6g` and `org.gradle.workers.max=2`).

## For companion developers

- Full API and event format: **[docs/companion-events.md](docs/companion-events.md)**
- Minimal test receiver app: [`tools/companion-test-receiver`](tools/companion-test-receiver)

## Branches

- `companion-events` — the bridge (this README)
- `master` — mirror of upstream GameNative

Updates from upstream are merged into `companion-events` from time to time.

## License

GPL-3.0, same as GameNative. See [LICENSE](LICENSE). If you distribute builds of this fork, you must also make the corresponding source available under the same license.
