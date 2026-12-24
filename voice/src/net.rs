//! The speech feature extractor of Google (`speech_embedding`, Apache 2.0) computed as the sound arrives.
//!
//! Every convolution in time uses only the past, so each layer keeps the two frames it still needs and a step of 80 ms
//! computes only what is new, instead of the whole window of 760 ms again: about a ninth of the work, with the same
//! numbers.

use crate::mel::{Chunk, BANDS};
use crate::model::Reader;

pub const FEATURES: usize = 96;
/// Frames before the first result.
pub const WARM_UP: usize = 76;

#[derive(Clone, Copy)]
enum Step {
    /// Along the bands, 3 wide, same size.
    Across(usize, usize),
    /// Along the time, 3 frames.
    Along(usize, usize),
    /// 3 frames by 3 bands.
    Square(usize, usize),
    /// The largest of each pair of bands, and also of each pair of frames.
    Pool { channels: usize, time: bool },
}

use Step::*;
const LAYERS: &[Step] = &[
    Square(1, 24),
    Across(24, 24),
    Along(24, 24),
    Pool {
        channels: 24,
        time: true,
    },
    Across(24, 48),
    Along(48, 48),
    Across(48, 48),
    Along(48, 48),
    Pool {
        channels: 48,
        time: false,
    },
    Across(48, 72),
    Along(72, 72),
    Across(72, 72),
    Along(72, 72),
    Pool {
        channels: 72,
        time: true,
    },
    Across(72, 96),
    Along(96, 96),
    Across(96, 96),
    Along(96, 96),
    Pool {
        channels: 96,
        time: false,
    },
    Across(96, 96),
    Along(96, 96),
    Across(96, 96),
    Along(96, 96),
    Pool {
        channels: 96,
        time: true,
    },
    Along(96, FEATURES),
];

struct Layer {
    step: Step,
    /// `[tap][input][output]`, so that the inner loop walks over neighbours. A square has 3 x 3 taps.
    weights: Vec<f32>,
    bias: Vec<f32>,
    /// The last frames in time, the oldest first.
    past: Vec<Vec<f32>>,
    /// The last layer has no activation.
    linear: bool,
    floor: f32,
}

pub struct Extractor {
    layers: Vec<Layer>,
}

impl Extractor {
    pub(crate) fn read(from: &mut Reader) -> Option<Self> {
        let floor = from.floats(1)?[0];
        let mut layers = Vec::with_capacity(LAYERS.len());
        for (i, step) in LAYERS.iter().enumerate() {
            let (taps, input, output) = match *step {
                Across(i, o) | Along(i, o) => (3, i, o),
                Square(i, o) => (9, i, o),
                Pool { .. } => (0, 0, 0),
            };
            layers.push(Layer {
                step: *step,
                weights: from.floats(taps * input * output)?,
                bias: from.floats(output)?,
                past: Vec::new(),
                linear: i == LAYERS.len() - 1,
                floor,
            });
        }
        Some(Extractor { layers })
    }

    pub fn reset(&mut self) {
        self.layers.iter_mut().for_each(|l| l.past.clear());
    }

    /// The features of the 760 ms that end here, once there is that much.
    pub fn step(&mut self, chunk: &Chunk) -> Option<[f32; FEATURES]> {
        let mut last = None;
        for frame in chunk {
            let mut x = Some(frame.to_vec());
            for layer in &mut self.layers {
                x = x.and_then(|frame| layer.push(frame));
            }
            last = x.or(last);
        }
        last.and_then(|x| x.try_into().ok())
    }
}

impl Layer {
    fn push(&mut self, frame: Vec<f32>) -> Option<Vec<f32>> {
        let needed = match self.step {
            Along(..) | Square(..) => 2,
            Pool { time: true, .. } => 1,
            _ => 0,
        };
        if self.past.len() < needed {
            self.past.push(frame);
            return None;
        }
        let out = match self.step {
            Across(input, output) => {
                let bands = frame.len() / input;
                self.convolve(bands, output, input, |tap, band| {
                    let at = (band + tap).checked_sub(1).filter(|b| *b < bands)?;
                    Some(&frame[at * input..][..input])
                })
            }
            Along(input, output) => {
                let frames = [&self.past[0], &self.past[1], &frame];
                self.convolve(frame.len() / input, output, input, |tap, band| {
                    Some(&frames[tap][band * input..][..input])
                })
            }
            Square(input, output) => {
                let frames = [&self.past[0], &self.past[1], &frame];
                self.convolve(BANDS, output, input, |tap, band| {
                    let at = (band + tap % 3).checked_sub(1).filter(|b| *b < BANDS)?;
                    Some(&frames[tap / 3][at * input..][..input])
                })
            }
            Pool { channels, time } => {
                let older = if time { self.past.pop() } else { None };
                return Some(pool(frame, older, channels));
            }
        };
        if needed > 0 {
            self.past.rotate_left(1);
            self.past[needed - 1] = frame;
        }
        Some(out)
    }

    fn convolve<'a>(
        &self,
        bands: usize,
        output: usize,
        input: usize,
        at: impl Fn(usize, usize) -> Option<&'a [f32]>,
    ) -> Vec<f32> {
        let mut out = vec![0.0; bands * output];
        let per_tap = input * output;
        for (band, sum) in out.chunks_exact_mut(output).enumerate() {
            sum.copy_from_slice(&self.bias);
            for (tap, weights) in self.weights.chunks_exact(per_tap).enumerate() {
                if let Some(x) = at(tap, band) {
                    add_products(sum, x, weights);
                }
            }
            if !self.linear {
                sum.iter_mut()
                    .for_each(|v| *v = (if *v < 0.0 { *v * 0.2 } else { *v }).max(self.floor));
            }
        }
        out
    }
}

/// `sum += x * weights`. Four inputs at a time, so that each sum is read and written once for them.
pub(crate) fn add_products(sum: &mut [f32], x: &[f32], weights: &[f32]) {
    let n = sum.len();
    let mut rows = weights.chunks_exact(4 * n);
    let mut inputs = x.chunks_exact(4);
    for (row, x) in rows.by_ref().zip(inputs.by_ref()) {
        let (a, rest) = row.split_at(n);
        let (b, rest) = rest.split_at(n);
        let (c, d) = rest.split_at(n);
        for i in 0..n {
            sum[i] = fused(
                d[i],
                x[3],
                fused(c[i], x[2], fused(b[i], x[1], fused(a[i], x[0], sum[i]))),
            );
        }
    }
    for (row, x) in rows.remainder().chunks_exact(n).zip(inputs.remainder()) {
        for i in 0..n {
            sum[i] = fused(row[i], *x, sum[i]);
        }
    }
}

/// One instruction on 64-bit ARM; elsewhere the exact version would be a slow call.
#[inline(always)]
fn fused(a: f32, b: f32, c: f32) -> f32 {
    if cfg!(target_arch = "aarch64") {
        a.mul_add(b, c)
    } else {
        a * b + c
    }
}

fn pool(mut frame: Vec<f32>, older: Option<Vec<f32>>, channels: usize) -> Vec<f32> {
    if let Some(older) = older {
        frame.iter_mut().zip(older).for_each(|(a, b)| *a = a.max(b));
    }
    let mut out = Vec::with_capacity(frame.len() / 2);
    for pair in frame.chunks_exact(2 * channels) {
        let (a, b) = pair.split_at(channels);
        out.extend(a.iter().zip(b).map(|(a, b)| a.max(*b)));
    }
    out
}
