//! The apps' shared core, with no screen code, built in modes like the Pi's backstage: each app
//! builds the library with only its own mode (cargo feature `tv` or `music`), so neither carries
//! the other's code. The Kotlin apps keep the screens, the players (media3) and the network
//! (OkHttp), and call in here through `android/` (each app's `Native.kt` has the same list).
//!
//! - `tv`: channel lists and guides read from every source, and the live-stream work behind
//!   pausing and skipping (timeshift).
//! - `music`: the hub's library list and the copy kept on the phone.

pub mod out;

#[cfg(feature = "tv")]
pub mod m3u;
#[cfg(feature = "music")]
pub mod music;
#[cfg(feature = "tv")]
pub mod ts;
#[cfg(feature = "tv")]
pub mod tuner;
#[cfg(feature = "tv")]
pub mod xmltv;
#[cfg(feature = "tv")]
pub mod xtream;

#[cfg(target_os = "android")]
mod android;
