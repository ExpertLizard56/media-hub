//! What the Kotlin side calls (app.tv.core.Native and app.music.core.Native). Text goes both ways as Java strings; lists
//! come back as text records (see `out`). A failure is thrown as java.io.IOException with its
//! message. Long-lived work (an XMLTV guide being read, a recording) is a handle: a pointer in a
//! long, freed by its finish/close call.

use jni::JNIEnv;
#[cfg(feature = "tv")]
use jni::objects::JByteArray;
use jni::objects::JString;
#[cfg(feature = "tv")]
use jni::sys::jint;
use jni::sys::jstring;

#[cfg(feature = "music")]
mod music;
#[cfg(feature = "tv")]
mod tv;

pub(crate) fn text(env: &mut JNIEnv, s: &JString) -> String {
    if s.is_null() {
        return String::new();
    }
    env.get_string(s).map(Into::into).unwrap_or_default()
}

pub(crate) fn string(env: &mut JNIEnv, s: &str) -> jstring {
    env.new_string(s)
        .map(|j| j.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

/// The answer, or the error thrown as an IOException.
pub(crate) fn give(env: &mut JNIEnv, result: Result<String, String>) -> jstring {
    match result {
        Ok(s) => string(env, &s),
        Err(e) => {
            let _ = env.throw_new("java/io/IOException", e);
            std::ptr::null_mut()
        }
    }
}

#[cfg(feature = "tv")]
/// The first `n` bytes of a Java byte array, read in place (no copy) where the VM allows.
pub(crate) fn with_bytes<R>(
    env: &mut JNIEnv,
    bytes: &JByteArray,
    n: jint,
    f: impl FnOnce(&[u8]) -> R,
) -> R {
    let n = n.max(0) as usize;
    match unsafe { env.get_array_elements_critical(bytes, jni::objects::ReleaseMode::NoCopyBack) } {
        Ok(elements) => {
            let all: &[i8] = &elements;
            let slice =
                unsafe { std::slice::from_raw_parts(all.as_ptr() as *const u8, n.min(all.len())) };
            f(slice)
        }
        Err(_) => f(&[]),
    }
}

/// A call taking Java strings and giving one back (or throwing).
#[macro_export]
macro_rules! text_fn {
    ($name:ident, |$env:ident $(, $arg:ident)*| $body:expr) => {
        #[unsafe(no_mangle)]
        pub extern "system" fn $name<'l>(mut $env: jni::JNIEnv<'l>, _: jni::objects::JClass<'l> $(, $arg: jni::objects::JString<'l>)*) -> jni::sys::jstring {
            $(let $arg = $crate::android::text(&mut $env, &$arg);)*
            let result = $body;
            $crate::android::give(&mut $env, result)
        }
    };
}
