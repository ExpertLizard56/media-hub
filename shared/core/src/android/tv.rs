//! The TV mode's calls (app.tv.core.Native).

use super::{give, string, text, with_bytes};
use crate::text_fn;
use crate::{m3u, out, ts, tuner, xmltv, xtream};
use jni::JNIEnv;
use jni::objects::{JByteArray, JClass, JString};
use jni::sys::{jbyteArray, jint, jlong, jlongArray, jstring};

text_fn!(Java_app_tv_core_Native_m3u, |env, body| m3u::read(&body));
text_fn!(
    Java_app_tv_core_Native_xtreamAuth,
    |env, body| xtream::auth(&body)
);
text_fn!(
    Java_app_tv_core_Native_xtreamChannels,
    |env, categories, streams, prefix, formats| xtream::channels(
        &categories,
        &streams,
        &prefix,
        &formats
    )
);
text_fn!(Java_app_tv_core_Native_antennaChannels, |env, body, hub| {
    tuner::hub_channels(&body, &hub)
});
text_fn!(Java_app_tv_core_Native_antennaGuide, |env, body, wanted| {
    tuner::hub_guide(&body, &out::wanted(&wanted))
});
text_fn!(Java_app_tv_core_Native_tunerDiscover, |env, body| Ok::<
    _,
    String,
>(
    tuner::discover(&body)
));
text_fn!(
    Java_app_tv_core_Native_tunerChannels,
    |env, lineup, logos| tuner::tuner_channels(&lineup, &logos)
);
text_fn!(Java_app_tv_core_Native_tunerGuide, |env, pages, wanted| {
    let pages: Vec<&str> = pages.split('\u{0}').filter(|p| !p.is_empty()).collect();
    tuner::tuner_guide(&pages, &out::wanted(&wanted))
});

#[unsafe(no_mangle)]
pub extern "system" fn Java_app_tv_core_Native_tunerLatestEnd<'l>(
    mut env: JNIEnv<'l>,
    _: JClass<'l>,
    page: JString<'l>,
) -> jlong {
    let page = text(&mut env, &page);
    tuner::latest_end(&page).unwrap_or(0)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_app_tv_core_Native_xtreamGuide<'l>(
    mut env: JNIEnv<'l>,
    _: JClass<'l>,
    body: JString<'l>,
    channel_id: JString<'l>,
    from: jlong,
    until: jlong,
) -> jstring {
    let (body, id) = (text(&mut env, &body), text(&mut env, &channel_id));
    let result = xtream::guide(&body, &id, from, until);
    give(&mut env, result)
}

// XMLTV guides, read as they download (they run to hundreds of MB).

#[unsafe(no_mangle)]
pub extern "system" fn Java_app_tv_core_Native_xmltvOpen<'l>(
    mut env: JNIEnv<'l>,
    _: JClass<'l>,
    wanted: JString<'l>,
    from_ms: jlong,
    until_ms: jlong,
) -> jlong {
    let wanted = out::wanted(&text(&mut env, &wanted));
    Box::into_raw(Box::new(xmltv::Guide::new(wanted, from_ms, until_ms))) as jlong
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_app_tv_core_Native_xmltvFeed<'l>(
    mut env: JNIEnv<'l>,
    _: JClass<'l>,
    handle: jlong,
    bytes: JByteArray<'l>,
    n: jint,
) {
    let guide = unsafe { &mut *(handle as *mut xmltv::Guide) };
    with_bytes(&mut env, &bytes, n, |data| guide.feed(data));
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_app_tv_core_Native_xmltvFinish<'l>(
    mut env: JNIEnv<'l>,
    _: JClass<'l>,
    handle: jlong,
) -> jstring {
    let guide = unsafe { Box::from_raw(handle as *mut xmltv::Guide) };
    let s = guide.finish();
    string(&mut env, &s)
}

// Timeshift recordings.

struct Recording {
    recorder: ts::Recorder,
    out: Vec<u8>,
}

fn recording<'a>(handle: jlong) -> &'a mut Recording {
    unsafe { &mut *(handle as *mut Recording) }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_app_tv_core_Native_tsOpen<'l>(_: JNIEnv<'l>, _: JClass<'l>) -> jlong {
    Box::into_raw(Box::new(Recording {
        recorder: ts::Recorder::default(),
        out: Vec::with_capacity(64 * 1024),
    })) as jlong
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_app_tv_core_Native_tsClose<'l>(
    _: JNIEnv<'l>,
    _: JClass<'l>,
    handle: jlong,
) {
    if handle != 0 {
        drop(unsafe { Box::from_raw(handle as *mut Recording) });
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_app_tv_core_Native_tsReconnected<'l>(
    _: JNIEnv<'l>,
    _: JClass<'l>,
    handle: jlong,
    gap_ms: jlong,
) {
    recording(handle).recorder.reconnected(gap_ms);
}

/// The bytes to record from this read, in one array (empty if none yet). The offsets of the
/// keyframes found count them as written.
#[unsafe(no_mangle)]
pub extern "system" fn Java_app_tv_core_Native_tsFeed<'l>(
    mut env: JNIEnv<'l>,
    _: JClass<'l>,
    handle: jlong,
    bytes: JByteArray<'l>,
    n: jint,
) -> jbyteArray {
    let r = recording(handle);
    with_bytes(&mut env, &bytes, n, |data| {
        r.recorder.feed(data, &mut r.out)
    });
    r.recorder.wrote(r.out.len());
    env.byte_array_from_slice(&r.out)
        .map(|a| a.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

/// Keyframes found since the last call: offset, time (µs), offset, time, …
#[unsafe(no_mangle)]
pub extern "system" fn Java_app_tv_core_Native_tsKeyframes<'l>(
    env: JNIEnv<'l>,
    _: JClass<'l>,
    handle: jlong,
) -> jlongArray {
    let r = recording(handle);
    let Ok(array) = env.new_long_array(r.recorder.keyframes.len() as i32) else {
        return std::ptr::null_mut();
    };
    let _ = env.set_long_array_region(&array, 0, &r.recorder.keyframes);
    r.recorder.keyframes.clear();
    array.into_raw()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_app_tv_core_Native_tsLatestUs<'l>(
    _: JNIEnv<'l>,
    _: JClass<'l>,
    handle: jlong,
) -> jlong {
    recording(handle).recorder.indexer.latest_us
}

/// Rejoins finished since the last call, a line each: how, jump (ms), bytes dropped.
#[unsafe(no_mangle)]
pub extern "system" fn Java_app_tv_core_Native_tsRejoins<'l>(
    mut env: JNIEnv<'l>,
    _: JClass<'l>,
    handle: jlong,
) -> jstring {
    let r = recording(handle);
    let lines: String = r
        .recorder
        .rejoins
        .drain(..)
        .map(|(how, jump, dropped)| format!("{}\t{jump}\t{dropped}\n", how.name()))
        .collect();
    string(&mut env, &lines)
}
