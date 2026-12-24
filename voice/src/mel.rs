//! Sound to 32 mel bands in a logarithmic scale, one frame every 10 ms. The same numbers as the front end of openWakeWord, which
//! the extractor was trained with.

use std::f32::consts::PI;

pub const BANDS: usize = 32;
pub const HOP: usize = 160;
pub const WINDOW: usize = 512;
/// Frames of one step of 80 ms.
pub const FRAMES: usize = 8;
pub const STEP: usize = HOP * FRAMES;
/// About the noise of the last bit of the sound. The original cuts at 80 dB under the loudest part, which here is not
/// known yet; for a loud voice it is the same place.
const QUIETEST: f32 = 1e2;
const BINS: usize = WINDOW / 2 + 1;

pub type Chunk = [[f32; BANDS]; FRAMES];

pub struct Mel {
    window: Vec<f32>,
    /// First bin and the weights of each band: almost every weight of the full matrix is zero.
    bands: Vec<(usize, Vec<f32>)>,
    twiddles: Vec<(f32, f32)>,
    /// The end of the last step, which the first windows of this one still need.
    tail: [f32; WINDOW - HOP],
    re: Vec<f32>,
    im: Vec<f32>,
}

impl Mel {
    pub fn new(window: Vec<f32>, matrix: &[f32]) -> Self {
        let bands = (0..BANDS)
            .map(|b| {
                let column: Vec<f32> = (0..BINS).map(|k| matrix[k * BANDS + b]).collect();
                let first = column.iter().position(|w| *w != 0.0).unwrap_or(0);
                let last = column.iter().rposition(|w| *w != 0.0).unwrap_or(0);
                (first, column[first..=last].to_vec())
            })
            .collect();
        let twiddles = (0..WINDOW / 2)
            .map(|k| (-2.0 * PI * k as f32 / WINDOW as f32).sin_cos())
            .map(|(s, c)| (c, s))
            .collect();
        Mel {
            window,
            bands,
            twiddles,
            tail: [0.0; WINDOW - HOP],
            re: vec![0.0; WINDOW],
            im: vec![0.0; WINDOW],
        }
    }

    pub fn reset(&mut self) {
        self.tail.fill(0.0);
    }

    pub fn step(&mut self, sound: &[i16; STEP]) -> Chunk {
        let mut out = [[0.0; BANDS]; FRAMES];
        for (f, frame) in out.iter_mut().enumerate() {
            let start = f * HOP;
            for i in 0..WINDOW {
                let at = start + i;
                let x = if at < self.tail.len() {
                    self.tail[at]
                } else {
                    sound[at - self.tail.len()] as f32
                };
                let j = i.reverse_bits() >> (usize::BITS - WINDOW.trailing_zeros());
                self.re[j] = x * self.window[i];
            }
            self.im.fill(0.0);
            self.transform();
            for (value, (first, weights)) in frame.iter_mut().zip(&self.bands) {
                let power: f32 = weights
                    .iter()
                    .enumerate()
                    .map(|(k, w)| w * (self.re[first + k].powi(2) + self.im[first + k].powi(2)))
                    .sum();
                *value = power.max(QUIETEST).log10() + 2.0;
            }
        }
        for (kept, x) in self.tail.iter_mut().zip(&sound[STEP - (WINDOW - HOP)..]) {
            *kept = *x as f32;
        }
        out
    }

    fn transform(&mut self) {
        let mut half = 1;
        while half < WINDOW {
            let stride = WINDOW / 2 / half;
            for start in (0..WINDOW).step_by(half * 2) {
                for k in 0..half {
                    let (c, s) = self.twiddles[k * stride];
                    let (a, b) = (start + k, start + k + half);
                    let (re, im) = (
                        self.re[b] * c - self.im[b] * s,
                        self.re[b] * s + self.im[b] * c,
                    );
                    (self.re[b], self.im[b]) = (self.re[a] - re, self.im[a] - im);
                    self.re[a] += re;
                    self.im[a] += im;
                }
            }
            half *= 2;
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn mel() -> Mel {
        // Each band takes one bin: 8 for the band 1, 16 for the band 2...
        let mut matrix = vec![0.0; BINS * BANDS];
        (0..BANDS).for_each(|b| matrix[b * 8 * BANDS + b] = 1.0);
        Mel::new(vec![1.0; WINDOW], &matrix)
    }

    #[test]
    fn a_tone_shows_up_in_its_band_with_its_power() {
        let mut mel = mel();
        let tone: [i16; STEP] = std::array::from_fn(|i| {
            ((2.0 * PI * (i * 40) as f32 / WINDOW as f32).cos() * 1000.0) as i16
        });
        mel.step(&tone);
        let last = mel.step(&tone)[FRAMES - 1];
        let best = (0..BANDS)
            .max_by(|a, b| last[*a].total_cmp(&last[*b]))
            .unwrap();
        assert_eq!(best, 5);
        // The amplitude times half the window, squared.
        let expected = (1000.0f32 * 256.0).powi(2).log10() + 2.0;
        assert!((last[5] - expected).abs() < 0.05, "{} {expected}", last[5]);
    }

    #[test]
    fn silence_stays_at_the_floor() {
        assert!(mel().step(&[0; STEP]).iter().flatten().all(|x| *x == 4.0));
    }
}
