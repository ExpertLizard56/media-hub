# The platform: what every app shares

Three Android library modules under package `app.hub`, used by both apps (Oct 11: one platform;
the Music app will run on the Onn boxes too). Composition, not inheritance: each app builds what it
needs from these and passes in what differs (log tag, update path, APK name, version, event names).

| Module | Package | Holds |
| --- | --- | --- |
| `hubclient` | `app.hub` | `Hub` (reaching the hub at home or away), `diagnostics/` (`EventLog`, `DeviceReport`, `DiagnosticsUploader`), `update/` (`Updater`, `UpdateInstallReceiver`; the install permissions and receiver come from its manifest), `lifecycle/AppUpkeep`, `net/NetworkWatch`, `store/SafeFile`, `text/SearchText`, `image/HubImageLoader` |
| `platform-ui` | `app.hub.ui` | Compose parts both apps draw with: input, tokens, focus, notices, the Update button, `Rail`, `MediaRow`, move mode, art and placeholders |
| `platform-player` | `app.hub.player` | `ByteCounter` and `PlaybackLog` (Media3): the playback log's shared measuring; each app keeps its own player and event names |

Rules:

- Anything a second app needs goes here, not into a copy (CONVENTIONS: no second way to do something).
- Something used by one app only stays in that app until the second one needs it.
- A change here is a change to both apps: build both (`./gradlew :tv:assembleRelease :music:assembleRelease`) before committing.
- Keep each part's notes below current in the same commit.

## core (Rust)

`shared/core` (crate `media-core`, `libmedia_core.so`), Dec 20: the work with no screen in it, in Rust,
one crate built in modes. Each app builds it with only its own cargo
feature (`tv`, `music`), so neither carries the other's code; `rust.gradle.kts` (applied by both apps)
runs cargo with the NDK's compilers before each build, into `~/.cargo-target/media-core-<mode>`.

- Kotlin calls it through each app's `core/Native.kt` (`app.tv.core`, `app.music.core`); the Rust side of
  each is `src/android/<mode>.rs`. Lists come back as text records, a line each, tab-separated, the
  first field the kind (`src/out.rs`); `app.hub.text.CoreRecords` reads them. A failure is an `IOException`.
- `tv`: `m3u.rs`, `xmltv.rs` (read as it downloads), `xtream.rs`, `tuner.rs` (the hub's antenna and an
  HDHomeRun directly), `ts.rs` (timeshift: packets, keyframe index, rejoining after a reconnect).
- `music`: `music.rs` (the hub's library.json and the copy saved on the phone, one pass each).
- The hub's load: the Media Hub is Rust too and near idle (24 CPU-seconds in 17 hours, 75 MB, Dec 20);
  its one heavy job for the apps, a waveform per song, is made once per song with ffmpeg. Making them on
  phones would mean downloading each song again, so it stays on the hub.

## hubclient

- `app.hub.store.SafeFile`: a file of the app's own state, written whole (temp + rename) or not at
  all, read as null (logged) when missing or damaged; `writeLater` saves on one shared thread in order.
- `app.hub.net.NetworkWatch`: `start(context)` once; `onUp { }` runs when the network comes up and
  works (the not-working to working edge only); logs `network_up`.
- `app.hub.text.SearchText`: `fold` (lower case, accents off, punctuation as spaces, dots between
  digits kept for "3.1"), `sortKey` ("The " ignored), `words`, `matches` (every word starts a word).
- `app.hub.HubSettings` (Nov 9): which hub, saved on the device: `pair(http, address, installCode)` joins
  anyone's hub (hub `/pair/`), `forget()` stops using it, `relaunch()` restarts the app so the new hub is used.
  Apps build their `Hub` from it once at start. No hub is built into either app any more (Nov 13): there is one
  public build for everyone, and `hub.*` in local.properties is not read.
  Where a person connects: the TV app's Settings, Sources, Media Hub (`HubPanel`); the Music app opens on
  `ConnectHubScreen` while it has none. Tested Nov 9 on emulator-5556: a Music build paired with the Pi's hub and
  loaded the library; a TV build saved a hub built in at the time on first start.
- `app.hub.image.HubImageLoader.create(context, { http })`: Coil over the app's OkHttp (works away).
- `app.hub.update.Updater`: the hub's update file (`{"versionCode", "versionName", "apk", "sha256"}`) is
  read into `Updater.UpdateInfo`, the one place its fields are named; anything that isn't one (a field
  missing, an error page, a file mid-write) is an `IllegalArgumentException` logged as
  `update_check_failed` and retried on the next look, never a crash.

