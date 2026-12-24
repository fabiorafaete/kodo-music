//! Decides whether the last features are "Kodo".

use crate::model::Reader;
use crate::net::{add_products, FEATURES};
use std::collections::VecDeque;

/// Steps of 80 ms the classifier looks at: with the reach of the features, 1.3 seconds of sound.
pub const STEPS: usize = 8;
const HIDDEN: usize = 96;

pub struct Classifier {
    pub threshold: f32,
    mean: Vec<f32>,
    scale: Vec<f32>,
    layers: [Dense; 3],
    recent: VecDeque<[f32; FEATURES]>,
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

    fn apply(&self, x: &[f32]) -> Vec<f32> {
        let mut out = self.bias.clone();
        add_products(&mut out, x, &self.weights);
        out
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
        let mut x: Vec<f32> = self.recent.iter().flatten().copied().collect();
        for (i, layer) in self.layers.iter().enumerate() {
            x = layer.apply(&x);
            if i + 1 < self.layers.len() {
                x.iter_mut().for_each(|v| *v = v.max(0.0));
            }
        }
        1.0 / (1.0 + (-x[0]).exp())
    }
}
