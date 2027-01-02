# Music app (`music/`)

Read `music/music.md` first (what's here and why).

Things a newcomer trips on:

- Test on the `livetv_phone` emulator: `adb -s emulator-5554 ...`, never plain `adb -e` (with a TV
  box connected over the network, `-e` can install Music on the box). Start it with
  `~/Android/Sdk/emulator/emulator.exe -avd livetv_phone`; it reaches the hub at home.
  `scripts/smoke.sh music` is the usual check; on Git Bash set `MSYS_NO_PATHCONV=1` before
  `adb shell` paths like `/sdcard/...`.
- The library is the hub's: nothing is read from the phone's own music. A change to what a song is
  (tags, names, album.json) is a hub change (`server/src/music/`, `server/hub.md`), made with a version
  bump in `server/Cargo.toml`.
- Positions: read them only through `PlayerConnection.position` (it filters the controller's stale
  ones after a seek). Don't add a hold in the UI: that's what made the bar jump back (Oct 13).
- `PlaybackDiagnostics` sits on the shared `PlaybackLog` (`platform-player`); a change there is a
  change to the TV app too: build both.
- No play counts on screen, on purpose. Ask before publishing (`scripts/publish-update.sh music`).
