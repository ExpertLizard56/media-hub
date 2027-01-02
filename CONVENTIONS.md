# Conventions

The rules for every app and module in this repo. Start at `AGENTS.md` (the map); the details of each
part are in its own folder (`tv/tv.md`, `music/music.md`, `shared/platform.md`, `server/hub.md`). There is no memory between sessions: the repo is the memory.

## The one rule

Every source is translated into the app's own data shapes the moment it arrives. Nothing downstream
ever sees an Xtream response, an M3U line, an XMLTV element or a hub JSON field: the TV app works in
`Channel` and `Programme`, the Music app in `Track`.

## Layering

- A source module (`source/<provider>`) never returns a raw API type, only the app's own types.
- The UI never imports anything from a source module. It talks to the repository only.
- Network calls happen in source modules. The exceptions, all named: the hub client, updates and the
  log upload (`hubclient`), the login hand-over, and images (channel logos, covers) through Coil.
- Media3 imports appear in the player package (and `platform-player`) only.
- Merge, numbering, grouping, filtering and search live in the repository. Not in the UI, not in a source.
- No logic in Composables beyond layout and focus.

## Adding a source

Implement the app's source interface (`ContentSource` in TV, `MusicSource` in Music). Do not add a
branch to existing code to accommodate it. If a new source needs the repository changed, the canonical
model was wrong: fix the model instead.

## Where code goes

- Each part stays in its folder: `tv/`, `music/`, and `shared/` for what both apps use; the hub is a
  repo of its own, not a folder here.
- Both apps use the same packages, by job: `source` (where content comes from), `repository` (putting
  it together), `model` (the data), `player`, `download` (Music), `ui` (screens), `settings`, `hub`
  (TV: talking to the hub), `diagnostics` (TV). New code goes in the package of its job; a new package only
  for a new kind of job, named the same in both apps.
- One file, one thing: a screen, a source, a player. A file past ~600 lines is split by what's in it
  (a screen's rows and dialogs into their own files), in its own commit, without changing behaviour.
- Leave nothing behind: dead code, commented-out code, unused files and helper scripts are deleted, not
  kept "just in case" (git has them).

## Naming

- Source modules: `<Provider>Source` (`XtreamSource`, `AntennaSource`, `HubLibrarySource`).
- Canonical types stay unqualified: `Channel`, not `IptvChannel`.
- Source-specific types carry the source: `XtreamStreamResponse`.
- Words on screen name things by what they are, never by anyone's own setup (TV: "Xtream Codes", not
  "the provider"): the apps are for anyone to hook up their own things.

## What not to do

- No second way to do something that already exists: search first, reuse it. Code a second app needs
  goes into the platform modules (`shared/platform.md`), never into a copy.
- No new dependency without saying why in the commit message.
- No silent catch blocks; a swallowed error is a bug nobody can see.
- No credentials in the repo, not even temporarily. Logins are entered on the device and stored there, and
  so is the hub a device pairs with (no build carries one); only the signing settings are in the untracked
  `local.properties` (its `hub.key` stays there for `publish-update.sh`'s check that none leaks into a build).
- No publishing (`scripts/publish-update.sh`) of code that isn't committed: an app's version is the
  commit count (plus a fixed start, `build.gradle.kts`). A hub change bumps `version` in `server/Cargo.toml`.

## Testing

- No unit tests or checkers in this repo (Dec 19).
- On a device: `scripts/smoke.sh tv|music` (see Testing on a device).

## Instrumentation

Logging goes in as features are built, never retrofitted. Events are structured (`EventLog.event(name,
"field" to value)`, never printf strings) and go to logcat and a rotating file that's sent to the hub.

- Every channel or song start logs what was asked for, its source, time to first frame or sound (ms)
  and the decoder.
- Every stream error logs its source and whether recovery succeeded; stalls log their duration.
- A new feature's important moments get events, so a problem can be found from the log alone.

## Diagnostics

- Read the app's own log file, or the hub's copy, before anything else (Testing on a device).
- Logcat always filtered to the app's tag (`TV`, `Music`) with a line cap. Never raw.
- Screenshots only when the question is visual (layout, focus, rendering), never as a did-it-work check.
- Read the module these docs point at rather than searching the tree.

## Session routine

1. Read `AGENTS.md`, this file, and the doc for the part you're working on (`tv/tv.md`,
   `music/music.md`, `shared/platform.md`).
2. Run `scripts/smoke.sh tv` (and `scripts/smoke.sh music` when the Music app changed). Look into
   anything it lists, and fix what looks wrong whether or not anyone reported it.
3. Do the session's work. Every session ends with an installable APK (or a deployed hub).
4. In the same commit as the change: update the doc section it touches (docs describe how things are
   now; history is git's).
5. Commit before starting the next thing, with explicit paths (never `git add -A`: other sessions
   share this checkout and commit straight to `main`; don't switch branches under them).

## Testing on a device

**Where to test.** People watch the TV boxes, so:
- TV-box work is tested on the box emulators, one per Onn model, slowed to the real box's speed
  (`scripts/tv-emulator/README.md`: `start.sh <profile>`, then adb, keys and all). Phones and tablets on
  ordinary Android emulators (AGENTS.md).
- A real box only for what the emulators can't do (decoding picture and sound on the box's own chips:
  `scripts/tv-emulator/decodecheck.sh`), and never while someone is watching. A key on a box makes it take
  its TV's input (HDMI-CEC) and can turn the TV on.

- `scripts/smoke.sh tv|music [device]`: the routine's check in one command (usage at the top of the
  script; `INSTALL=0`, `DWELL`, `CHANNELS`, `SONGS`, `KEEP_LOG`, `REPLAY`, `FORCE` change what it does).
  Prefer it to driving the app key by key; add to it rather than writing one-off key sequences.
- Both apps take a `play` extra, so scripts tune a given channel or song without walking the screens:
  `adb shell am start -n app.tv/.ui.MainActivity --es play 3.1` (a channel number, or part of a name),
  `adb shell am start -n app.music/.ui.MainActivity --es play "'some words'"` (`*` shuffles the whole
  library). Each logs `play_requested` with what it matched (`channel=null` / `tracks=0` if nothing).
- Music's controls without the screen: `adb shell cmd media_session dispatch play|pause|next|previous`;
  `dumpsys media_session` says whether it's playing.
- Read the app's own log file for a run, not logcat (it's complete and timestamped):
  `adb shell cat /sdcard/Android/data/<app.tv|app.music>/files/logs/events.log`.
- Speed: `scripts/zapbench.sh` (channel changes), `scrollbench2.sh` and `scrolltrace.sh` (scrolling).
- Before sending keys, the device awake and the app in front (`dumpsys power` mWakefulness=Awake,
  `dumpsys window` mCurrentFocus); smoke.sh checks both. If something else is
  driving the device, stop rather than fight it.
- Always install the release build: debug Compose is several times slower on the Onn boxes.
