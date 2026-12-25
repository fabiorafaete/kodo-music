//! The file with everything the detector learned: `KODOWAKE`, the version and then only numbers, in the order that
//! the parts read them. `training/export.py` writes it.

use crate::mel::{Mel, BANDS, WINDOW};
use crate::net::Extractor;
use crate::wake::Classifier;

const MAGIC: &[u8; 8] = b"KODOWAKE";
const VERSION: u32 = 1;

pub struct Model {
    pub mel: Mel,
    pub extractor: Extractor,
    pub classifier: Classifier,
}

pub(crate) struct Reader<'a>(&'a [u8]);

impl Reader<'_> {
    /// None when the file ends early or has a number that is not one.
    pub fn floats(&mut self, n: usize) -> Option<Vec<f32>> {
        let bytes = self.0.get(..n.checked_mul(4)?)?;
        self.0 = &self.0[n * 4..];
        let all: Vec<f32> = bytes
            .chunks_exact(4)
            .map(|b| f32::from_le_bytes([b[0], b[1], b[2], b[3]]))
            .collect();
        all.iter().all(|x| x.is_finite()).then_some(all)
    }
}

impl Model {
    pub fn read(file: &[u8]) -> Option<Model> {
        let rest = file
            .strip_prefix(MAGIC)?
            .strip_prefix(&VERSION.to_le_bytes())?;
        let mut from = Reader(rest);
        let window = from.floats(WINDOW)?;
        let matrix = from.floats((WINDOW / 2 + 1) * BANDS)?;
        let model = Model {
            mel: Mel::new(window, &matrix),
            extractor: Extractor::read(&mut from)?,
            classifier: Classifier::read(&mut from)?,
        };
        from.0.is_empty().then_some(model)
    }
}
