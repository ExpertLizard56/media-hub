# TV app (`tv/`, package `app.tv`)

Live TV on Android TV boxes (made for the Onn ones) and on phones and tablets: Xtream Codes, M3U playlists and HDHomeRun
(directly, or the Media Hub's antenna), in one list and guide, with pause and skip; and movies and
shows from the Media Hub (On Demand). This is the
current state: when you change how something works, change its section here in the same commit.
Rules for every app: `CONVENTIONS.md`. The hub's side: `server/hub.md`. The shared modules:
`shared/platform.md`.

Contents: [Why it's built this way](#why-its-built-this-way) · [Code map](#code-map) ·
[Building and measuring](#building-and-measuring) · [Sources](#sources) ·
[The list and the guide](#the-list-and-the-guide) · [Settings](#settings) ·
[Watching: player, timeshift, MPEG-2](#watching-player-timeshift-mpeg-2) · [On Demand](#on-demand) ·
[Phones and tablets](#phones-and-tablets) · [Start-up, updates and the network](#start-up-updates-and-the-network) ·
[Logging](#logging)

## Why it's built this way

- **Anyone can hook up their own things** (Oct 12): nothing is built in or personal. Each way
  of getting channels is named by its method (Xtream Codes, M3U Playlist, HDHomeRun), as a finished
  product would.
- **IPTV goes direct, never through the Pi** (Sep 26 plan). Boxes at other houses talk to their
  provider themselves. Through the Pi, each remote viewer would cost about 8 Mbps of the home's upload
  for nothing.
- **The antenna goes through the hub** (Sep 29). The hub relays the HDHomeRun to every box, at home
  or away, one tuner per channel however many watch. Antenna channels run up to about 19 Mbps each and
  scale per viewer, not per tuner: five remote viewers on locals is about 95 Mbps of the gigabit
  upload. Four tuners cap distinct locals at four at once.
- **Away from home is HTTPS and a key** (`server/hub.md`, Away from home): no VPN
  app on anyone's box, no Cloudflare (its free tier forbids video). Since Nov 14 the hub's internet address
  (a free DNS name, real certificate, port 8766) is used at home too; paired apps learn it from the hub's
  /health (`Hub`) and fall back to the home address (8765) when it doesn't answer.
  An unpaired app at home pairs itself without the install code while the hub's home pairing window is
  open (`HubSettings.pairAtHome`, hub `/pair/home`, opened by writing a time into /share/media-hub/pair-home-until.txt).
- **The app carries its own MPEG-2 decoder** (Oct 3) rather than the hub converting antenna channels
  to H.264, which would load the Pi and allow about one phone at a time.
- **Every source becomes the app's own `Channel` on arrival** (CONVENTIONS, Adding a source); the list,
  guide and player never know where a channel came from.
- **Most boxes may end up at other people's houses**, updating themselves. A bad version
  reaches them too, so ask before publishing.

## Code map

| Package | Holds |
| --- | --- |
| `model` | Canonical types (`Channel`, `Programme`) and the `ContentSource` interface |
| `source/<kind>` | One package per source, each mapping to `Channel`: `xtream` (Xtream Codes), `antenna` (an HDHomeRun through the hub), `hdhomerun` (one directly), `playlist` (M3U with its XMLTV guide). `source/AddedSources.kt` checks what's typed for the last three. `addon`: Stremio add-ons, which bring movies and shows (`model/Title.kt`), not channels |
| `repository` | `ChannelRepository` (merge, sections, numbering, the selection), the caches, sports grouping, event trimming; `OnDemandRepository` (rows, search, title pages and versions, all from the hub), `WatchProgress` (Continue Watching) and `MyList` |
| `player` | `LivePlayer` (channels), `TitlePlayer` (movies and episodes) and `PlayerSurface`, the only Media3 code; `timeshift/` (recording, rejoining, seeking); `mpeg2/` (the app's MPEG-2 decoder) |
| `settings` | What's stored on the device: the Xtream Codes login (`CredentialStore`), the HDHomeRun and playlist (`SourceStore`), favourites, edits, the selection, section order, own categories |
| `hub` | `LoginShare` (sending the logins to another device through the hub) |
| `diagnostics` | Channel dump and frame stats; events go through `app.hub.diagnostics.EventLog` (logcat tag `TV`, a rotating file, uploaded to the hub) |
| `ui` | `MainActivity`, the screens. `AppViewModel` holds the list, the guide and the player, and gives out three jobs of their own: `SourceSettings.kt` (logins, hub, tuner, playlist), `LineupEditor.kt` (Settings, Lineup) and `ChannelEdits.kt` (favorites, numbers, names, hiding, categories, order). `SettingsBox.kt` is every Settings page, `ChannelDialogs.kt` every box a channel's menu opens, `Scroll.kt` how the guide and On Demand both scroll. Main screen `ChannelListScreen.kt`; guide `Guide.kt` over `GuideModel.kt`; rows `ChannelRows.kt` (built) and `ListRows.kt` (drawn); `Sidebar.kt` (the shared `Rail`); `UprightGuide.kt` (phones upright); `TouchBar.kt` (a touch screen's bar) and `SearchPanel.kt` (search), the guide's and On Demand's both; colours `Theme.kt` (`TvTokens`); `ondemand/` (On Demand's screens and its `OnDemandViewModel`) |
| `core` | `Native` and `Records`: the calls into the shared Rust core's TV mode (`shared/core`, `shared/platform.md`), which reads every source's channels and guide and does timeshift's stream work |
| `TvApp.kt` | `AppContainer`: the one place sources are wired to the repository |

The shared parts (hub client, updater, event log, Compose parts, playback log) are in the platform
modules: `shared/platform.md`.

## Building and measuring

```
./gradlew :tv:assembleRelease
scripts/smoke.sh tv        # install, play channels, read the log: PASS/FAIL
scripts/install.sh         # release build, install, precompile (no channel run)
```

- **Release builds only on a box.** Debug Compose is far slower on the Onn: holding Down measured
  300 ms/frame in debug against 15 ms/frame in release after precompiling (`cmd package compile -m speed`).
- **One accessibility node per row, no per-frame animation in rows.** The boxes run accessibility
  services (remote helpers, for example), and with one on, Compose rebuilds semantics as
  lists scroll. Rows set their whole description with `clearAndSetSemantics` and change colour at draw
  time (see `ChannelListRow`).
- **Measure, don't eyeball.** `scripts/scrollbench.sh` prints the app's own per-stage frame timings
  (`frame_stats`), `scripts/scrolltrace.sh <scratch-dir>` a system trace of the main thread, and
  `adb shell dumpsys gfxinfo app.tv` (reset, scroll, read) jank. Compare only back-to-back runs of the
  same keys on the same list: background apps swing the numbers (15 and 28 ms/frame hours apart, Sep 27).
- **Channel changes** are timed by `scripts/smoke.sh tv` (first picture per channel). Antenna channels
  take about 0.8 to 1.9 s on the Onn box (Oct 30).
- **A phone without an MPEG-2 decoder**, on the emulator: `./gradlew :tv:assembleRelease -Ptv.hideDeviceMpeg2=true`
  hides the device's own decoder. Never publish that build (`publish-update.sh` builds without it).

## Sources

**Ways in** (Oct 12). Settings, Sources offers three, any, all or none:

- **Xtream Codes**: server, username and password (`source/xtream`). Region tags ("US ", "UK◈") are
  stripped from names (`shared/core/src/xtream.rs`: a known list, plus any two-capital prefix on 20+ channels;
  logged as `region_prefixes_stripped`).
- **M3U Playlist**: a link (`source/playlist`). Channels from `#EXTINF` lines (`tvg-id` or `channel-id`,
  `tvg-chno` or `channel-number`, `tvg-logo`, `group-title`); the guide from the XMLTV file the header's
  `url-tvg` names, streamed and gzip or not, read once for every channel and kept an hour.
- **HDHomeRun**: a tuner's address (`source/hdhomerun`): its lineup and SiliconDust's guide, reached at
  home or over a VPN. The Media Hub's address works too (`source/antenna`): the antenna through the
  hub, shared between devices and reachable from away. Typed without a port, the hub's 8765 is tried.

What was typed is checked once when it's added (`AddedSources`) and kept with what it turned out to be.
There's no login screen (Dec 24): with nothing set up, or when nothing set up answers, the
guide opens empty and says so and where to go (`UiState.noSources`, `loadProblem`); a failed source is asked again
every 2 minutes without closing Settings. A device from before Oct 12 had the hub's antenna without asking and keeps it
as its HDHomeRun (`SourceStore.carriedOver`).

**Numbers.** A channel's number is the one its provider gives it: `number`, and `numberLabel` for a
sub-number like 3.1. Each box can set numbers of its own (a number set by hand, or traded by Reorder;
`settings/ChannelEditsStore.kt`), applied on top of the provider's each time the list loads, so they win.
Your own lineup's numbers aren't in the build: they go on a box as a numbers file
(`repository/ChannelNumbersFile.kt`), `channel-numbers.txt` in the app's own folder
`/sdcard/Android/data/app.tv/files/` (`adb push channel-numbers.txt /sdcard/Android/data/app.tv/files/`):
UTF-8, one channel a line, "name, number" (split on the last comma), blank lines and lines starting with
# ignored. After a load, a channel not off the antenna whose name it names (folded, a trailing "HD",
"FHD", "UHD", "4K", "East" or "West" dropped) takes its number as an edit of this box, merged with the
ones already there. Its hash is kept (`ChannelEditsStore`) once it has matched a channel, so it's
applied once and numbers set by hand afterwards stay; a file nothing fitted (only the antenna's
channels here, the provider away) is applied again when the provider's channels arrive. Logged as
`channel_numbers_file` (`lines`, `matched`, `unmatched` the names that found no channel, `bad` the
lines skipped). Nothing on screen, no permission, no internet: a box has a file only if someone
pushes one.

**Antenna channels** keep their broadcast numbers (`numberLabel` "3.1", `number` 3 for sorting).
They're never renumbered or moved by Reorder, since a station's number never changes. Their category,
"📡 Antenna Locals", is switched on the first time it appears (`ContentSource.showNewGroups`).

**A station on both is two rows on purpose**: the provider's copy at its number, then the antenna's
3.1, 3.2 (`repository/ChannelNumbering.kt`, `listOrder`). A typed or spoken number takes the channel
it names: "3" the one numbered 3 itself, not the antenna's 3.1; "3.1" the antenna's
(`ChannelNumbering.byNumber`, which `--es play` uses; Search lists them the same way round, and
Channel Up and Down walks that order).

**When a source doesn't answer** (`repository/SourceCache.kt`): every source's full channel list is saved
each time it loads; if it fails later, the saved channels stand in so the list doesn't shrink, and the
app asks again two minutes later, only while it's open (`source_from_saved`, `source_retry`). A source
with nothing saved is named in a notice once while it stays down ("Xtream Codes didn't answer...").

**Sending the logins to another device** (`tv/.../tv/hub/LoginShare.kt`, the hub's `server/src/share.rs`,
Oct 1).
Settings, Send login shows a code (XXXX-XXXX); on the new device, Settings, Sources, From
another device takes it (it has to be connected to the hub first). All three ways in travel locked with a key made from the code (AES-GCM,
PBKDF2); the hub holds them in memory only, keyed by the code's SHA-256, for ten minutes, and gives them
out once. Codes from the app before its Oct 10 rename (salt `livetv-login-share`) still open.

## The list and the guide

**Sections** (`repository/ListSections.kt`). In two parts, Live TV and Sports (`ui/GuidePart.kt`).
A touch screen shows one part at a time, picked on its bar; a TV lists both, and
Arrange sections puts them, and On Demand, in any order there. It moves sections within each part on both.

- **Live TV** is Favorites and All (Oct 3): every television channel in list order
  (entertainment, news, locals and shows' feeds are still told apart underneath), plus the person's own
  categories.
- **Sports**: Networks, then Live, Upcoming and Feeds for events. A network is a channel that isn't an
  event slot and has guide data or sits in a category that isn't mostly event slots. Guide-less
  channels in event categories (MotoGP on-board feeds, League Pass, PPV) are event feeds
  (`repository/EventFeeds.kt`); a guide listing that's only a placeholder ("NBA League Pass") counts as
  no guide (`GuideTitles.kt`).
- **Sports league grouping** (`repository/SportsGrouping.kt`) sorts sports channels into leagues by
  name. Provider naming drifts, so check it against a fresh
  `channels.tsv` from the app's logs folder when groups look wrong.
- **Event trimming** (`repository/EventSchedule.kt`) reads start times from event-slot names and hides
  slots that are empty, started over 12 hours ago, or start over 24 hours ahead; a time it can't read
  leaves the slot shown. Slot labels ("(ESPN+ 006) | ") are removed for display by their shape
  (`withoutSlotLabel`). Event rows carry LIVE and IN N MIN badges.

**The sidebar** (TV boxes; `Sidebar.kt` on the shared `Rail`): Settings and Search pinned on top, then
the sections under LIVE TV and SPORTS headings, scrolling, one width with short names (Oct 3; the info
box above the guide gives them whole). Moving through it jumps the list; Right or Select goes in. On
Demand's My List, Movies and Shows come last, under a heading of their own, and open beside it: the sidebar
stays on screen everywhere but on a playing channel or film (Dec 24). The green Update button
joins Settings and Search when an update has downloaded.

**The guide** (`Guide.kt`, `GuideModel.kt`). Boxes are placed by their real times and never stretched
(Sep 28). Right past the last box scrolls the guide on through time, as far as a day;
Left when scrolled ahead goes straight back to the channel list. The info box above shows the
highlighted programme. A red line marks now (not beside event cards). Channels with no guide show dim
"No guide info" blocks. The guide and On Demand's rows scroll by the same code (`WholeRowScroll` in `Scroll.kt`, Dec 24): whole
rows, one kept in view past the highlighted one. Stepping along the guide's programmes jumps, on purpose.
`HeadedRow` (platform-ui) keeps a row's heading in view with it.
Poster rows glide a little longer (they're three times as tall), have their titles fetched four rows ahead, stay built just
off the screen, and draw nothing under a loaded picture: drawing a stand-in under each made most late frames (an S905X4
box, first trip down 12 rows: about 50 late frames before, 3 after).
The first five rows of Movies and of Shows are fetched before either is opened, and noting where the highlight is
doesn't redraw the page: the first press after opening used to redraw every row, so the click came before the
movement (the same box: that frame took 54-64 ms, now under 40). 

**A held arrow** moves about ten steps a second, the same every way and everywhere in the app
(`steadyWhenHeld` in `Scroll.kt`, Dec 24): it's around the whole app and each pop-up (a new
`Dialog` needs its own). Only Left and Right over a full-screen picture have no limit: they skip, not scroll.

**A downloaded update** (`ui/UpdateBar.kt`, Nov 9). A row in the sidebar alone was easy to miss, as
the Music app's bar on Home was: the news sits in a green bar along the bottom of the guide (Down past
the last channel goes to its Update button), and at the bottom of the box Settings, Search and Lineup
open in, which keeps the highlight inside itself and so can't be left for the sidebar's Update row.
While a channel is full screen it's a small note in a corner of the picture (`UpdateNote`), shown only
while the channel banner is up (a zap or key press), so it never stays on the picture; nothing to
press there, the remote's keys being the player's. On a phone the touch bar's round Update button is on
every screen already.

**Channel logos** (`ui/ChannelIcon.kt`) load through the shared image loader (`HubImageLoader`, no
fade-in); a channel with no logo, or only the provider's shared placeholder, gets a category icon.

**The channel menu** (Select held, or a long press). On a TV it drops from the info box; on a touch
screen the programme on now shows above it. Favourite, Reorder (Up and Down move the row; Select, Left,
Right or Back put it down: the shared move mode), Channel number, Channel name ("Use original name"
undoes it), Add to category, Hide channel (back in Settings, Lineup).

**Search** (sidebar, or the remote's search key, which opens on the microphone). Type or speak; channels
(`SearchIndex.kt`) by name first, then programmes, each channel once, matched by the shared `SearchText` (accents and
punctuation don't matter, "3.1" finds the channel number, "#149" a provider number).

Where the hub gives this device its movies and shows, the same search (`SearchPanel.kt`) looks through On Demand too, there and in the guide
(Dec 23): "On TV" and "On Demand" as two groups, never one mixed list. The half it was
opened from is on top and kept to its best few until Show all; a channel number that's found puts On TV on
top in both. The words (`OnDemandState.search`) stay when going from one to the other
with search open. A channel picked in On Demand opens the guide on it (`GuideStart`); a title picked in the
guide opens its page, and Back returns to the results.
Search opens in the same box in both (`HeaderPanel`; Dec 23), over On Demand's rows with
its bar or sidebar still showing: the search key, tapping outside and Back work alike, and closing it
puts a TV's highlight back on the Search button.

## Settings

Settings and Search open as a box over the guide (`HeaderPanel`, Oct 3: they were pop-ups). On a TV it
reaches down to the sidebar's bottom with the guide hidden behind it (Oct 28); on a touch
screen it's as tall as what's in it, and tapping Settings or Search again closes it. Back or Left closes it.

- **Lineup**: the categories and channels this device shows (ticks; no country switches since Oct 4,
  the provider's country marks being too patchy). Back goes out of a group, then out of Lineup.
- **Sources**: Xtream Codes, M3U Playlist and HDHomeRun, each saying whether it's set up, each with its
  own box to add, change or remove it (Oct 25).
- **Categories**: your own sections of hand-picked channels, made under Live TV or Sports, listed as
  sections (key `custom:<name>`), placed by Arrange sections; Reorder works inside one
  (`ui/CustomCategories.kt`, `settings/CustomCategoriesStore.kt`).
- **Arrange sections**: the order of the sections in Live TV and in Sports (and, on a TV, of the two), with up and
  down buttons; and since Dec 24 On Demand's: that part amongst the other two, its places (My List, Movies,
  Shows), and the rows on each one's page. Saved per device as one list of keys (`SectionOrder`,
  `repository/SectionArrangement.kt`): what isn't there today keeps its place, what's new goes last, except
  Favorites, first until it's moved (`ui/ArrangeSections.kt`, `ui/ondemand/OnDemandOrder.kt`).
- **Media Hub**: the hub this device uses, joined by its address and install code or forgotten
  (`HubPanel`, `SourcePanels.kt`). No hub is built into the app: the same build works with anyone's
  hub, or none (shared `HubSettings`, `shared/platform.md`).
- **Send login to another device** (Sources, above).

## Watching: player, timeshift, MPEG-2

**Controls while watching**: Select pauses and plays, Left back 10 s, Right forward 30 s, Right held
goes to live, Channel Up and Down change channel; the remote's media keys too. "Behind live" shows on the
banner and in a corner. Each channel change stops the old stream first: the box's MPEG-2 decoder, kept
from an HD channel, showed nothing on an SD one.

**The small picture** (`ui/MiniPlayer.kt`, Sep 30). Back while watching goes to the guide
with the channel still on, small, top right, with rounded corners and no label; the info box grows to
its height. Select on that channel goes back to full screen; Back on the guide closes the picture and
stops the channel; leaving the app stops it.

- One video window for the whole app (`MainActivity`), under every screen, resized and never moved
  between windows, so it never blinks. Screens keep its space clear (`MiniPlayerSpace`).
- Pop-ups dim the screen themselves, leaving the picture bright (`SmallPictureScrim`); the keyboard
  resizes rather than pans (`adjustResize`), so the picture stays put.

**Pause, skip and live** (`player/timeshift/`). Every TS channel is recorded to the device as it's
watched (`TimeshiftRecording`) and played from the recording: still one connection, so channel changes
are as quick as playing the stream directly. HLS (.m3u8) plays directly, without pause.

- An hour is kept (Sep 30), in 16 MB files deleted oldest first; less if space runs low.
- Keyframes are indexed as the stream is written (the Rust core, `shared/core/src/ts.rs`): the seek map Media3's TS extractor
  lacks for a stream of unknown length (`TimeshiftExtractor`).
- Providers end a connection every few minutes. The recorder reconnects at once, whatever the player is
  doing, for up to 45 s (10 s for a channel that never started) before the player is told (Oct 4: it
  used to wait for the player, so "live" stood still while paused).
- The rejoiner (`ts.rs`) joins the new connection on: a stretch sent again is dropped and a restarted clock is
  moved on, so the recording never jumps back (`timeshift_rejoined how=continued|overlap_dropped|retimed`).
- A dropped stream is retried up to 5 times in a run of trouble (1.5 to 6 s apart); a channel that
  connects but sends no picture is given up after 15 s (`stream_no_picture`).

**The app's MPEG-2 decoder** (`player/mpeg2/`, `src/main/cpp`). Antenna channels are MPEG-2 with AC-3
sound; a device without an MPEG-2 decoder (a Samsung phone: sound over black) gets libmpeg2
(Android's software decoder, Apache 2.0, copied unchanged). It's listed after the device's renderer, so
the Onn boxes still decode in hardware (`c2.amlogic.mpeg2.decoder` in the log; the app's shows as
`libmpeg2`).

- It de-interlaces 1080i and 480i itself; a 16:9 flag on a 720x480 picture is applied by reporting its
  displayed width. A change of picture size rebuilds it in place (`nativeReinit`).
- Built for arm64-v8a, armeabi-v7a (both with NEON) and x86_64, about 120-150 KB each; 4 input and 4
  output buffers. The emulator reports a stride of 0 for YV12; the drawing code falls back to YV12's
  fixed layout.
- It draws from the processor, which keeps the screen's surface tied to it: the next H.264 channel's
  decoder couldn't start. After libmpeg2 the player gets a new surface (`LivePlayer.surfaceGeneration`).

**Sound** is always decoded on the device and sent out as plain audio, never passed through encoded:
passed through, the box's Dolby output was choppy on antenna channels (`PcmOnlyAudioSink`, Sep 30).

## On Demand

Movies and shows from the Media Hub (Dec 23: built in, not through add-ons). On Demand is always in the
sidebar (a phone's touch bar), with My List, Movies and Shows (Dec 31); the hub only decides
whether its own movies and shows are in it. Its owner allows that on the hub's page, device by device, because a
streaming account isn't to be shared; the app asks at every start (`OnDemandAccess`). Without them Movies and
Shows say "No sources", and so does playing something kept in My List or Continue Watching (`OnDemandRefused`).
It doesn't name the hub: other sources are to come (Dec 31). Search leaves On Demand out.

- **Everything comes from the hub** (`source/ondemand`, `/ondemand/`): rows, search, title pages, and the
  versions, which the hub gets from its own stream add-on. The hub key goes only to the hub, over TLS: a
  version's address is the hub's and sends the player on to the file, where the key doesn't follow.
- **My List** (`MyList`, Dec 24) is this device's own movies and shows, newest first, under
  Continue Watching: added on a title's page, or by holding Select (a finger) on a poster. Channels have
  Favorites instead; keep that name.
- **Posters** have no name under them (Dec 23). Only the episode is written in Continue Watching, and
  the kind and year in search. A title with no picture shows its initials.
- **Trailer** on a title's page opens YouTube (`Trailer.kt`). On a TV that's SmartTube by name, or the YouTube app without
  it, never a web browser: Android doesn't count SmartTube as YouTube's app and would open Downloader. With neither,
  the page says so. On a phone or tablet it's the YouTube app, or whatever opens web pages where there's none.
- **A title's page** (`TitleScreen`, `EpisodeCards`): on a TV and a phone sideways the picture is behind the
  page and a season's episodes are a row of cards, starting at the one that's next. On a phone upright the
  picture is across the top, behind the status bar, and the episodes are a list.
- **Versions** keep the hub's order: Play takes the first, or on a show the kind watched last.
  The Versions button, or Select held on an episode, lists them all. Ones that are only torrents aren't played.
- **What played** (`OnDemandRepository.played`): at the first picture the app tells the hub that this version works, and
  the hub tells its finder (the hub's `hub.md`, What played). A file that's gone the hub sees for itself.
- **Continue Watching** is the top row of My List and nowhere else (Dec 24). It is this
  device's own (`WatchProgress`); nothing is read from or written to Stremio.
  A place is kept after a minute and saved every 15 s; stopping in the last 5%, or the last
  10% with under 3 minutes left, counts as seen.
- **The player** (`TitlePlayer`) skips back 10 s and on 30 s, landing within 4 s of that (on a whole picture
  if one is near). The next episode starts by itself, three times at most with no key pressed.
  The live player is let go first (`beforePlaying`), so a box's decoders are never held by both.
- **Frame rate**: `FrameRateMatch` asks for the film's own; the box's "Match content frame rate" decides.
  Most films don't say theirs, so it's told from the first pictures' times as they're read. When the screen
  is going to switch, the film is held at its start until it has (4 s at most), so none of it plays to a
  black screen. `frame_rate_match`, `_switched` and `_not_switched` in the log.
- **Dolby Vision from a disc** (profile 7) plays as the HDR10 inside it where the device can't show it, and
  the player says so (`TitleExtractors`; `instead_of` in the `video_format` line). Profile 5 has no HDR10 in
  it, so it still can't be played without Dolby Vision.
- **Dolby Vision from a disc in full** (profile 7 FEL, Dec 28): on a 2026 Onn 4K Pro with kushmint's Dolby
  Vision FEL module (Magisk), the enhancement layer goes to the box's Dolby Vision core beside the base
  layer's decoder (`Fel.kt`: `FelAdapterFactory` on the device's video decoders, `DecodedAudioRenderersFactory`
  `felVideo`), and `TitleExtractors` leaves profile 7 as it is. The player is Felo's
  (`src/main/cpp/fel`: dvfelplay copied unchanged from signde/silo-android v0.3.0, GPL-2.0-or-later, and
  `fel_jni.cpp`, its JNI glue renamed), built by `src/main/cpp/fel/build.sh` (WSL or the laptop; it fetches libdovi 3.3.2 itself) and committed
  as `libfeljni.so` and `libdvfelplay.so` (armeabi-v7a). No kernel module is in the app: the Magisk module
  loads it and makes `/dev/dvfel`. Without the module, or anywhere else, `fel_available ready=false` and it's
  HDR10 as above. `dolby_vision_fel` in the log (`layer` fel or mel), `dolby_vision_fel_failed` on an error.
  Played on an Onn 4K Pro (Dec 31, a 2 minute profile 7.6 clip, TV off): `layer=fel`, no dropped
  frames, and the module paired all but a few frames with their enhancement layer
  (`su -c cat /sys/kernel/debug/dvfel/stats`, `bl paired`). Seen on a Dolby Vision TV the same day: a
  photo of the screen showed the parts that exist only in the extra layer. The picture isn't in
  screenshots, and a TV that drops the HDMI link pauses the film (`setHandleAudioBecomingNoisy`).
- **Subtitles** are white with a black outline, or as the device's own caption settings have them when those
  are on. Size is kept on the device; Timing (a quarter second a press) is for that film only
  (`ShiftedTextRenderer`). Size does nothing to PGS, which are pictures.
- **Blu-ray `.m2ts` files** have four bytes before every packet, which Media3 can't read past:
  `M2tsExtractor` takes them out. In these files Media3 doesn't read PGS subtitles, and of TrueHD plays
  only the Dolby Digital sent along with it.
- **Sound the device can't decode** (TrueHD on the boxes; also DTS and Dolby Digital on some phones) is decoded
  by FFmpeg, in the app: `libffmpegJNI.so`, built by `src/main/cpp/ffmpeg/build.sh` and committed, through
  Media3's own FFmpeg extension (`androidx/media3/decoder/ffmpeg`, kept as Google wrote it; our two fixes are
  marked in `ffmpeg_jni.cc`). The device's own decoders come first, and live TV doesn't use FFmpeg's
  (`ownSoundDecoders`). It comes out as plain channels, up to 7.1, with Atmos's overhead sounds
  mixed into them.
- **TrueHD passed through** (Dec 28, Dec 30): on a 2026 Onn 4K Pro (`jarvis2`), a film's TrueHD may go out still
  encoded, Atmos and all (`passThrough` in `DecodedAudioRenderersFactory` and `PcmOnlyAudioSink`), only where
  the box's own Surround sound setting chooses it: Manual with Dolby TrueHD ticked, or Always
  (`TitlePlayer.trueHdPassThrough`). Not left to Media3: the stock firmware lists TrueHD for HDMI even with
  nothing after the box to take it (Dec 29). It also needs a sound system that takes TrueHD over HDMI and
  kushmint's lossless sound module (Magisk). Without those the box decodes it with FFmpeg as above. Live TV is never passed through. `truehd_passthrough`
  (`chosen`, `surround_mode`) and `audio_output` (`encoding`, `passthrough`) in the log. Not yet tried.
- **A track that can't be played** (damaged) would wait on "Starting…" for good: after 15 s with plenty
  loaded and nothing playing, the player says to try another version (`on_demand_stuck` in the log).

## Phones and tablets

- **Upright** (`ui/UprightGuide.kt`, Oct 3): one line per channel with what's on now, the
  touch bar across the top, and the channel on across the top of the screen. Swiping right to left shows
  the guide by time, level with the list. TVs never see this (`LocalUpright` is only true on a touch screen).
- **Sideways**: no sidebar; the touch bar above the guide (the shared `Rail` as `TouchStyle.GROUPED_CHIPS`):
  round Settings and Search buttons (and Update), then one switch, Live TV, Sports and On Demand, a divider,
  and the open part's sections in a sliding row, all in one row (Dec 23); beside the small
  picture, where it's narrow, the sections go under the switch as they do upright. Each part keeps its own
  place in the list; a channel found in search opens the part it's in. The guide reaches the left edge.
- **On Demand has the same bar in the same place** (`TouchBar.kt`, Dec 23): the same
  switch, with My List, Movies and Shows after it. Sports is only on it when there are sports channels. A TV has its
  sidebar instead (`OnDemandPane`, in the guide's place). Settings from On Demand opens over the guide and closing it goes back.
- **Upright, the channel stays on across the top in On Demand** and on switching back (Dec 23),
  until a film or episode starts. Turned sideways there it goes full screen, and upright again it's On Demand
  as it was. Sideways and on a TV there's no room for it: On Demand stops the channel.
- With a channel on, the screen turns by how it's held even with rotation locked, so turning sideways
  always goes full screen; with nothing on, it follows the lock.
- No details box on a phone (nothing is highlighted while swiping; Oct 1). The screens keep
  clear of the status bar, which hides while watching. The navigation bar (Home, Back) is always hidden;
  a swipe up from the bottom edge shows it for a moment (Nov 1). A tap outside a pop-up closes it, as Back
  does (`Touch.kt`, `tapOutsideCloses`).
- A long press is Select held. Reorder shows Up, Down and Done buttons along the bottom. Dragging the
  guide sideways moves it through time (`ui/GuideSwipe.kt`).

## Start-up, updates and the network

- The list saved last time shows at once (`ListingCache`), and its guide is fetched straight away from
  each source, not after the slowest one answers (Oct 12: an expired provider held it up 10 s).
- The list is fetched again on return after an hour (event slots are renamed through the day).
- When the network comes back (`NetworkWatch`), a failed source, a failed channel and a failed update
  check are retried at once.
- Updates come from GitHub (the app's public release, `Updater.GITHUB`) through the shared `AppUpkeep`:
  a downloaded update shows the green Update
  button (along the bottom of the guide, in the box Settings opens, in the sidebar, or on a phone's touch
  bar) and installs when chosen; one that needs no one installs quietly when the app is left.
- `scripts/smoke.sh` starts channels with `adb shell am start -n app.tv/.ui.MainActivity --es play <number or name>`
  (`AppViewModel.playRequested`).

## Logging

Every channel change, error and minute of watching is logged (CONVENTIONS, Instrumentation), uploaded to
the hub (`server/hub.md`, Diagnostics). The ones to know:

- `channel_switch`, `channel_first_frame` (`ttff_ms`, decoders), `channel_playing` (`ms`),
  `channel_session` (watched, kbps, rebuffers, errors, dropped frames, decoders), `stream_bitrate`.
- `buffer_underrun`, `audio_underrun`, `dropped_frames`, `playback_health` each minute: the shared
  `PlaybackLog` (`shared/platform.md`), under `channel`.
- `stream_error`, `stream_recovered`, `stream_recovery_failed`, `stream_no_picture`.
- `channels_ready`, `channel_numbers_file`, `source_load_failed`, `source_from_saved`,
  `antenna_lineup`, `antenna_guide`, `hdhomerun_guide`, `playlist_channels`, `playlist_guide`.
- `on_demand_play`, `on_demand_first_frame` (`ms`), `on_demand_session` (as `channel_session`), `on_demand_finished`,
  `on_demand_cannot_decode`, `on_demand_track`, `versions_found`, `on_demand_access`, `on_demand_failed`, `on_demand_played_failed`,
  `trailer_opened`, `trailer_not_opened`.
- `on_demand_exit` (`range` the film's: sdr, hdr10, hlg, dolby_vision; `ended` by itself or left; `screen` in Hz), then
  `on_demand_exit_step` for each of `player_released`, `surface_gone` and `screen_rate` with its `ms` since: the order a
  film's picture is taken down in (`PictureExit`). For finding out why a box sometimes stays in Dolby Vision
  afterwards. The app isn't allowed to read the HDMI output, so on a rooted box the `hdr-watch.sh` script notes that
  side when it sees `on_demand_exit`.
- `timeshift_*`, `frame_stats`, `channel_list_shown`, `play_requested`.

What each "carry on and log" spot catches is what actually goes wrong: the network or a file (`IOException`),
an answer the app can't read (`IllegalArgumentException`: JSON parsing throws it, and the caches' field readers
read a damaged file as that rather than crashing on it), a time that isn't one (`DateTimeException`), an Xtream
login's own refusals (`XtreamException`), a cipher the box hasn't got (`GeneralSecurityException`). Nothing
catches `Exception` (Nov 12: the last 12 findings of the detekt baseline), so a failure nothing here expected
still shows up in the log as a crash rather than quietly.
