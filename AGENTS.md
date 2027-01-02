# Media Hub

The hub's server and the TV and Music apps, in one repository. Every AI coding tool starts here (Claude Code reads it
through `CLAUDE.md`). Nothing may depend on one tool, and anything learned goes into these files and git, never only a
chat. This is the map: read it, then the doc for the part you're working on, and `CONVENTIONS.md` (the rules) for the apps.

**This repository is public**: no real addresses, names, rooms, keys or passwords in it, comments, commit messages and
test files included.

## What's here

| Path | What | Doc |
| --- | --- | --- |
| `server/` | **Media Hub**: the server, in Rust | `server/hub.md` |
| `tv/` | **TV app** (`app.tv`): live TV on Android TV boxes, phones and tablets, and movies and shows from the hub (On Demand). Xtream Codes, M3U, HDHomeRun / the hub's antenna; guide, timeshift, its own MPEG-2 decoder | `tv/tv.md` |
| `music/` | **Music app** (`app.music`): phones and tablets. The hub's library, downloads, smart shuffle | `music/music.md` |
| `shared/` (`hubclient`, `platform-ui`, `platform-player`) | **The platform** (package `app.hub`): what both apps share. Hub client, event log, updater, upkeep; Compose parts; playback log | `shared/platform.md` |
| `shared/core/` | **The Rust core** (`media-core`, `libmedia_core.so`): one crate, one mode per app (cargo feature `tv` or `music`). TV: channel lists, guides, timeshift's stream work. Music: the library list | `shared/platform.md` |
| `scripts/` | Install, publish updates, device test (`smoke.sh`), benchmarks | top of each script |
| `scripts/tv-emulator/` | Emulators set up and slowed to match real TV boxes | its `README.md` |

`README.md` is for people installing the hub or building the apps.

## The server

`cargo zigbuild --release --target aarch64-unknown-linux-musl` in `server/`. Deploy only when asked, and raise `version` in
`server/Cargo.toml` for every deploy. Publishing an app never deploys the hub.

## The apps

JDK 17, the Android SDK and NDK (30.0.16248370), CMake, and Rust with the `aarch64-linux-android`, `armv7-linux-androideabi`
and `x86_64-linux-android` targets. Each app's build compiles the Rust core first (`shared/core/rust.gradle.kts`;
`-Pabis=x86_64` builds one processor for an emulator). The SDK path and signing key settings are in the untracked
`local.properties` (both apps read the `signing.*` keys there). No hub is built in: each device saves the hub it uses, or
pairs with one ("Connect to a Media Hub"), so one build serves everyone.

```
./gradlew :tv:assembleRelease      # TV
./gradlew :music:assembleRelease   # Music
scripts/smoke.sh tv                # install on the box emulator, play channels, read the log: PASS/FAIL
scripts/smoke.sh music             # same on the phone emulator
scripts/tv-emulator/start.sh onn-4k-pro-s905x4   # a box's emulator
scripts/publish-update.sh [music]  # every device updates itself from GitHub (committed code only)
```

- Publish a version only when asked. The script tags the commit (`tv-<version>`, `music-<version>`) and puts the finished
  app in this repository's `tv` or `music` release, where installed apps and StreamBox Keeper look.
- Version numbers are the commit count plus 400, so history here is never rewritten or squashed: a lower count would
  make versions that no device takes.
- Both apps are signed with one permanent key. Android refuses updates signed with anything else.
- A change in `shared/` reaches both apps: build both.

## Emulators

- Phone and tablet, shaped like common Galaxys: `livetv_phone` (emulator-5554: 1080x2340 at density 450, 4 GB) and
  `livetv_tablet` (emulator-5560, start with `-port 5560`: 2560x1600 at density 340, 8 GB; apps get 753 dp upright, so
  wide layouts both ways).
- TV boxes: `onn_s905x5m` (emulator-5556) and `onn_s905x4` (emulator-5558). Test box work there, keys and all. What an
  emulator can't do, such as video decoding, is checked on a real box in the background, with nothing shown or played on
  its TV (`scripts/tv-emulator/README.md`).

## Working here

- `git status` and `git log -5` first: others may be working here. Don't touch someone else's uncommitted files.
- Commit your own work with explicit paths and push to `main`. End the message with a line naming the AI and its model.
- Never commit secrets: `local.properties`, signing keys, the hub's `access.json`.
