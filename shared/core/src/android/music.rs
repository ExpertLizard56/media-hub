//! The Music mode's calls (app.music.core.Native).

use crate::music;
use crate::text_fn;

text_fn!(
    Java_app_music_core_Native_library,
    |env, body, base, away| music::library(&body, &base, away == "1")
);
text_fn!(Java_app_music_core_Native_saved, |env, body| music::saved(
    &body
));
