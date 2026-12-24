//! The model of the app with voices it never heard in the training. `tests/data` has 16 kHz, 16 bits, mono. The clips are examples
//! that work: how often it hears is measured by `training/train.py` and written in `docs/assistant.md`.

use kodovoice::engine::Engine;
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
        .filter(|s| engine.push((*s).try_into().unwrap()))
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
