//! The functions of `VoiceBridge.kt`. A handle is a number of a table and not an address: a call after the end finds
//! nothing instead of touching freed memory. No panic crosses to Java.

use crate::engine::{Call, Engine};
use crate::intent::parse_best;
use crate::mel::STEP;
use crate::rank::{rank, Request};
use jni::objects::{JByteBuffer, JClass, JString};
use jni::sys::{jint, jlong, jstring};
use jni::JNIEnv;
use std::collections::HashMap;
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::sync::{Arc, Mutex, MutexGuard};

type Shared = Arc<Mutex<Engine>>;

static ENGINES: Mutex<Option<(jlong, HashMap<jlong, Shared>)>> = Mutex::new(None);

const FAILED: jint = -1;

fn unpoisoned<T>(lock: &Mutex<T>) -> MutexGuard<'_, T> {
    lock.lock().unwrap_or_else(|e| e.into_inner())
}

fn engine(handle: jlong) -> Option<Shared> {
    unpoisoned(&ENGINES).as_ref()?.1.get(&handle).cloned()
}

fn guarded<T>(failed: T, run: impl FnOnce() -> Option<T>) -> T {
    catch_unwind(AssertUnwindSafe(run))
        .ok()
        .flatten()
        .unwrap_or(failed)
}

/// The samples of a direct buffer. None if it is not direct, not aligned or smaller than asked.
fn samples<'a>(env: &JNIEnv, buffer: &'a JByteBuffer, count: usize) -> Option<&'a mut [i16]> {
    let address = env.get_direct_buffer_address(buffer).ok()?;
    let capacity = env.get_direct_buffer_capacity(buffer).ok()?;
    if address.is_null() || address as usize % 2 != 0 || count.checked_mul(2)? > capacity {
        return None;
    }
    // SAFETY: checked above, and `VoiceEngine` uses each buffer in one thread, which waits for this call.
    Some(unsafe { std::slice::from_raw_parts_mut(address.cast::<i16>(), count) })
}

#[no_mangle]
pub extern "system" fn Java_com_youtubelite_app_voice_VoiceBridge_create(
    env: JNIEnv,
    _: JClass,
    model: JByteBuffer,
) -> jlong {
    guarded(0, || {
        let address = env.get_direct_buffer_address(&model).ok()?;
        let size = env.get_direct_buffer_capacity(&model).ok()?;
        if address.is_null() {
            return None;
        }
        // SAFETY: a direct buffer of this size, only read during the call.
        let engine = Engine::new(unsafe { std::slice::from_raw_parts(address, size) })?;
        let mut table = unpoisoned(&ENGINES);
        let (last, engines) = table.get_or_insert_with(|| (0, HashMap::new()));
        *last += 1;
        engines.insert(*last, Arc::new(Mutex::new(engine)));
        Some(*last)
    })
}

/// 1 when the name was called, 2 when perhaps, 0 when not, -1 on failure.
#[no_mangle]
pub extern "system" fn Java_com_youtubelite_app_voice_VoiceBridge_push(
    env: JNIEnv,
    _: JClass,
    handle: jlong,
    sound: JByteBuffer,
) -> jint {
    guarded(FAILED, || {
        let step: &[i16; STEP] = (&*samples(&env, &sound, STEP)?).try_into().ok()?;
        let engine = engine(handle)?;
        let called = unpoisoned(&engine).push(step);
        Some(match called {
            Call::No => 0,
            Call::Sure => 1,
            Call::Perhaps => 2,
        })
    })
}

/// Copies the last `count` samples to `out`. Returns how many.
#[no_mangle]
pub extern "system" fn Java_com_youtubelite_app_voice_VoiceBridge_recent(
    env: JNIEnv,
    _: JClass,
    handle: jlong,
    out: JByteBuffer,
    count: jint,
) -> jint {
    guarded(FAILED, || {
        let out = samples(&env, &out, usize::try_from(count).ok()?)?;
        let engine = engine(handle)?;
        let copied = unpoisoned(&engine).recent(out);
        Some(copied as jint)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_youtubelite_app_voice_VoiceBridge_reset(
    _: JNIEnv,
    _: JClass,
    handle: jlong,
) {
    guarded((), || {
        let engine = engine(handle)?;
        unpoisoned(&engine).reset();
        Some(())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_youtubelite_app_voice_VoiceBridge_destroy(
    _: JNIEnv,
    _: JClass,
    handle: jlong,
) {
    guarded((), || {
        unpoisoned(&ENGINES).as_mut()?.1.remove(&handle);
        Some(())
    })
}

fn answer(mut env: JNIEnv, input: JString, reply: impl FnOnce(&str) -> Option<String>) -> jstring {
    let text = env.get_string(&input).map(String::from).unwrap_or_default();
    let json = guarded(String::new(), || reply(&text));
    env.new_string(json)
        .map_or(std::ptr::null_mut(), |s| s.into_raw())
}

/// A JSON list with the readings of the recognizer; answers a command. Empty text on failure.
#[no_mangle]
pub extern "system" fn Java_com_youtubelite_app_voice_VoiceBridge_parse(
    env: JNIEnv,
    _: JClass,
    readings: JString,
) -> jstring {
    answer(env, readings, |text| {
        let readings: Vec<String> = serde_json::from_str(text).ok()?;
        serde_json::to_string(&parse_best(&readings)).ok()
    })
}

/// A JSON [`Request`]; answers the candidates in order, with their scores.
#[no_mangle]
pub extern "system" fn Java_com_youtubelite_app_voice_VoiceBridge_rank(
    env: JNIEnv,
    _: JClass,
    request: JString,
) -> jstring {
    answer(env, request, |text| {
        let request: Request = serde_json::from_str(text).ok()?;
        serde_json::to_string(&rank(&request)).ok()
    })
}
