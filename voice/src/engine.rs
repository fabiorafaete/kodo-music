//! What listens all day. It receives 80 ms of sound at a time and answers whether the name was called.

use crate::mel::{Chunk, STEP};
use crate::model::Model;
use crate::net::WARM_UP;
use crate::wake::STEPS;
use std::collections::VecDeque;

/// Sound kept for the speech recognizer: what was said right after the name must not be lost.
const RECENT_SOUND: usize = 16_000 * 3;
/// Steps that fill the network again after a silence.
const REPLAY: usize = WARM_UP.div_ceil(crate::mel::FRAMES) + STEPS;
/// After a detection, the same call must not count twice.
const REST_STEPS: u32 = 25;
/// Two steps in a row over the threshold: one alone is usually a coincidence.
const NEEDED: u32 = 2;

pub struct Engine {
    model: Model,
    gate: Gate,
    chunks: VecDeque<Chunk>,
    awake: bool,
    over: u32,
    rest: u32,
    sound: Vec<i16>,
    at: usize,
    score: f32,
}

impl Engine {
    pub fn new(file: &[u8]) -> Option<Self> {
        Some(Engine {
            model: Model::read(file)?,
            gate: Gate::default(),
            chunks: VecDeque::with_capacity(REPLAY),
            awake: false,
            over: 0,
            rest: 0,
            sound: vec![0; RECENT_SOUND],
            at: 0,
            score: 0.0,
        })
    }

    pub fn reset(&mut self) {
        self.model.mel.reset();
        self.sleep();
        self.chunks.clear();
        self.gate = Gate::default();
        self.sound.fill(0);
        self.over = 0;
        self.rest = 0;
        self.score = 0.0;
    }

    fn sleep(&mut self) {
        self.awake = false;
        self.model.extractor.reset();
        self.model.classifier.reset();
    }

    /// The last score, from 0 to 1.
    pub fn score(&self) -> f32 {
        self.score
    }

    /// True when "Kodo" was just said.
    pub fn push(&mut self, sound: &[i16; STEP]) -> bool {
        self.keep(sound);
        let chunk = self.model.mel.step(sound);
        if self.chunks.len() == REPLAY {
            self.chunks.pop_front();
        }
        self.chunks.push_back(chunk);
        self.rest = self.rest.saturating_sub(1);

        if !self.gate.open(sound) {
            if self.awake {
                self.sleep();
            }
            self.over = 0;
            self.score = 0.0;
            return false;
        }
        // Waking up goes through the stored frames, so that the start of the word counts.
        let from = if self.awake { self.chunks.len() - 1 } else { 0 };
        self.awake = true;
        for i in from..self.chunks.len() {
            self.score = match self.model.extractor.step(&self.chunks[i]) {
                Some(features) => self.model.classifier.step(&features),
                None => 0.0,
            };
        }
        self.over = if self.score >= self.model.classifier.threshold {
            self.over + 1
        } else {
            0
        };
        if self.over < NEEDED || self.rest > 0 {
            return false;
        }
        self.rest = REST_STEPS;
        true
    }

    fn keep(&mut self, sound: &[i16]) {
        for x in sound {
            self.sound[self.at] = *x;
            self.at = (self.at + 1) % RECENT_SOUND;
        }
    }

    /// Copies the last sound, the oldest first. Returns how much was copied.
    pub fn recent(&self, out: &mut [i16]) -> usize {
        let n = out.len().min(RECENT_SOUND);
        let start = (self.at + RECENT_SOUND - n) % RECENT_SOUND;
        for (i, x) in out[..n].iter_mut().enumerate() {
            *x = self.sound[(start + i) % RECENT_SOUND];
        }
        n
    }
}

/// Lets the network rest while nothing is louder than the background. With music playing it is almost always open.
struct Gate {
    floor: f32,
    left: u32,
}

impl Default for Gate {
    fn default() -> Self {
        Gate {
            floor: QUIETEST,
            left: 0,
        }
    }
}

const QUIETEST: f32 = -70.0;
const ABOVE_FLOOR: f32 = 4.0;
/// Stays open between the words: 2 seconds.
const HOLD_STEPS: u32 = 25;
/// How fast the floor rises to a new constant noise, in dB for each step: 1.25 dB per second.
const RISE: f32 = 0.1;

impl Gate {
    fn open(&mut self, sound: &[i16]) -> bool {
        let power = sound.iter().map(|x| (*x as f32).powi(2)).sum::<f32>() / sound.len() as f32;
        let level = (10.0 * (power / 32768f32.powi(2)).max(1e-12).log10()).max(QUIETEST);
        self.floor = if level < self.floor {
            level
        } else {
            (self.floor + RISE).min(level)
        };
        if level > self.floor + ABOVE_FLOOR {
            self.left = HOLD_STEPS;
        } else {
            self.left = self.left.saturating_sub(1);
        }
        self.left > 0
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn tone(amplitude: f32) -> [i16; STEP] {
        std::array::from_fn(|i| ((i as f32 * 0.3).sin() * amplitude) as i16)
    }

    #[test]
    fn the_gate_closes_in_a_constant_noise_and_opens_with_a_voice() {
        let mut gate = Gate::default();
        assert!(!gate.open(&[0; STEP]));
        for _ in 0..800 {
            gate.open(&tone(300.0));
        }
        assert!(
            !gate.open(&tone(300.0)),
            "a fan must not keep the network busy"
        );
        assert!(gate.open(&tone(900.0)));
        assert!(gate.open(&tone(300.0)), "stays open between the words");
        for _ in 0..HOLD_STEPS {
            gate.open(&tone(300.0));
        }
        assert!(!gate.open(&tone(300.0)));
    }
}
