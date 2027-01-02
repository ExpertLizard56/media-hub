# TV app (`tv/`)

Read `tv/tv.md` first (what's here and why).

Things a newcomer trips on:

- Install and judge the **release** build only (`scripts/install.sh`, `scripts/smoke.sh tv`): debug
  Compose is several times slower on the Onn boxes, so a debug build "feels" broken when it isn't.
- Keep each list row to one accessibility node and no per-frame animation in rows: the boxes run
  accessibility services, and Compose rebuilds semantics as lists scroll (see ChannelListRow). Measure
  with `scripts/scrollbench2.sh` before and after.
- `-Ptv.hideDeviceMpeg2=true` is for testing the app's own MPEG-2 decoder on the emulator only; never
  publish that build (`scripts/publish-update.sh` builds without it).
- The UI never imports a `source/` package; it talks to `repository/` only (CONVENTIONS, Layering).
- The boxes are watched by people: check nobody's
  using one before testing (smoke.sh refuses an awake box with another app in front unless `FORCE=1`).
- Ask before publishing (`scripts/publish-update.sh`): every box updates itself from it.
