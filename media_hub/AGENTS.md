# Media Hub (`hub/`)

Read `hub/hub.md` first (every file, endpoint and setting), then `docs/ROADMAP.md`. `hub/README.md` is
what someone installing the add-on reads: keep it true when the options or endpoints change.

Things a newcomer trips on:

- Rust since 0.31.0 (Dec 14; the Go hub is in git history before that). `src/` has one module per area:
  apps and updates, access and pairing, antenna, music (library, fetch), catalog (the record keeper),
  stremio, admin. `cargo test` runs everything, mock servers included, on any machine.
- Same endpoints, JSON fields, files and hub log lines as the Go hub: the apps, the Sorter, the PC scripts
  and Home watch read them. Change one only together with its readers. Where Go walked a map, Rust keeps
  a fixed order (sorted), so answers don't change between runs.
- The image is built from a binary made on the PC (`Dockerfile` says how); the Pi has no Rust toolchain.
  Bump `version` in `Cargo.toml` for every deploy (the hub logs it and shows it on its page).
- Both apps use the hub: the TV app the antenna relay, logins and updates; the Music app the library
  and getting music. Say which app a hub change is for in the commit.
- The TorBox, NZBgeek and TMDB keys are in options.json, typed in by whoever runs the hub: never print
  them, never send them to the apps, `redact` them in anything logged.
- Deploy only when asked: a deploy restarts the hub for everyone using it.
- Streams are four separate cogs (finder, sorter, record keeper, feedback; hub.md "The stream system:
  four cogs"). Fit every change to one cog and keep them talking only through their interfaces.

## Phone notices (`src/notify.rs`)

The same rule in the owner's Pi apps (Media Hub, Home watch, Home upkeep):

1. Notices go to ntfy: POST the message to `NTFY_URL` (the topic's URL) with a `Title` header.
2. Quiet: while `<share>/phone-quiet-until.txt` holds an RFC 3339 time with a zone still to come, nothing
   is sent (logged instead). Missing file, bad text, or a time without a zone means not quiet.
3. A failure to notify is logged, never crashes the hub.
