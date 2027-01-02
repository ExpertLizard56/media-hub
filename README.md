# Media Hub

Live TV from an antenna and your own music library, on your own network, with no cloud account in between. A small
server (Rust, in Docker) and two Android apps that use it, all in this repository:

| Folder | What it is | Runs on |
| --- | --- | --- |
| `server/` | The Media Hub itself | Any 64-bit Linux machine at home, such as a Raspberry Pi |
| `tv/` | TV app: live TV from an antenna (HDHomeRun) or online playlists, with a guide and pause, and On Demand from the hub | Android TV boxes, phones, tablets |
| `music/` | Music app: the hub's music library, downloads, smart shuffle | Phones and tablets |
| `shared/` | Code both apps are built on | |
| `scripts/` | Building, publishing and testing the apps | |

The finished apps are in the [releases](https://github.com/ExpertLizard56/media-hub/releases) here, and update themselves from
there. Each version's code is tagged here (`tv-<version>`, `music-<version>`), starting with the next versions.

## What the hub does

- **Pairs an app with an install code.** No hub is built into the apps: each device you own is paired
  with yours. The hub's page shows an address and an install code; the app's "Connect to a Media
  Hub" takes both. Each app that pairs gets a key of its own, which can be blocked or removed on its
  own, and learns the hub's address on the internet if you set one.
- **Hands out and updates the apps.** The newest TV app can be installed from the hub's address (so a
  new box, stick or phone needs no downloader), and a paired app checks the hub for a newer version and
  updates itself.
- **Keeps the apps' logs.** Each device sends its event log (start-ups, playback health, network,
  crashes, and so on) to the hub, kept for 30 days per device and downloadable whole from the hub's
  page. The hub's own log (tuners, signal, music, connections) sits beside it.
- **Relays antenna channels.** With an HDHomeRun tuner on your network, the hub hands its lineup and
  guide to the TV app and passes the channels through, one tuner shared by everyone watching the same
  channel. Nothing is transcoded.
- **Serves a music library.** Every MP3, FLAC, WAV, M4A, AAC, OGG and Opus file you put in
  `/share/media-hub/music` becomes a library the Music app can browse and play, with covers, waveforms
  for its progress bar and smaller copies for phones away from home. The app can also remove songs and
  albums, which deletes their files here.
- **Gets albums, if you want it to.** Optional: with your own TorBox and NZBgeek keys, the hub looks an
  album up on MusicBrainz, finds it on Usenet and puts it in the music folder, tagged.

Nothing leaves your network except what you ask for: MusicBrainz lookups, and the album fetches with
your keys. The keys stay on the hub and are never sent to an app.

## Installing the hub

The hub runs in Docker on any 64-bit Linux machine on your home network (a Raspberry Pi is plenty).

1. Build the binary from `server/`: `cargo build --release` on the machine itself, or from another
   computer `cargo zigbuild --release --target aarch64-unknown-linux-musl` (a Pi) or
   `x86_64-unknown-linux-musl` (a PC).
2. Put the binary (named `media-hub`) beside `server/Dockerfile` and build the image:
   `docker build -t media-hub .`
3. Run it on the host network (antenna discovery is a broadcast) with three folders:

   ```yaml
   services:
     media-hub:
       image: media-hub
       network_mode: host            # port 8765, and https_port if you set one
       restart: unless-stopped
       environment:
         TZ: America/New_York        # your time zone
       volumes:
         - ./share:/share            # the hub's files, in share/media-hub
         - ./ssl:/ssl:ro             # only for https_port
         - ./data:/data              # options.json
   ```

4. Write your settings in `data/options.json` (all optional, see below), for example
   `{"remote_address": "", "hdhomerun": ""}`, and start it.