Step 2 (Oct 11): `app.hub.lifecycle.AppUpkeep(scope, updater, diagnostics)`: `start()`, `onForeground()`,
`onBackground(busy, beforeInstall)`, `networkUp()`, `installUpdate(onNeedsPermission, onInstalling)`,
`updateReady`. One schedule for both apps: first update look 10 s after start, every 12 h, on return after
5 min, a failed look retried every minute 5 times and on network up; log upload after 1 min, every 30 min
and on leave. Leaving the app sends the log first (up to 5 s), then installs a waiting update silently if
it can and the app isn't busy (Music: playing; logged `update_install_deferred`). A developer device
(`Updater.developer`: its diagnostics id is in the hub's `updates/developers.json`) looks every 30 s while
open and installs at once when not busy (`update_install_developer`); `start(busy, beforeInstall)`.

## platform-ui

Foundation and `BasicText` only, with our own colours: neither Material library comes along. Every part
works with a remote (the Onn boxes) and a finger. One line per part: what it's for, and who uses it.

- `Input.kt`: `LocalInput` (REMOTE or TOUCH, `inputOf(configuration)`) and `LocalUpright` (a touch screen
  held upright). Both apps provide them at the top.
- `Tokens.kt`: `Tokens` / `LocalTokens`, the colours and text sizes by purpose (card, raised, focused,
  accent, update green...). Each app provides its own (`TvTokens`, `MusicTokens`).
- `Focus.kt`: `requestFocusWhenReady` (retries over frames after a screen change), `HeadedRow` (a heading
  scrolls into view with its first row), `Modifier.selectKeys` (Select and Select held),
  `isSelect` and `Modifier.onKeyDown`,
  `ignoreHeldSelect` (a held Select doesn't press the next screen). TV.
- `FocusRing.kt`: `focusRing` / `remoteRing`, a ring over pictures and icon buttons where a fill would
  hide them, read at draw time, so moving it recomposes nothing. Both.
- `Notices.kt`: `Notices` (kept by the view model: one at a time, a short queue, or `replace`) and
  `NoticeBar`. Both.
- `UpdateButton.kt`: the green Update pill (`AppUpkeep.updateReady`). Music; TV shows it as a `Rail`
  action instead.
- `Rail.kt`, `RailTouch.kt`: `Rail(actions, items, current, ...)`, the way round an app: actions pinned
  on top, places under headings that scroll. With a remote it's the side rail; on touch, `TouchStyle`
  CHIPS, GROUPED_CHIPS (TV's bar, one row from 560 dp wide, else two; a switch between the groups, then the open group's places; a group whose one item has its name is only on the switch), BOTTOM_BAR or SIDE. Both.
- `MediaRow.kt`: one list row (picture, title, second line, trailing badges; `onMore`'s ⋮ on touch), one
  accessibility node, fixed height per input (`mediaRowHeight`). Music; TV's guide rows stay its own.
- `MoveMode.kt`: `Modifier.moveKeys` (Up and Down move, Select, Left or Right put it down). TV (Reorder), Music (the queue).
- Used by one app, so kept in it (Dec 23): TV's `ui/Scroll.kt` (`QuickScroll`, `WholeRowScroll`),
  `ui/Highlight.kt` and `ui/Back.kt` (`BackSteps`); Music's `ui/MoveDrag.kt` (dragging a queue row by its
  handle). If the other app needs one, move it here rather than copying it.
- `Art.kt`: `HubImage` (a picture through the app's image loader, placeholder while loading or missing)
  and `PlaceholderArt` (a gradient from the name and its initials). Music.

## platform-player

`ByteCounter(total, networkOnly = true)` is a Media3 TransferListener counting the bytes a stream brings
in (`networkOnly = false` counts file reads too: the Music app sets it on its `DefaultDataSource`, so a
downloaded song has a data rate).
`PlaybackLog(player, bytes, subjectKey, healthEveryMs = 60_000, healthFields, healthFieldsAfter)` is an
AnalyticsListener: `begin(subject, source)` / `end()` returns the counts (stalls, stall ms, audio
underruns, dropped frames, decoders, kbps); `stallStarted` / `stallEnded` / `stallCancelled` (the app
decides what a stall is) log `buffer_underrun`; it logs `audio_underrun`, `audio_sink_error`,
`dropped_frames` and `playback_health` under the app's own `subjectKey`. `holdHealth()` /
`resumeHealth()` pause the health line (Music logs it only while a song plays; TV never holds it).
Both apps use it: TV (`"channel"`, Oct 30) and Music (`"track"`, `player/PlaybackDiagnostics`, Oct 30:
health fields `source`, then `buffered_ms`, `stalls`, `audio_underruns`, `position_s`; a stall starts
when a started song buffers with play on). Each keeps its own event names (`channel_session`,
`track_session`).
