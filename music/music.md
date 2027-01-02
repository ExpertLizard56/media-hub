# Music app (`music/`, package `app.music`)

Current state, not history: when you change how something works, change its section here in the same
commit. Rules for every app are in `CONVENTIONS.md`; the hub's side (the library, small copies,
waveforms, getting new music) is `server/hub.md`; the shared modules are
`shared/platform.md`.

Contents: [Overview](#overview) · [Library and sources](#library-and-sources) ·
[Getting new music](#getting-new-music) · [Screens](#screens) · [The player](#the-player) ·
[Playback and queue](#playback-and-queue) · [Downloads](#downloads) ·
[Shuffle and history](#shuffle-and-history) · [Logging](#logging) · [Updates and the hub](#updates-and-the-hub) ·
[Against Navidrome](#against-navidrome) · [Build, test, ship](#build-test-ship)

## Overview

A music streaming and download app (Oct 11): phone and tablet first, Spotify-like, the music
on the Media Hub; TV boxes with the remote later (much of it already works there). It's measured
against Navidrome, another music server, kept as a yardstick: "just as good, if not better, and just as
lean, if not leaner" (Oct 11; how it's compared: [Against Navidrome](#against-navidrome)).

Compose Material 3. Same layering as the TV app: sources become `model/Track` on arrival
(`source/hub/HubLibraryParser`); grouping and search live in `repository/LibraryIndex`; Media3 only in
`player/`; the screens read one `ui/AppViewModel` (navigation, playing, your music, getting music,
updates) and the container `MusicApp.AppContainer` wires the parts.

| Package | Holds |
| --- | --- |
| `model/` | `Track`, `MusicSource` |
| `source/hub/` | the hub's library (`HubLibrarySource`, `HubLibraryParser`), waveforms (`HubWaveforms`), getting new music (`HubFetches`) |
| `repository/` | `LibraryRepository` (loads, caches), `LibraryIndex` (albums, artists, search), `TrackCache`, `SmartShuffle` |
| `settings/` | `CollectionStore` (playlists, likes, recently played), `ListeningHistory` |
| `player/` | `PlaybackService`, `PlayerConnection`, `QueueMemory`, `PlaybackDiagnostics` |
| `download/` | `DownloadStore` |
| `ui/` | `MainActivity`, `AppViewModel`, `Tabs` (Home, Search, Your Library), `Details`, `NowPlaying`, `CubeFace`, `GetMusic`, `Components`, `Artwork`, `Theme` |

## Library and sources

- All music is the hub's library (`server/src/music/`): `/share/media-hub/music`, described by each
  file's tags, else its folders and name (`Artist/Album/03 - Title`). `HubLibrarySource` fetches
  `/music/library.json` (gzipped); `HubLibraryParser` has the shared Rust core read it (`shared/core/src/music.rs`, one pass; the saved copy too) field by field, so an odd field costs
  that field, not the library. Track ids are `hub:<id>`.
- `LibraryRepository` shows the copy saved on the phone at once, then refreshes from the hub (pull to
  refresh too); `LibraryIndex` builds albums (by album artist), artists, "recently added" and search
  text once per load. Search (`app.hub.text.SearchText`) ignores case, accents and punctuation; every
  word must start a word in the title, artist or album. `LibraryScaleTest` keeps it quick at 20,000
  songs.
- Remove from library (Dec 31): a song's ⋮ menu, or the ⋮ on an album's page. Asked first (`RemoveDialog`),
  then `POST /music/remove`: the hub deletes the files for everyone. After that this device forgets them
  (`AppViewModel.forgetRemoved`): the queue (the playing song too), downloads, playlists, Liked Songs, and
  pages with nothing left. A single song removed from an album stays on the album's page as a greyed-out
  row (`RemovedSong`, `RemovedRow`): not a `Track`, so it can't be played, searched or counted. The hub lists
  these for every device; it goes when the song is got again or the album's last song is removed. Other devices just stop listing them; downloads they had stay on them.
  If the hub's answer gets lost, the library is loaded again and what's missing from it counts as removed.
- Songs without a cover get a coloured tile with their initials (`ui/Artwork.kt` over the kit's
  `HubImage`).
- Away from home (`Hub.away`) every song streams as its small copy when it has one (`?quality=mobile`);
  at home, the original.

## Getting new music

Search (Oct 13: Usenet through the TorBox downloader, NZBgeek as the indexer; then "start with
some sort of identification", so search is by what an album is, not Usenet's file names):

- One search box: the Search tab lists your library's artists, albums and songs, and under them
  "Get new music": the first 5 albums for the same words from the hub's `/music/lookup` (asked 0.7 s
  after typing stops, 3 letters at least), "See all" for the rest. Albums as MusicBrainz knows them,
  with covers (`/music/cover/{id}`); one the library already has says "In your library". The
  "Get new music" Browse tile opens `GetMusicScreen` (`ui/GetMusic.kt`): its own box, the full list
  under the hub's headings (Top result, Albums, EPs, Live albums, Compilations, Other releases, More;
  a heading over 8 shows 6 and "Show all N", except Albums), and what's being got. A row says Live,
  Compilation… in place of Album for those.
- An album's page (`OnlineAlbumScreen`, `/music/album/{id}`) shows its cover, track list with lengths,
  a tick on songs already in the library, and one Get button with the copy the hub chose ("FLAC • 298
  MB"); other matching copies are behind "Other copies".
- Get (`POST /music/fetch?id=&album=`): the hub has TorBox download it, checks it and moves it into the
  library. `AppViewModel.followFetches` follows `/music/fetches` every 5 s while one's going, whatever
  screen is open (at start, on coming back to the app, on Get), and stops when none is; the Search tab
  shows a "Getting" line, and the library refreshes when one's done. Each shows as sending,
  downloading, copying, done or failed (with why). Once the album's in, its page says "Open in your
  library". First got end to end Oct 30: Green Day, Dookie, FLAC, about a minute.
  An album that was removed, or lost some songs, shows Get again; then only the missing songs come in.
  The keys and Usenet links never reach the phone: it only sees ids.
- TorBox can't tell us beforehand whether it already has an album (tested Oct 13: none of 15 popular
  albums matched its cache), so there's no "instant" check; when it has one, the download is just quick.

## Screens

- Tabs: Home, Search, Your Library: bottom tabs on a phone, the kit's `Rail` down the side on a wide
  screen (600 dp+) or a TV. Each tab keeps its own stack of screens (`AppViewModel.Navigation`); Back
  goes down the stack, then to Home, then out.
- Home: a greeting by time of day, quick tiles (Liked Songs, Shuffle, recently played), Recently added
  albums and songs, Your playlists, Artists, and "Pick something" (15 random songs).
- Search: Browse tiles (All songs, Liked Songs, Albums, Shuffle everything, Get new music); results as
  Artists, Albums, Songs.
- Your Library: shelves for Playlists, Downloaded (with space used), Albums, Artists, Songs.
- Album, artist, playlist, Liked Songs and All songs pages (`ui/Details.kt`): Play, Shuffle, download
  the lot, and per-song menus (play next, add to queue, playlists, like, download, remove from library). On a TV the cover
  sits in a header row instead of filling the screen.
- No play counts anywhere (Oct 11); listening is only used inside, for shuffle.
- On a remote (Onn boxes): every screen is reachable with the D-pad, an opened screen puts the
  highlight on its first item, and starting music opens the player (as TV music apps do).

## The player

- The mini player sits above the tabs; tapping it opens the full player (sideways: cover and controls
  side by side). Pull down to close.
- The cover is a 3D cube (Oct 13, `ui/CubeFace.kt`): swiping turns it to the next or previous
  song's cover and plays it; any other song change turns it to match. Each side is drawn in
  perspective from the cover recorded once, and every corner of the cube's outline on screen is
  rounded like a cover's own corners, so two sides meet flush with a rounded top and bottom over the
  shared edge (Oct 13: square corners there looked sharp, rounded covers left a
  notch). The turning side darkens; the cube backs off a little mid-turn.
- The progress bar is the song's waveform (`server/src/music/wave.rs`, `HubWaveforms` keeps them on the
  phone). As the cube turns, the bars grow into the next song's shape, following the finger. Tap or drag to
  move through the song; a small move against the drag's direction (a finger rolling back as it lifts,
  under ~12 dp) is ignored, so letting go never pulls it back (Oct 13). On a remote: Left 10 s back,
  Right 30 s on.
- Titles and artists too long for their line scroll, pausing 1.5 s at the start each time round.
- The queue (the list button): Now playing and Next up, reordered by the drag handles (or Select, then
  Up/Down, on a remote); ✕ takes one out. When shuffling, moving a song makes the shuffled order the
  queue's own and turns shuffle off, so nothing changes but the move (`PlayerConnection.move`).

## Playback and queue

- `player/PlaybackService` is a MediaSessionService: background play, the notification, lock screen,
  Bluetooth and headphone controls; it pauses for calls and when headphones are unplugged. The player
  reads the phone's downloaded copy when there is one, else streams over the app's OkHttp (which
  knows the hub away from home). Wi-Fi stays awake while streaming with the screen off.
- Gapless (checked Nov 14 on `livetv_phone`, Dookie in FLAC): songs of the same format follow on with
  no gap, Media3 keeping one audio output across them; a change of format (sample rate, channels)
  restarts it. The small copies carry ffmpeg's edit list and the MP3s a LAME header, so their
  encoder padding is trimmed too.
- `player/PlayerConnection` is the app's handle on it: the state the screens read (queue in play
  order, position, playing, shuffle, repeat), play/next/previous/seek/move/remove, and retrying a failed
  song when the network comes back.
- Position after a seek (Oct 13, three rounds of "it stutters back"): every position goes through
  `PlayerConnection.position`. For 2 s after a seek, a position before the target, or further past it
  than the time since, is the controller's old one and is ignored; and within a song the position
  never steps back by less than 2 s on its own (only a seek, a new song, repeat or Previous moves it
  back). The bar shows exactly what that says; it keeps no hold of its own.
- `player/QueueMemory` saves the queue and position; it comes back paused next start, and "Playing
  from" (the album or playlist it started from) with it.
- Test hook: `adb shell am start -n app.music/.ui.MainActivity --es play "'words'"` plays the songs
  matching the words (`*` = the whole library shuffled), without touching recently played; logs
  `play_requested` (`AppViewModel.playRequested`, used by `scripts/smoke.sh music`).

## Downloads

- `download/DownloadStore` (Oct 11): a song (its menu), an album, playlist or Liked Songs (the arrow by
  Play) saved to the phone, one at a time, as the small copy when there is one. Each gets 4 tries and
  a size check; unfinished ones resume next start and when the network comes back. Your Library,
  Downloaded lists them with the space used; the same arrow takes them off.

## Shuffle and history

- Shuffle is the smart shuffle (`repository/SmartShuffle`, Oct 12): a weighted random order (liked
  x2.5; played through up to x2, always skipped down to x0.2; heard in the last 2 h x0.15, last day
  x0.5; not heard for 14 days x1.4), the playing song first, one artist not twice in a row where it can
  be helped. `PlaybackService` sets it as the player's shuffle order when shuffle turns on or the
  queue's songs change, not on its own order change (that looped, Oct 12: `orderedFor`).
- It learns from `settings/ListeningHistory` (history.json, on the phone, never shown): a play is 30 s
  or half the song; less, then moved on, is a skip.
- Playlists, liked songs and recently played are on the phone (`settings/CollectionStore`,
  collection.json), not shared between devices yet.

## Logging

The log goes to the hub like the boxes' (named "<phone> (Music)"; a minute after start, every 30 min,
and when the app's left; `server/hub.md`, Diagnostics). It's as full as the TV
app's:

- The shared `DeviceReport` (device, display, sound outputs, network and Wi-Fi, past exits, crashes,
  memory) and `NetworkWatch` (`network_up`).
- `player/PlaybackDiagnostics` on the shared `PlaybackLog` (platform-player, subject key "track"):
  `track_playing` (ms to sound), `track_session` per song (source phone / hub_home / hub_away, `_small`
  for the small copy; played, position, length, how it ended, seeks, stalls, stall ms, underruns,
  errors, kbps, format, decoder), `buffer_underrun`, `audio_underrun`, `load_error` (HTTP code),
  `paused`/`resumed` with who (person, call, headphones unplugged), `suppressed`, `seek`, and
  `playback_health` each minute while playing (source, kbps, buffered ms, stalls and underruns since
  the last one, position). Bytes are counted for files too, so a downloaded song has a rate.
- Also `screen`, `liked`, `library_loaded`, `library_removed`, `library_remove_failed`, `get_music_*`, `queue_moved`, `queue_restored`,
  `playback_retry`, `play_requested`, `app_foreground`/`app_background`.

## Updates and the hub

- `Hub`, `EventLog`, `Updater` and `AppUpkeep` are the shared `hubclient` (`shared/platform.md`): log tag
  `Music`, updates from GitHub (the release tagged `music`: `Updater.GITHUB/music/update.json`), downloads
  named `music-<n>.apk`. It updates itself when left and not playing; otherwise the "new version is ready"
  bar sits above the small player on every screen (it was on Home only, Nov 1). A developer device takes a
  new version within 30 s (`shared/platform.md`). The hub's route is rechecked every
  2 minutes, and at once after a failed request (`Hub.forget()`).
- No hub is built into the app (Nov 13): the same build works with anyone's hub. With none saved it opens on
  Connect to a Media Hub (`ui/ConnectHub.kt`), which pairs with the hub's address and install code and starts
  the app again (shared `HubSettings`).
- A phone's first install: `http://<the hub's address>:8765/music/install` in its browser.

## Against Navidrome

Navidrome was the yardstick, measured side by side on a Raspberry Pi 5, pointed at the same music folder. It
doesn't change, so it was uninstalled after the last run (Nov 14) and its numbers are kept here;
the hub is measured alone against them. If the library grows a lot (Navidrome's memory grows with
it), a fresh run means installing it again.

- Navidrome 0.64.2, Nov 14, 132 songs: 26 MB (with Linux's file cache), 0% CPU
  idle. Oct 13, 118 songs: 13.8 MB.
- The hub: `docker stats`, a few samples; the same kind of figure. Its own memory without the cache is
  `cg_anon_mb` in its `hub_memory` log line
  (every 15 min, `/share/media-hub/diagnostics/hub/`). Nov 14 (0.24.0): 11-15 MB, its own 4 MB, 0% CPU.
- The library answer: `curl -H 'Accept-Encoding: gzip' -w '%{time_starttransfer}'` on the hub's
  `/music/library.json`, a few times (the first is slower). Nov 14: about 1.5 ms, 5 KB gzipped.
- Navidrome also has what the Music app doesn't yet: likes and playlists across devices, lyrics and
  volume levelling.

## Build, test, ship

- `./gradlew :music:assembleRelease`; `scripts/smoke.sh music` installs it on
  the `livetv_phone` emulator (emulator-5554), plays, skips, pauses and reads the app's own log: PASS
  or FAIL.
- `scripts/publish-update.sh music` publishes committed code (version from the commit count) to the GitHub release
  tagged `music`; every phone updates itself from there. Ask first.