5. Open `http://<the machine>:8765/admin/` through a reverse proxy that signs you in (see "The hub's
   page" below). It shows the address to type into the apps and an install code.

## Options

In `options.json` (the `/data` folder); they're read when the hub starts, so restart it after a change.

| Option | What |
| --- | --- |
| `hdhomerun` | The HDHomeRun's address on your network (an IP or a name). Empty finds it automatically with SiliconDust's discovery broadcast, which is what most people want. |
| `remote_address` | The address apps should use when they're away from home, as `name:port` (the name your router's dynamic DNS keeps pointed at your internet address, with the port you forward to the hub). Empty means the hub is used at home only. |
| `https_port` | Optional. A second port that serves the same hub over HTTPS, for a certificate from a real certificate authority (for a reverse proxy, or a browser that needs a certificate it trusts). `0` turns it off. It needs `https_domain` as well. |
| `https_domain` | Optional. The folder of the HTTPS certificate in `/ssl`: the hub uses `/ssl/<https_domain>/fullchain.pem` and `privkey.pem`. Needed with `https_port`. A renewed certificate is used within a minute, without restarting the hub. |
| `tmdb_api_key` | Optional. A TMDB API key (or read access token) for the catalog: rows of movies and shows refreshed daily, for the TV app's On Demand, and which a home-network-only Stremio add-on at `/stremio/manifest.json` shows for testing. Empty turns it off. |
| `stream_addon` | Optional. The address of a Stremio stream add-on (`http://<address>:<port>`) the hub gets versions of movies and shows from, for the TV app's On Demand. Needs `tmdb_api_key` too. Each device has to be allowed on the hub's page first. Empty turns it off. |
| `plays_to` | Optional. An address (`http://<address>:<port>`) told which of those versions really played: `POST /played` with `{"plays":[{"hash","worked","at"}]}`. For links ending in `/play/<hash>`. Empty turns it off. |
| `torbox_api_key` | Optional. Your TorBox API key (TorBox, Settings, API), for getting albums: TorBox does the Usenet downloading. |
| `nzbgeek_api_key` | Optional. Your NZBgeek API key (your profile there), which searches Usenet for the albums. |

Both keys are needed for album fetching, and both stay on the hub: the apps never see them, and they're
taken out of anything logged or shown.

## The port, and where the files go

- **Port 8765**, HTTP and TLS on the same port. At home nothing needs a key; from outside, an app pairs
  first and uses its own key over TLS with the hub's own certificate (made on first start, kept in
  `/share/media-hub/tls`). Only what a new device needs to get in is allowed over plain HTTP.
- **An optional HTTPS port.** With `https_port` and `https_domain` set, the same hub is also served
  over HTTPS on that port, using the certificate in `/ssl/<https_domain>/` (kept up to date by
  whatever renews it; a new certificate is used within a minute). Port 8765 keeps working as
  before, and the same access rules apply on both. On the host network the new port needs nothing
  else.
- **`/share/media-hub/`** holds everything:
  `music/` (your audio files, the only part you put there), `updates/` (the app versions handed out),
  `diagnostics/` (each device's log and the hub's own), `music-mobile/` and `music-waves/` (made from
  your music, rebuilt if lost), `covers/`, plus `access.json`, `devices.json` and `tls/`.
- **Back it up.** Keeping a copy of `tls/` and `access.json` matters most: without them the hub makes new
  keys and a new certificate, and every device has to pair again.
- **Music conversions** (the small copies and waveforms) use ffmpeg at the lowest priority and happen
  once per track, so playing music doesn't keep the machine busy.

## The hub's page, and endpoints

The hub's page (`/admin/`) shows the install code, every device with its logs, and the hub's log by
section. It answers only a reverse proxy on the same machine that has signed you in and names you in
an `X-Remote-User-Id` header (Caddy with a login, for example), so nobody else on the network can open
it. The apps use `/pair/<code>`, `/update/`, `/install`, `/music/...`, `/diagnostics`, `/share/...`
and the `/antenna/...` relay; `server/hub.md` lists them all.

## Building the apps

You need JDK 17 or later, the Android SDK and NDK, CMake, and Rust with the Android targets
(`shared/core/rust.gradle.kts`). Put your SDK's folder in `local.properties` as `sdk.dir=...`, then:

    ./gradlew :tv:assembleRelease :music:assembleRelease

Without a signing key of your own the build uses the debug key, so it can't be installed over a published version.

The libraries in `tv/src/main/jniLibs` are built from source by `tv/src/main/cpp/fel/build.sh` (Dolby Vision full
enhancement layer player) and `tv/src/main/cpp/ffmpeg/build.sh` (FFmpeg n6.1.7, unchanged, without its GPL parts).

## Licence

MIT, see `LICENSE`, except for the parts below.

The Dolby Vision player, everything in `tv/src/main/cpp/fel` and the two libraries built from it (`libfeljni.so` and
`libdvfelplay.so`), is GPL version 3, see `tv/src/main/cpp/fel/LICENSE`. Its `dvfelplay` folder is from
[silo-android](https://github.com/signde/silo-android) v0.3.0, which is GPL version 2 or later. The finished TV app
has this player in it, so the app file as a whole is under GPL version 3. The Music app and the hub don't.

Other parts by others keep their own licences:

- libdovi, linked into the player: MIT (`tv/src/main/cpp/fel/LIBDOVI-LICENSE`)
- `tv/src/main/cpp/libmpeg2`: Android Open Source Project, Apache-2.0
- `tv/src/main/cpp/ffmpeg/ffmpeg_jni.cc` and `androidx/media3/decoder/ffmpeg`: AndroidX Media3, Apache-2.0
- FFmpeg, in `libffmpegJNI.so`: LGPL-2.1-or-later
