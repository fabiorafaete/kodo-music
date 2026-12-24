//! Voice engine of Kodo Music. The parts that decide have no Android in them, so that other apps can use them:
//! [`engine`] hears the name, [`intent`] understands the order and [`rank`] chooses what to play.

pub mod engine;
pub mod intent;
pub mod mel;
pub mod model;
pub mod net;
pub mod rank;
pub mod text;
pub mod wake;

#[cfg(target_os = "android")]
mod jni_android;
