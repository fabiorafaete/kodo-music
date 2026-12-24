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
/// A doubt waits 160 ms: the next steps often make it sure.
const DOUBT_STEPS: u32 = 2;

/// Whether the name was just said.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Call {
    No,
    /// It sounds like the name, but so do other words and songs: what was said has to confirm it.
    Perhaps,
    Sure,
}

pub struct Engine {
    model: Model,
    gate: Gate,
    chunks: VecDeque<Chunk>,
    awake: bool,
    judge: Judge,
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
            judge: Judge::default(),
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
        self.judge = Judge::default();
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

    pub fn push(&mut self, sound: &[i16; STEP]) -> Call {
        self.keep(sound);
        let chunk = self.model.mel.step(sound);
        if self.chunks.len() == REPLAY {
            self.chunks.pop_front();
        }
        self.chunks.push_back(chunk);

        if !self.gate.open(&chunk) {
            if self.awake {
                self.sleep();
            }
            self.score = 0.0;
            return self.judge.step(0.0, self.model.classifier.threshold);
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
        self.judge.step(self.score, self.model.classifier.threshold)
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

/// Turns the scores into calls.
#[derive(Default)]
struct Judge {
    /// The scores of the two steps before, the oldest first.
    before: [f32; 2],
    rest: u32,
    doubt: u32,
    was_sure: bool,
}

impl Judge {
    fn step(&mut self, score: f32, threshold: f32) -> Call {
        let [older, last] = self.before;
        self.before = [last, score];
        self.rest = self.rest.saturating_sub(1);

        // The rule that `training/train.py` measures: one step alone is usually a coincidence.
        let sure = score >= threshold && last >= threshold;
        if sure && (self.rest == 0 || !self.was_sure) {
            return self.call(Call::Sure);
        }
        if self.rest > 0 {
            return Call::No;
        }
        if self.doubt > 0 {
            self.doubt -= 1;
            return if self.doubt == 0 {
                self.call(Call::Perhaps)
            } else {
                Call::No
            };
        }
        let near = score >= threshold * 0.90 && last >= threshold * 0.90;
        let short = score.max(last) >= threshold * 0.95 && score + last + older >= threshold * 1.75;
        let high = score >= (threshold + 0.14).min(0.96);
        if near || short || high {
            self.doubt = DOUBT_STEPS;
        }
        Call::No
    }

    fn call(&mut self, call: Call) -> Call {
        self.rest = REST_STEPS;
        self.doubt = 0;
        self.was_sure = call == Call::Sure;
        call
    }
}

/// Lets the network rest during steady silence or constant noise, using the speech-band mel energy
/// (roughly 300 Hz - 3500 Hz) so bass-heavy music or low rumble does not mask distant speech.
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

const QUIETEST: f32 = 4.0;
/// Steady background above this level is music or active sound, not a quiet room/fan, so the gate stays open.
const MAX_FLOOR: f32 = 5.6;
/// +2.0 dB in mel units (`log10(power) + 2.0`), sensitive to distant or soft speech.
const ABOVE_FLOOR: f32 = 0.20;
/// Stays open between words: 2.8 seconds.
const HOLD_STEPS: u32 = 35;
/// How fast the floor rises to a new constant noise, in mel units per 80 ms step (~1.0 dB/s).
const RISE: f32 = 0.008;
const SPEECH_BAND_START: usize = 3;
const SPEECH_BAND_END: usize = 22;

impl Gate {
    fn open(&mut self, chunk: &Chunk) -> bool {
        let bands = SPEECH_BAND_END - SPEECH_BAND_START;
        let level = chunk
            .iter()
            .map(|frame| {
                frame[SPEECH_BAND_START..SPEECH_BAND_END]
                    .iter()
                    .sum::<f32>()
                    / bands as f32
            })
            .sum::<f32>()
            / chunk.len() as f32;
        let level = level.max(QUIETEST);
        self.floor = if level < self.floor {
            level
        } else {
            (self.floor + RISE).min(level).min(MAX_FLOOR)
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

    fn chunk(level: f32) -> Chunk {
        [[level; crate::mel::BANDS]; crate::mel::FRAMES]
    }

    fn judged(scores: &[f32]) -> Vec<Call> {
        let mut judge = Judge::default();
        scores
            .iter()
            .chain(&[0.0; 5])
            .map(|s| judge.step(*s, 0.8))
            .filter(|c| *c != Call::No)
            .collect()
    }

    #[test]
    fn only_two_high_steps_are_sure() {
        assert_eq!(judged(&[0.1, 0.85, 0.85, 0.9, 0.9]), [Call::Sure]);
        assert_eq!(
            judged(&[0.75, 0.75, 0.85, 0.85]),
            [Call::Sure],
            "a doubt that becomes sure is one call"
        );
        for doubtful in [&[0.75, 0.75][..], &[0.97], &[0.5, 0.78, 0.5]] {
            assert_eq!(judged(doubtful), [Call::Perhaps], "{doubtful:?}");
        }
        for noise in [&[0.45, 0.45, 0.45, 0.45][..], &[0.85], &[0.0, f32::NAN]] {
            assert_eq!(judged(noise), [], "{noise:?}");
        }
    }

    #[test]
    fn a_doubt_does_not_hide_the_name_said_next() {
        assert_eq!(
            judged(&[0.97, 0.1, 0.1, 0.1, 0.9, 0.9]),
            [Call::Perhaps, Call::Sure]
        );
    }

    #[test]
    fn the_gate_closes_in_a_constant_noise_and_opens_with_a_voice() {
        let mut gate = Gate::default();
        assert!(!gate.open(&chunk(QUIETEST)));
        for _ in 0..800 {
            gate.open(&chunk(5.5));
        }
        assert!(
            !gate.open(&chunk(5.5)),
            "a fan must not keep the network busy"
        );
        assert!(gate.open(&chunk(5.8)));
        assert!(gate.open(&chunk(5.5)), "stays open between the words");
        for _ in 0..HOLD_STEPS {
            gate.open(&chunk(5.5));
        }
        assert!(!gate.open(&chunk(5.5)));
    }

    #[test]
    fn the_gate_stays_open_during_loud_steady_music() {
        let mut gate = Gate::default();
        for _ in 0..400 {
            assert!(gate.open(&chunk(7.2)));
        }
    }

    #[test]
    fn the_gate_ignores_low_bass_outside_speech_bands() {
        let mut gate = Gate::default();
        let mut bass_only = chunk(QUIETEST);
        for frame in &mut bass_only {
            for b in 0..SPEECH_BAND_START {
                frame[b] = 9.0;
            }
        }
        assert!(!gate.open(&bass_only));
    }
}
