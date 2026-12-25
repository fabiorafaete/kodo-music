//! Decides whether the last features are "Kodo".

use crate::model::Reader;
use crate::net::{add_products, FEATURES};
use std::collections::VecDeque;

/// Steps of 80 ms the classifier looks at: with the reach of the features, 1.3 seconds of sound.
pub const STEPS: usize = 8;
/// Two networks of 96 that learned from different examples, side by side: `training/train.py join`.
const HIDDEN: usize = 192;

pub struct Classifier {
    pub threshold: f32,
    mean: Vec<f32>,
    scale: Vec<f32>,
    layers: [Dense; 3],
    recent: VecDeque<[f32; FEATURES]>,
    buf_a: Vec<f32>,
    buf_b: Vec<f32>,
}

struct Dense {
    weights: Vec<f32>,
    bias: Vec<f32>,
}

impl Dense {
    fn read(from: &mut Reader, input: usize, output: usize) -> Option<Self> {
        Some(Dense {
            weights: from.floats(input * output)?,
            bias: from.floats(output)?,
        })
    }

    fn apply_into(&self, x: &[f32], out: &mut Vec<f32>) {
        out.clear();
        out.extend_from_slice(&self.bias);
        add_products(out, x, &self.weights);
    }
}

impl Classifier {
    pub(crate) fn read(from: &mut Reader) -> Option<Self> {
        Some(Classifier {
            threshold: from.floats(1)?[0],
            mean: from.floats(FEATURES)?,
            scale: from.floats(FEATURES)?,
            layers: [
                Dense::read(from, STEPS * FEATURES, HIDDEN)?,
                Dense::read(from, HIDDEN, HIDDEN)?,
                Dense::read(from, HIDDEN, 1)?,
            ],
            recent: VecDeque::with_capacity(STEPS),
            buf_a: Vec::with_capacity(STEPS * FEATURES),
            buf_b: Vec::with_capacity(HIDDEN),
        })
    }

    pub fn reset(&mut self) {
        self.recent.clear();
    }

    /// From 0 to 1. Zero until there is enough sound.
    pub fn step(&mut self, features: &[f32; FEATURES]) -> f32 {
        if self.recent.len() == STEPS {
            self.recent.pop_front();
        }
        let mut normal = *features;
        for (x, (mean, scale)) in normal.iter_mut().zip(self.mean.iter().zip(&self.scale)) {
            *x = (*x - mean) * scale;
        }
        self.recent.push_back(normal);
        if self.recent.len() < STEPS {
            return 0.0;
        }
        self.buf_a.clear();
        for frame in &self.recent {
            self.buf_a.extend_from_slice(frame);
        }
        self.layers[0].apply_into(&self.buf_a, &mut self.buf_b);
        self.buf_b.iter_mut().for_each(|v| *v = v.max(0.0));
        self.layers[1].apply_into(&self.buf_b, &mut self.buf_a);
        self.buf_a.iter_mut().for_each(|v| *v = v.max(0.0));
        self.layers[2].apply_into(&self.buf_a, &mut self.buf_b);
        1.0 / (1.0 + (-self.buf_b[0]).exp())
    }
}
