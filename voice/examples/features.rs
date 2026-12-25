//! For the training: the same features the phone computes. Reads `model input.pcm output.f32` lines from the standard
//! input (16 kHz, 16 bits, mono) and writes 96 numbers for each 80 ms after the first 760 ms.

use kodovoice::mel::STEP;
use kodovoice::model::Model;
use std::io::BufRead;

fn main() {
    let jobs: Vec<String> = std::io::stdin()
        .lock()
        .lines()
        .map_while(Result::ok)
        .collect();
    let next = std::sync::atomic::AtomicUsize::new(0);
    let threads =
        std::thread::available_parallelism().map_or(1, |n| n.get().saturating_sub(4).max(1));
    std::thread::scope(|scope| {
        for _ in 0..threads {
            scope.spawn(|| {
                while let Some(job) =
                    jobs.get(next.fetch_add(1, std::sync::atomic::Ordering::Relaxed))
                {
                    let mut parts = job.split('\t');
                    let mut path = || parts.next().expect("three paths separated by tabs");
                    let (model, input, output) = (path(), path(), path());
                    let mut model = Model::read(&std::fs::read(model).unwrap()).expect("model");
                    let sound: Vec<i16> = std::fs::read(input)
                        .unwrap()
                        .chunks_exact(2)
                        .map(|b| i16::from_le_bytes([b[0], b[1]]))
                        .collect();
                    let mut all = Vec::new();
                    for step in sound.chunks_exact(STEP) {
                        let chunk = model.mel.step(step.try_into().unwrap());
                        if let Some(features) = model.extractor.step(&chunk) {
                            all.extend(features.iter().flat_map(|x| x.to_le_bytes()));
                        }
                    }
                    std::fs::write(output, all).unwrap();
                }
            });
        }
    });
}
