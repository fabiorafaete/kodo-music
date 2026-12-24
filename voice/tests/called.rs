//! The model of the app with voices it never heard in the training. `tests/data` has 16 kHz, 16 bits, mono. The clips are examples
//! that work: how often it hears is measured by `training/train.py` and written in `docs/assistant.md`.

use kodovoice::engine::{Call, Engine};
use kodovoice::mel::STEP;

const MODEL: &str = concat!(
    env!("CARGO_MANIFEST_DIR"),
    "/../app/src/main/assets/kodo.bin"
);

fn engine() -> Engine {
    Engine::new(&std::fs::read(MODEL).unwrap()).expect("a complete model")
}

fn clip(name: &str) -> Vec<i16> {
    let path = format!("{}/tests/data/{name}.pcm", env!("CARGO_MANIFEST_DIR"));
    let bytes = std::fs::read(path).unwrap();
    bytes
        .chunks_exact(2)
        .map(|b| i16::from_le_bytes([b[0], b[1]]))
        .collect()
}

/// Two seconds of the noise of a quiet room before and after.
fn calls(engine: &mut Engine, clip: &[i16]) -> usize {
    let mut seed = 1u32;
    let mut noise = || {
        seed = seed.wrapping_mul(1_664_525).wrapping_add(1_013_904_223);
        (seed >> 26) as i16 - 32
    };
    let mut sound: Vec<i16> = (0..32_000).map(|_| noise()).collect();
    sound.extend(clip);
    sound.extend((0..32_000).map(|_| noise()));
    sound
        .chunks_exact(STEP)
        .filter(|s| engine.push((*s).try_into().unwrap()) != Call::No)
        .count()
}

#[test]
fn the_name_calls_once_and_other_words_do_not() {
    let mut engine = engine();
    assert_eq!(calls(&mut engine, &clip("kodo_1")), 1);
    assert_eq!(calls(&mut engine, &clip("kodo_2")), 1);
    for other in ["todo_dia", "proxima_musica"] {
        assert_eq!(calls(&mut engine, &clip(other)), 0, "{other}");
    }
}

#[test]
fn the_name_calls_with_an_order_in_the_same_breath() {
    let mut engine = engine();
    assert_eq!(calls(&mut engine, &clip("kodo_order_1")), 1);
    assert_eq!(calls(&mut engine, &clip("kodo_order_2")), 1);
}

#[test]
fn the_name_calls_even_with_low_frequency_rumble() {
    let mut engine = engine();
    let mut clip_with_bass = clip("kodo_1");
    for (i, sample) in clip_with_bass.iter_mut().enumerate() {
        let bass =
            ((i as f32 * 2.0 * std::f32::consts::PI * 90.0 / 16_000.0).sin() * 2_500.0) as i32;
        *sample = (*sample as i32 + bass).clamp(i16::MIN as i32, i16::MAX as i32) as i16;
    }
    assert_eq!(calls(&mut engine, &clip_with_bass), 1);
}

#[test]
fn the_name_calls_with_moderate_broadband_music_noise() {
    for name in ["kodo_1", "kodo_2"] {
        let mut engine = engine();
        let mut clip_with_noise = clip(name);
        let rms = (clip_with_noise
            .iter()
            .map(|s| (*s as f32).powi(2))
            .sum::<f32>()
            / clip_with_noise.len() as f32)
            .sqrt();
        let mut seed = 7u32;
        for (i, sample) in clip_with_noise.iter_mut().enumerate() {
            seed = seed.wrapping_mul(1_664_525).wrapping_add(1_013_904_223);
            let white = ((seed >> 16) as i16 as f32) / 32768.0;
            let tone = (i as f32 * 2.0 * std::f32::consts::PI * 440.0 / 16_000.0).sin();
            let noise = (white * 0.5 + tone * 0.5) * rms * 0.45;
            *sample = (*sample as f32 + noise).clamp(i16::MIN as f32, i16::MAX as f32) as i16;
        }
        let mut max_score = 0.0f32;
        let mut sound: Vec<i16> = vec![0; 32_000];
        sound.extend(&clip_with_noise);
        sound.extend(vec![0; 32_000]);
        let count = sound
            .chunks_exact(STEP)
            .filter(|s| {
                let hit = engine.push((*s).try_into().unwrap());
                max_score = max_score.max(engine.score());
                hit != Call::No
            })
            .count();
        eprintln!("{name} with noise: count={count}, max_score={max_score:.3}");
        assert_eq!(count, 1, "{name} with noise (max_score={max_score:.3})");
    }
}

#[test]
fn what_was_said_with_the_name_can_be_read_back() {
    let mut engine = engine();
    let sound: Vec<i16> = (0..STEP as i16 * 3).collect();
    sound.chunks_exact(STEP).for_each(|s| {
        engine.push(s.try_into().unwrap());
    });
    let mut last = vec![0; 2000];
    assert_eq!(engine.recent(&mut last), 2000);
    assert_eq!(last, sound[sound.len() - 2000..]);
    engine.reset();
    engine.recent(&mut last);
    assert!(
        last.iter().all(|x| *x == 0),
        "nothing of the last call is kept"
    );
}

#[test]
fn a_broken_model_is_refused() {
    let whole = std::fs::read(MODEL).unwrap();
    assert!(Engine::new(&[]).is_none());
    assert!(Engine::new(&whole[..whole.len() - 4]).is_none());
    assert!(Engine::new(&[&whole[..], &[0; 4]].concat()).is_none());
    let mut other = whole.clone();
    other[0] = b'X';
    assert!(Engine::new(&other).is_none());
    let mut infinite = whole;
    infinite[12..16].copy_from_slice(&f32::NAN.to_le_bytes());
    assert!(Engine::new(&infinite).is_none());
}
