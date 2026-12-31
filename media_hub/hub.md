# The Media Hub (`media_hub/`, Rust)

Current state, not history: when you change how something works, change its section here in the same
commit. The apps' side of updates, the log upload and reaching the hub is `hubclient`
(`shared/platform.md`). What the hub is for, for someone installing it, is the repo's `README.md`.

`media_hub/` is a small Rust service (axum, tokio, rustls; Go until Dec 14, in git history) that runs
in Docker. It is one static musl binary built on the PC, packed onto Alpine with ffmpeg by `Dockerfile`.
It keeps its files in `/share/media-hub` and serves the apps on port 8765. Each app is paired with a hub on its
own device (shared `HubSettings`, Away from home): no hub is in a build, and local.properties holds
only the SDK path and the signing key.

Contents: [Files and settings](#files-and-settings) · [Updates](#updates) · [Diagnostics](#diagnostics) ·
[Away from home](#away-from-home) · [The music library](#the-music-library) ·
[Getting new music](#getting-new-music) · [Logins and the internet address](#logins-and-the-internet-address) ·
[The antenna relay](#the-antenna-relay)

## Files and settings

| File | What |
| --- | --- |
| `src/main.rs` | start-up, routes, the request log; settings (`--root`, `--share`, `--ssl`, `--data`, `--port`, or their env vars) |
| `src/hub.rs` | shared state, options.json, writing files safely, Go-style JSON |
| `src/apps.rs` | updates (`/update/`, `/install`), diagnostics upload and browsing, the daily prune |
| `src/access.rs` | who gets in: the home network, or the hub key over the hub's own TLS (Away from home); pairing and each device's key (devices.json) |
| `src/listen.rs` | port 8765 (HTTP and TLS on one port, told apart by the first byte) and the optional HTTPS port (`https_port`, `https_domain`) with a certificate from `/ssl`, read again when it is renewed |
| `src/eventlog.rs`, `src/memory.rs` | the hub's own log (`diagnostics/hub/`), its memory every 15 min |
| `src/music/` (`mod.rs`, `tags.rs`, `mobile.rs`, `wave.rs`) | the music library |
| `src/music/` (`brainz.rs`, `matching.rs`, `fetch.rs`) | getting new music |
| `src/share.rs`, `src/notify.rs` | handing a login between devices; phone notices and the home's internet address |
| `src/antenna/` (`mod.rs`, `discover.rs`, `monitor.rs`, `tsstats.rs`) | the antenna relay (the TV app's) |
| `src/catalog/mod.rs`, `catalogdata/seed.json` | the movie catalog (rows from TMDB, daily lineup); `/catalog/rows` (home only) shows today's rows |
| `src/catalog/sources.rs` | the catalog's facts from outside TMDB: IMDb ratings (daily data file) and Wikidata (Oscars, based on a book or a true story, film series) |
| `src/catalog/record.rs` | one record per catalog movie with everything known about it (catalog, IMDb, Wikidata, stream check, the PC's plays and link tests), for other processes: `/catalog/movie/<id>`, `/catalog/movies` (home only) |
| `src/catalog/files.rs` | the file track record: per stream file (movies and episodes), its plays, stalls, failures, link tests and Sorter links with a verdict (proven, failed, stalls, untested), for the Sorter: files.json in the catalog folder, `/catalog/files[?verdict=]`, `/catalog/file/<hash or fp>` (home only) |
| `src/catalog/devices.rs` | device finds: what each box and its TV can play, from the PC's device-facts.json ("Device facts.ps1" over adb: hardware decoders, TV HDR from EDID, settings, IP) joined with each box's plays and sound log; devices.json in the catalog folder, `/catalog/devices`, `/catalog/device/<box or ip>` (home only) |
| `src/catalog/titles.rs` | title records: every movie (catalog or not) and show he watched or the PC link-tested, shows holding their episodes, from plays.jsonl (Stremio's plays only) and links.jsonl; `/catalog/titles[?kind=&since=]`, `/catalog/title/<tt id, episode id or tmdb:id>` (home only) |
| `src/catalog/shows.rs`, `src/catalog/pages.rs` | shows to browse; title pages (cast, episodes, trailer) and searching, both kinds |
| `src/ondemand.rs` | the TV app's On Demand (`/ondemand/`): rows, search, title pages, versions, playing |
| `src/stremio.rs` | a home-only Stremio add-on over the catalog, for testing it (`/stremio/manifest.json`) |
| `src/admin.rs` | the hub's page (`/admin/`) |

Settings are in `/data/options.json`, read at start (restart the hub after a change): `hdhomerun` (the tuner's
address on the home network; empty = find it by broadcast), `remote_address` (the hub's address from
the internet, handed to apps as they pair; empty = the hub is used at home only), `torbox_api_key` and
`nzbgeek_api_key` (only for getting new music; they never leave the hub),
`https_port` and `https_domain` (an optional second port serving the same hub over HTTPS with the
certificate in `/ssl/<https_domain>/`; both must be set, and 0 = off), `tmdb_api_key` (the movie
catalog; empty = off), `stream_addon` (a Stremio stream add-on's address, for On Demand; empty = off),
`plays_to` (who to tell which versions really played: the finder's address; empty = nobody).

Deploying (on Camron's Pi): `cargo zigbuild --release --target aarch64-unknown-linux-musl` (run in `media_hub/`, so
`.cargo/config.toml` there keeps zig's leaking malloc out), copy
`target/aarch64-unknown-linux-musl/release/media-hub` beside a copy of `Dockerfile`, `docker build -t
media-hub-rs:<git sha> .`, put that tag in the compose file and `docker compose up -d media-hub`. Bump
`version` in `Cargo.toml` for each change (the hub logs it and shows it on its page).

## Updates

 The app updates itself (`shared/hubclient/.../update/Updater.kt`, shared with the Music app) from the hub.

- It checks 10 s after start-up, each time the app comes back (if the last look was over 5 minutes ago), and twice a day; a look that fails is tried again every minute, five times. On a phone the first update asks once for "Install unknown apps"; updates keep the login, uninstalling erases it.
- It downloads a newer version and installs it when the app is left.
- The first update on a box needs a person, once: allow TV to install apps, and confirm.
- Test devices: `updates/developers.json` on the hub (`["id", …]`, the device's folder name in `diagnostics/`, one per app) lists devices that look every 30 s while the app is open and put a new version in at once (`AppUpkeep`).
- An app put on with adb can't update itself without asking (Android names no installer): reinstall it once as its own, `adb install -r -i app.tv <apk>` (`-i app.music` for Music). After that it's silent.
- A new box's first install: in the Downloader app, `<the hub machine's name>:8765` on the home network (always the newest APK). A name rather than an address, so the app stays findable when the address changes.
- `scripts/publish-update.sh` builds the committed code and publishes it to the app's GitHub release (`ExpertLizard56/app-updates`), which is where apps update from. `/update/` serves what's in `updates/`, for devices that look there.
- The version is the commit count, so publish committed code only.
- `scripts/install.sh` installs as the app (`-i app.tv`), so the box stays able to update itself.
- Every build is signed with the permanent key named in local.properties. Android refuses an update signed with any other key, so losing it means reinstalling on every box by hand. Keep a backup.

## Diagnostics

 Every device sends its event log to the hub (`hubclient` `diagnostics/DiagnosticsUploader.kt`, shared with the Music app).

- It sends 1 min after start-up, every 30 min, and when the app is left.
- Only lines not already sent go.
- They're kept per device and day (UTC, as the log is) in `/share/media-hub/diagnostics/<device id>/` for 30 days, with `box.json` naming the device and its app version.
- Browse them at `/diagnostics/` on the hub (its page lists them too), or over SSH.
- What a device logs besides its own events: `device_info`, `display` and `audio_output` at start-up;
  `network` (the route traffic takes, the VPN on a device with Tailscale) and `network_link` (the
  Wi-Fi under it: band, link speed, signal) when they change; `previous_exit` (why the app last
  ended, including freezes and low-memory kills); `crash` with its stack; `memory_trim`;
  `app_foreground`/`app_background`; `playback_health` every minute while watching (data rate,
  buffer, fps, dropped frames, audio underruns) and `channel_session` when a channel ends.
- The hub logs its own side in `diagnostics/hub/` (`src/eventlog.rs`): the HDHomeRun's details
  (`hdhomerun_device`), each tuner's signal every minute while in use (`tuner_status`), lost or
  corrupt packets as they happen with the signal then (`stream_errors`), each tuning and viewer
  (`tuned`, `viewer_joined`, `viewer_left`, `tuner_released` with the totals), lineup and guide
  loads, and every hour nobody's watching a `signal_survey` of each station, to follow reception
  over days. `/antenna/status.json` shows the tuners and streams now.

## Away from home

Pairing at home without the code: while /share/media-hub/pair-home-until.txt holds a time to come (RFC 3339), an app on the home network with no key yet asks /pair/home at start and is paired as if it had the install code (`src/access.rs`). Write the file, open each app once, delete it; devices paired meanwhile stay paired.

(`src/access.rs`, `shared/hubclient/.../app/hub/Hub.kt`). Devices at other houses reach the hub through
one port forwarded on the home router to the hub's port, by name: the router's dynamic DNS keeps that
name pointed at the home's internet address.

- The port speaks plain HTTP and TLS. From the home network (and VPNs into it) everything works as
  before. From anywhere else: TLS with the hub key (`X-Hub-Key`) for everything, except a new
  device's first install at `/i/<install code>` (plain HTTP, or HTTPS on https_port); browsing diagnostics stays home-only.
- The TLS certificate is the hub's own (`/share/media-hub/tls`, 30 years); the app trusts it by its
  fingerprint alone. No domain, certificate authority or sign-up.
- The key and install code are in `/share/media-hub/access.json`; each app keeps what it paired with
  (key, pin, remote address) on its own device, never in the repo. Losing `/share/media-hub` means the
  hub makes new keys and a new certificate, so every device pairs with it again. Keep a copy of `tls/`
  and `access.json` somewhere safe: to restore, copy them back into `/share/media-hub/` and restart the
  hub. Back up `/share/media-hub` with the rest of the machine's files.
- Since Nov 14 the internet address is `https_port` with a real certificate
  (`pi.hensleynetwork.freemyip.com:8766`; at home AdGuard points the name at the Pi), so the apps use
  it at home too. `/health` tells them where they are: `X-Hub-Where: home|away`, and to home requests
  `X-Hub-Remote` (the hub's internet address now), which a paired app saves, so a change of
  `remote_address` reaches every device by itself. The app asks the internet address first and uses
  it when it answers, away only when the hub says so (`hub_route` in the log; the Music app streams
  the small copies away); if it doesn't answer, the saved home address (port 8765 on the home network).
  Antenna streams from home never use the upload.
- If the home's internet address changes, the router's dynamic DNS follows it, so devices need
  nothing. The hub still checks every 15 min and logs it (`src/notify.rs`, `public_address` in the
  hub log). The app pins the hub's certificate, not a name or address, so the name can point anywhere
  without a rebuild.
- A remote device's first install: `<remote address>/i/<install code>` in Downloader.
- An app pairing: `/pair/<install code>` (plain HTTP or TLS, home or away) answers
  `{"key", "pin", "remoteUrl"}`, so the apps carry no hub built in (shared `HubSettings`). `remoteUrl`
  is the option `remote_address`; empty means the hub is home-only.
- Each app that pairs gets a key of its own (`src/access.rs`, `/share/media-hub/devices.json`), so one
  device can be blocked or removed without the others; devices from before use the shared key in
  access.json. Blocking works from outside the home only (at home no key is asked for).
- The hub's page (`src/admin.rs`, `/admin/`; answers only a proxy on the same machine that names the
  signed-in user in `X-Remote-User-Id`, Caddy's login at hub.home.lan here): connect a device (address, install code, New code), every device with
  rename / block / remove and Allow / Stop On Demand; Logs: Device logs (tick All devices or some, then how far back: today, 3, 7,
  14 days or all, counted from local midnight by each line's own time since day files are UTC days; one
  device a .log, several a zip), the hub's log by section (antenna, music library, music downloads,
  connections, hub) with each section's last entry, and everything as one zip. Every downloaded line's
  time is in local time ("2026-11-09 8:02:15 PM"; stored as UTC). Logs download whole, never by line
  counts (the container's own output is `docker logs`).

## The music library

`src/music/mod.rs`: every audio file under `/share/media-hub/music` (MP3, FLAC, WAV, M4A, AAC, OGG, Opus),
looked at again every 5 minutes (only changed files are read again; one scan at a time).

- What a song is: its own tags first (`src/music/tags.rs`: ID3v2 in MP3 and WAV, WAV's LIST/INFO, FLAC's
  Vorbis comments, lengths, where the embedded cover is; only the start of a file is read), then its
  folders and name: `Artist/Album/03 - Title`, `Artist - Album/Title`, or just `Title`. A leading number
  is a track number only with a separator or a leading zero ("21 Guns" and "100 Ways to Hate" are
  titles). An `album.json` beside the songs (left by a fetch, below) beats the tags for album, artist,
  year and, by track number, the title.
- Covers: embedded, else `cover`/`folder`/`front`.jpg|png in the folder.
- Small copies (`src/music/mobile.rs`): a track over 320 kbps (FLAC, plain WAV) is converted once, in
  the background at nice 19, to 192 kbps AAC in `music-mobile/<id>.m4a`; a copy that isn't at least
  25% smaller is thrown away (ADPCM WAVs came out bigger). Phones away from home stream these and
  downloads save them. Converting once, not on every play as other music servers do, keeps the hub
  idle while music plays.
- Waveforms (`src/music/wave.rs`): 160 RMS loudness bytes per track (ffmpeg, 8 kHz mono, nice 19) in
  `music-waves/<id>.wave`, made once; `wave` in the library is when (unix seconds), so phones replace
  kept copies when it changes.
- After making copies and waveforms the hub drops those files from Linux's cache (`drop_cache`). Its own memory is logged every 15 minutes
  (`src/memory.rs`, `hub_memory`: the process's RSS and threads, the container's anon and file memory), so
  "how lean is it" is measured rather than guessed.

Endpoints the Music app calls:

| Endpoint | What |
| --- | --- |
| `GET /music/library.json` | every track (id, title, artist, album artist, album, track, disc, year, length, format, bytes, hasArt, mobileBytes, wave, added); gzipped once per scan. `removed`: songs taken off albums that are still here (id, title, artist, albumArtist, album, track, disc) |
| `GET /music/track/{id}` | the file, with Range; `?quality=mobile` for its small copy |
| `GET /music/art/{id}`, `GET /music/wave/{id}` | its cover; its waveform |
| `GET /music/install` | the newest Music app, for a phone's first install |
| `GET /music/lookup?q=` | albums for what was typed (below) |
| `GET /music/album/{id}` | one album: tracks (with `have`), its Usenet copies best first, the fetch if one's on |
| `GET /music/cover/{id}` | an album's cover, 250 px |
| `POST /music/fetch?id=&album=` | get that copy of that album |
| `GET /music/fetches` | what's being got, and what was got in the last month |
| `POST /music/remove` | JSON `{"ids":[…]}` (sent as `application/json`): deletes those songs for good; answers `{"removed":[…],"failed":n}` |

Removing (`src/music/remove.rs`): the file, its small copy and its waveform go, and a folder too once only
pictures and `album.json` are left in it (anything else keeps it). The finished fetch that brought it is
forgotten, so the album can be got again. Any device that may use the music may remove it; logged as
`music_removed`. A song taken off an album that still has others is kept in `music-removed.json` and listed
under `removed`, so the apps can show its place; it's forgotten when the song is back or the album's last
song is removed.

## Getting new music

Optional, for anyone with the two keys: albums are identified first (MusicBrainz), then searched on
Usenet through an indexer (NZBgeek) and downloaded by TorBox (its Usenet downloader), so things can be
cross-searched.

- `src/music/brainz.rs`: albums as MusicBrainz knows them (one request a second at most, "busy" answers
  asked again up to 3 times, answers kept a day, a plain "MediaHub/1" name, no contact details
  sent). A search always asks both "is it an artist?" and "which albums have these words?", and
  `rankLookup` orders them, each with a heading (`group`) the app shows: "Top result", a well-known
  album with exactly the typed name ("dookie" is also a little known artist's name); then the artist's
  whole discography (up to 300, a page of 100 a second): Albums and EPs newest first, Live albums,
  Compilations and Other releases (demos, soundtracks…) most rated on MusicBrainz first, since a
  prolific band can have a hundred live albums; then "More" (or "Albums" when nothing came before), at
  most 25: by how many typed words they cover, real albums before live/demo, then how many editions
  (how well known). Each album says its `kind` (Live, Compilation, Demo…; empty for a studio album).
  Singles and tributes, lullabies, karaoke and the like are left out unless such a word was typed.
  Albums the library has are marked `inLibrary`. An album's track list is its most usual edition (the
  track count most official editions have; digital before CD; earliest). Covers come from the Cover
  Art Archive and are kept in `covers/` (a missing one is remembered for a week).
- `src/music/matching.rs`: NZBgeek takes only plain words, so the hub decides which results are the album: the
  name must hold the artist's and album's words; karaoke, tribute, covers, lullaby, live, remix, demo
  and the like are out unless the album is one; the size must fit the album's length (about 96 kbps at
  least, 45 MB a minute at most). Best first: CD-quality FLAC, then hi-res FLAC or vinyl rips (hi-res
  by name or by size, over 14 MB a minute), MP3 320, other MP3.
- `src/music/fetch.rs`: Get sends the chosen copy to TorBox, with up to 3 other matching copies behind it.
  TorBox's progress is polled every 15 s (6 hours at most). Finished, the audio and pictures are copied
  into a hidden `music/.incoming/` folder (each file checked against TorBox's size, 3 tries), then
  checked: no audio at all, or fewer songs than the album's track list, fails that copy, and the next
  one is tried by itself. A good one gets `album.json` (and the cover if it had none) and is moved to
  `music/<Artist>/<Album (Year)>/`; the download is deleted from TorBox and the library rescanned.
  If that folder already holds some of the same album (songs were removed), only the missing songs go in.
  Fetches are kept in `fetches.json` (with the NZB links, which hold the indexer key: they're never
  sent to the apps) and carry on after a restart. Keys are taken out of anything logged or shown.
- TorBox's own search isn't used (its search API doesn't answer), and its cache didn't match NZBgeek
  links in testing, so there's no "already on TorBox" check. NZBgeek is asked with `extended=1` so
  download counts (grabs) help rank copies.

## Logins and the internet address

- `src/share.rs`: one device hands its TV provider login to another. The device that has it locks it with a
  short code it shows on screen and `PUT`s it at `/share/<SHA-256 of the code>`; the other device,
  given the code, `GET`s it once. Held in memory only, 10 minutes; the hub never sees the code.
- `src/notify.rs`: the home's internet address, checked every 15 minutes; a change is logged
  (`public_address`).

## The antenna relay

The TV app's antenna channels come through the hub (`src/antenna/mod.rs`): `/antenna/lineup.json`,
`/antenna/guide.json` (SiliconDust's free guide, paged), `/antenna/stream/{number}` (MPEG-TS, one tuner
shared by every device on the same channel, nothing transcoded) and `/antenna/status.json`. The
HDHomeRun is found by broadcast (`src/antenna/discover.rs`) unless the `hdhomerun` option names it; `src/antenna/monitor.rs`
and `src/antenna/tsstats.rs` log its signal and lost packets (Diagnostics, above). The app's side is `tv/tv.md`.

## The stream system: four cogs

Getting a movie from "it's in a row" to "it plays" is split into four cogs. Each one does one job, talks
to the others only through its published interface (HTTP/JSON, or files in the catalog folder), and can
be replaced without touching the other three. Build every change to fit one cog; if it needs two, it's
two changes.

| Cog | Job | Today | Later | Interface |
|---|---|---|---|---|
| 1. Finder | look up every file there is for a title: indexes, size, hash, resolution, where found, cached on TorBox or not. No ranking, no taste filters | Camron's own Finder (Stream System repo, Pi port 8768) | same | Stremio stream protocol: `/stream/movie/<id>.json`, every candidate with its facts |
| 2. Sorter | take the finders' candidates, drop duplicates and unwanted ones, rank what's left, hand Stremio / the TV app the list | Camron's own Sorter (Stream System repo, Pi port 8771) | own sorter ranking by what actually works on these boxes; may live in the hub, but as its own file with one entry point (candidates + record in, ordered list out) | Stremio stream protocol out; reads records from cog 3 |
| 3. Record keeper | keep everything known about each title in one record; the only place it's stored | the hub: `src/catalog/` (`mod.rs`, `sources.rs`, `record.rs`, `files.rs`, `devices.rs`, `titles.rs`) | same, growing new sections | `/catalog/movie/<id>`, `/catalog/movies[?since=]`, `/catalog/titles`, `/catalog/files`, `/catalog/devices`; files in /share/media-hub/catalog/ (files.json, devices.json for the Sorter) |
| 4. Feedback | watch what really happens and report it: plays, link tests, stream checks | PC scripts in Home Network\Services\Playback report (Playback report, Test links, Check catalog streams, Copy to Pi) | same, plus whatever the boxes report themselves | writes plays.jsonl, links.jsonl, streams.json into the catalog folder; reads cog 3 |

Rules: the finder never ranks and the sorter never searches; nothing but the record keeper stores
facts about a title (the others read them from it); feedback reports and never changes rankings
itself; record fields are only added, never renamed or removed, so every cog keeps working while
another changes.

File track record (`src/catalog/files.rs`): one entry per stream file, movies and episodes alike, from plays.jsonl, links.jsonl, audio.jsonl (the PC's) and sorter-plays.jsonl (the Sorter's own /play results). A file is `<hash>/<file name>` once a Sorter link names it, else `fp:<fingerprint>` (first 12 hex of the SHA-256 of the play link, all older records have); a fingerprint seen next to a hash joins that file. Verdict: failed when the latest outcome (play, link test or Sorter link) failed; stalls when the latest started play had 3+ rebuffers; proven after a started play or two good link tests with the latest outcome good; else untested. Silent plays (sound log all silent) are counted, not judged: a paused or sleeping TV is silent too. Rebuilt when an input changes (checked once a minute) into files.json, which the Sorter reads from the shared folder.

Device finds (`src/catalog/devices.rs`): one entry per box (bedroom, living, firetv). `facts` is the box's entry from device-facts.json, written by the PC's `Home Network\Services\Playback report\Device facts.ps1` (read-only adb; run again after a firmware update). `seen` is what its Stremio plays showed (other apps only in `apps`: their snapshots are often no play at all; a repeat snapshot of the same play counts once): plays, started, failed, stalled, start median, per decoder and engine tallies, display modes, audio formats sent and what reached the TV (minutes). `can_play`: video (hardware decoders), hdr (what the TV shows; boxes send everything as Dolby Vision, hdr_conversion_mode 2), audio (decoded on the box, hardware or Stremio's ffmpeg), audio_out (the box's surround setting, encoded_surround_output: 1 Never = stereo PCM, as the living room box since Nov 21), audio_to_tv (formats seen passed through undecoded; none when set to stereo PCM), proven and failed_only decoders. The `ip` lets the Sorter match a client to a box.

Title records (`src/catalog/titles.rs`): one per title in plays.jsonl or links.jsonl, not just catalog movies. Movies (tt or tmdb: id) carry the same plays and linkTests sections as a catalog movie record, plus catalogId when the catalog has them. Shows carry totals (episodes, played, plays, started, link tries, the latest episode played) and each episode (tt id:season:episode) with its own plays and linkTests. Only Stremio's plays count: SmartTube and the Music app get a made-up content id from the PC. A Stremio play with no content id joins the title whose play title matches exactly. Show and episode names come from the play title ("Show, Episode"), so a title only link-tested has no name unless it is a catalog movie.

## The movie catalog

`src/catalog/mod.rs`, on when `tmdb_api_key` is set. Once a day (on the first start, then after 4am) it pulls
popular English movies per TMDB genre, the last 120 days' releases and the best-rated, plus details
(IMDb id, runtime) of new movies and of any not refreshed in 60 days. Each movie gets tags: the hand
sorting and holiday lists in `catalogdata/seed.json` (embedded), plus TMDB's genres. Files in
`/share/media-hub/catalog/`: `movies.json`, `shown.json` (what each row showed first, for pushing
those down for a week), `state.json`, and `corrections.json`, written by hand: `{"<tmdb id>":
["Tag", ...]}` replaces that movie's tags, read again within a minute of a change. Rows: the holiday
whose dates hold today (the shortest when two do), New Releases, then every tag with 8 or more movies.
After the refresh, `src/catalog/sources.rs` reads IMDb's daily ratings file (the rating rows sort by when it
has more votes than TMDB's, and the one Stremio shows) and asks Wikidata about each movie every 30 days,
150 a query: Oscar wins and nominations, based on a book, based on actual events, film series. Those give
the tags Oscar Winners, Based on a Book and Based on a True Story. No keys needed. `src/catalog/record.rs` puts everything known about each movie into one record for other processes (AI tagging, a stream sorter): the catalog's own data, the stream check (streams.json) and the PC's Playback report plays and link tests (plays.jsonl, links.jsonl, copied into the catalog folder by "Copy to Pi.ps1"), at `/catalog/movie/<tmdb or tt id>` and `/catalog/movies` (`?since=<time>` for only the records updated since), home only. Each source is one section with nothing repeated from another; plays and link tests come summed up (counts, medians), plays newest first, link tests grouped by file with the working, fastest ones first; the plays' offered lists and box hardware stay on the PC. Each row's order is fixed for the day. The TV app shows the rows (On Demand, below); `src/stremio.rs`
also serves them to Stremio on the home network only (guard turns away everything else without a hub key),
at `https://<https_domain>:<https_port>/stremio/manifest.json`. It is never published.

`src/catalog/shows.rs` does the same for shows, without the ratings, awards and hand sorting: popular ones, what's on
now and a row per genre, kept in `shows.json`. News, soaps and talk shows are left out.

## On Demand (the TV app)

`src/ondemand.rs`, on when both `tmdb_api_key` and `stream_addon` are set. The app has no add-ons of its own: it
asks the hub for everything.

- **Allowed device by device** on the hub's page, off for every new one: the versions come from the owner's own
  streaming account, which isn't to be shared. Every request carries the device's own key over TLS, at home too.
  Not set up: 404. Not allowed, no key, or plain HTTP: 403.
- `/ondemand/rows`, `/ondemand/row/<id>?skip=<n>`, `/ondemand/search?q=`, `/ondemand/title/<id>` (runtime, cast,
  episodes, the trailer's YouTube address), `/ondemand/versions/<id>`, `/ondemand/play/<id>`. Ids are `movie:<tmdb>`,
  `show:<tmdb>`, `show:<tmdb>:<season>:<episode>`, or an IMDb id.
- **Trailers** come from TMDB: an official one first, then the earliest, a show's first season included, so later
  seasons aren't given away.
- **Versions** are the add-on's, in its order, without the ones that are only torrents. The app never gets the add-on's
  links: `/ondemand/play/<id>` looks up where one leads and sends the player there, so it works away from home and
  stops when the device is no longer allowed.
- **What played** goes to `plays_to` as POST `<address>/played` `{"plays":[{hash,worked,at}]}`, so the finder learns from
  the app's plays as it does from Stremio's (the play recorder sends the same). Worked: the app says so at the first
  picture (POST `/ondemand/played/<id>`). Didn't: the add-on's link answered 404. Any other trouble isn't sent, since it
  isn't the file's. The hash is the end of the link's path; a link without one is left out. Plays wait in memory while
  the finder doesn't answer. `ondemand_played` and `ondemand_played_failed` in the hub's log.
