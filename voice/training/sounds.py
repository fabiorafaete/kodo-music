"""Real Brazilian speech (FLEURS, CC BY 4.0) and music (Free Music Archive, only commercial use allowed, CC BY) as
16 kHz raw files. Nothing is extracted by its own path: the archives come from the internet.

    python sounds.py DOWNLOADS_FOLDER OUTPUT_FOLDER
"""
import io
import pathlib
import sys
import tarfile

import numpy as np
import pyarrow.parquet as parquet
import soundfile
from scipy.signal import resample_poly

PIECE = 16000 * 300


def mono(data):
    sound, rate = soundfile.read(io.BytesIO(data), dtype="float32", always_2d=True)
    sound = sound.mean(axis=1)
    if rate != 16000:
        sound = resample_poly(sound, 16000, rate)
    peak = np.abs(sound).max(initial=0)
    return (sound / peak * 20000).astype("<i2") if peak > 0.001 else np.zeros(0, "<i2")


class Pieces:
    """Five minutes in each file."""

    def __init__(self, folder):
        self.folder, self.rest, self.count = folder, np.zeros(0, "<i2"), 0
        folder.mkdir(parents=True, exist_ok=True)

    def add(self, sound):
        self.rest = np.concatenate([self.rest, sound])
        while len(self.rest) >= PIECE:
            self.rest[:PIECE].tofile(self.folder / f"{self.count:04}.pcm")
            self.rest, self.count = self.rest[PIECE:], self.count + 1


def speech(path, out):
    pieces = Pieces(out)
    with tarfile.open(path, "r|gz") as tar:
        for member in tar:
            if member.isfile() and member.name.endswith(".wav"):
                pieces.add(mono(tar.extractfile(member).read()))
    print(out.name, pieces.count, flush=True)


def music(path, out, limit):
    pieces = Pieces(out)
    file = parquet.ParquetFile(path)
    for batch in file.iter_batches(batch_size=4, columns=["audio"]):
        for audio in batch.column("audio").to_pylist():
            try:
                pieces.add(mono(audio["bytes"])[:16000 * 120])
            except soundfile.LibsndfileError:
                continue
        if pieces.count >= limit:
            break
    print(out.name, pieces.count, flush=True)


if __name__ == "__main__":
    source, out = map(pathlib.Path, sys.argv[1:3])
    music(source / "fma_00000.parquet", out / "music-train", 180)
    music(source / "fma_00006.parquet", out / "music-test", 96)
    for part in ("dev", "test", "train"):
        speech(source / f"fleurs_{part}.tgz", out / f"speech-{part}")
