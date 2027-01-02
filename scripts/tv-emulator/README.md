# TV box emulators: one per Onn model, tuned to the real box

Test TV-box work on an emulator that behaves like the box, not on the boxes people watch. Each Onn
model is a **profile** (`profiles/<name>/`): what the real box is, measured by reading from it only,
and how its emulator is set up and slowed to match it. Nothing in these scripts presses a key on a
real box, wakes it, or puts anything on its screen: people are watching them. Everything with keys runs on the emulators.

| Profile | Box | Chip, graphics | Emulator |
| --- | --- | --- | --- |
| `onn-4k-pro-s905x5m` | Onn 4K Pro, 2026 (`jarvis2`) | S905X5M 4x2.5 GHz, Mali-G310 | `onn_s905x5m`, emulator-5556 |
| `onn-4k-pro-s905x4` | Onn 4K Pro, 2024 (`SNA`) | S905X4 4x2.0 GHz, Mali-G31 | `onn_s905x4`, emulator-5558 |

Both: Android 14, 3 GB, 1920x1080 at density 320, 32-bit apps (armeabi-v7a), the CleanYourTV launcher.

## Use

```
scripts/tv-emulator/start.sh onn-4k-pro-s905x4          # the emulator, at the box's speed
scripts/tv-emulator/start.sh onn-4k-pro-s905x4 --free   # full speed (smoothness checks, below)
scripts/tv-emulator/stop.sh onn-4k-pro-s905x4
adb -s emulator-5558 ...                                 # install, test, press keys: it's an emulator
scripts/tv-emulator/decodecheck.sh onn-4k-pro-s905x4 ch:41.1   # video on the real box's chip, invisibly
scripts/tv-emulator/avcheck.sh onn-4k-pro-s905x5m              # TrueHD passthrough and Dolby Vision FEL readiness, invisibly
```

## Your own addresses

Two files that aren't in git say where your own things are:

- `profiles/<name>/box.local`: `BOX_IP=<the real box's address>`. `capture.sh` writes it; `create.sh`,
  `decodecheck.sh` and `avcheck.sh` read from that box.
- `local.conf`, each line only if you use it: `HDHOMERUN=<tuner's address>` (antenna clips),
  `HUB_SSH="user@address"` and `HUB_DIAGNOSTICS=<folder>` (`boxframes.sh`), `SKIP_APPS="<package> ..."`
  (apps on the box that must not run on an emulator).

## A new Onn model (or a box that changed)

```
scripts/tv-emulator/capture.sh <box-ip> onn-<model>-<chip>   # read-only; benchmarks wait while it plays
scripts/tv-emulator/boxframes.sh onn-<model>-<chip>           # its real smoothness, from the hub's logs
echo "PORT=5560" >> scripts/tv-emulator/profiles/onn-<model>-<chip>/emu.conf   # a free port per profile
scripts/tv-emulator/create.sh onn-<model>-<chip>              # the emulator, the box's apps and settings
scripts/tv-emulator/calibrate.sh onn-<model>-<chip>           # its speed (5 min, PC otherwise quiet)
```

Then set the TV app's source on the emulator and commit the profile.
`create.sh` downloads the Google TV system image for the box's Android version if it's missing (the
boxes' 14 is `system-images;android-34;google-tv;x86`: 2 GB, 8 GB unpacked).

## Real boxes in the background: for what the emulators can't do

Where the emulator can't stand in, use the real box's own hardware, as long as
it runs in the background and nothing shows, plays or switches on its TV. Today that's decoding:
`decodecheck.sh` decodes a stream's picture and sound on the box's own chips (`Bench decode` and
`Bench audio` with `app_process`), on any box. Other checks of the same kind
are fine: reading (`getprop`, `dumpsys`, files) and `app_process` programs that draw nothing and make
no sound. Wait while a box is playing (`box_busy` in `lib.sh`): the work could make it stutter. Never
keys, `am start`, waking it, or anything that shows on screen.

`avcheck.sh` reads, from a 2026 box, what TrueHD passthrough and Dolby Vision FEL need (tv.md, On
Demand): which audio HAL is mounted (stock, or kushmint's patched one), the 192 kHz helper, whether
TrueHD is in the audio policy (stock firmware lists it too), `/dev/dvfel` and its kernel module, the Dolby Vision decoders and their
profiles (`Bench dolbyvision`), and the app's last `audio_output` and `dolby_vision_fel` lines.
`PATCH_CHECK=<ONN4k-Lossless-Audio folder>` also checks, while the HAL is stock, that kushmint's
patch script makes exactly the patched HAL his module mounts.

## What matches, and how

- **What's on it**: the box's own apps copied from the box, the apps it removed and turned off, its
  home screen, key services and screensaver (`create.sh`). Never copied: the apps in `SKIP_APPS`.
- **Screen, memory, cores**: the AVD's settings from the profile.
- **Processor speed**: `throttle.ps1` pauses the emulator's virtual cores for a share of every 4 ms
  (`RUN` in `emu.conf`), found by `calibrate.sh` against the box's benchmark (`bench/Bench.java`,
  run with `app_process`: invisible on the box). The emulator's processor is a different kind (x86,
  wider math units), so tests slow unevenly: after calibration memory-heavy work is within ~10-20%,
  general logic ~20-40% slower than the box, text handling ~40% faster, floating-point math ~70%
  faster. `compare.sh <profile>` prints it test by test.
- **Network**: a box on 100 Mb Ethernet gets 100 Mb on its emulator; Wi-Fi is left as is.

## What doesn't, and what to do instead

- **Wi-Fi while asleep**. The emulators are on a virtual wired network and have no Wi-Fi chip, so they
  can't show what a box's does: asleep, its chip (rtl8852bs) ignores app scan requests and doesn't rejoin
  after its access point restarts.
  Test that only on a real box, by turning the access point's radios off for a minute while it sleeps.
- **Smoothness (frames)**. The emulator draws by sending each frame's commands out to the PC's
  graphics card, work a box's graphics chip does itself, so its screen is less smooth than a box's
  even at full speed: the TV app's channel list scrolls at ~21-26 ms a frame on it (p50) against the
  boxes' 17-19 ms in real use (`boxframes.sh`). Slowed to box speed it's 50+ ms. So check smoothness
  with `start.sh --free` and `uibench.sh`: smooth there is smooth on a box. Only the virtual cores
  are slowed, never its graphics threads (pausing those too was far worse).
- **Video and sound decoding**. The boxes decode in hardware (Amlogic `c2.amlogic.*`, every antenna
  format, MPEG-2 and Dolby AC-3 sound included); the emulator decodes MPEG-2 in software, H.264/HEVC on
  the PC's graphics card, and has no AC-3 decoder at all. So don't judge decoding on the emulator:
  `decodecheck.sh` sends the stream to the real box's chips and decodes picture and sound there in the
  background, no app, picture or sound, on any box, and prints both. AC-3 on the
  S905X4 box: 9x playing speed. Measured Nov 1 (`decode.txt`): the boxes give the first picture in 50-80 ms and decode
  120-180 frames a second, 4-6 times what live TV needs; the emulator 110-145 ms and ~120 fps.
- **Channel changes** come out about the same, so the TV app needs nothing special on the emulators
  (Nov 1): antenna changes take ~1.2 s on the boxes (median of the logged `channel_first_frame`), of
  which the video chip is 50-80 ms; the S905X4 emulator at box speed took 1.0-1.9 s (about 1.5).
  A switch making the app wait as long as a box's chip was looked at and dropped: the emulator is
  already the slower one, and a wait can only add.
- **Antenna TV sound**: antenna channels' sound is AC-3 (Dolby), which the boxes decode in hardware and
  Google's emulator can't decode at all, so channels play silent there (`audio_decoder=null`). Sound
  is checked on a box, or with `decodecheck.sh`-style tests of the audio track if that's ever needed.
- **App memory limits**: the emulator gives apps 192 MB (576 large) and the boxes 256 (384). It can't
  be changed (no root on Google's TV images); stricter for most apps.
- **HDMI-CEC, the TVs, sleep and Wi-Fi drops**: real boxes only.

## Files in a profile

`profile.conf` (the box), `emu.conf` (AVD, PORT, RUN), `bench.txt`, `codecs.txt`, `decode.txt`,
`frames.txt`, `apps-on/off/removed.txt`, `settings.txt`. Not in git: `box.local`, `local.conf`, `emu-*.txt` (the emulator's
last results), `clips/` (antenna recordings: broadcast TV), `bench/build/`.
