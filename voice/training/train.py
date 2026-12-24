"""Trains the classifier of "Kodo" and writes the model of the app.

    python train.py mix WORK_FOLDER FEATURES_PROGRAM     makes the mixtures and their features
    python train.py fit WORK_FOLDER MODEL_FILE           trains, measures and writes the model

WORK_FOLDER has `speech` (speech.py), `sounds` (sounds.py) and `dl` with melspectrogram.onnx and embedding_model.onnx.
Everything measured is with voices, speech and music that the training did not see.
"""
import multiprocessing
import pathlib
import subprocess
import sys

import numpy as np

import export

RATE, CHUNK, STEPS, HIDDEN = 16000, 1280, 8, 96  # the last two as in wake.rs
CLIP = CHUNK * 42
FIRST = 10  # chunks until the first features
FALSE_CALLS_AN_HOUR = 1.2  # fewer would mean calling many times until it hears


def power(x):
    return float(np.mean(x ** 2)) + 1e-9


class Noise:
    def __init__(self, folder, rng):
        self.sounds, self.rng = [np.memmap(p, "<i2", "r") for p in sorted(folder.glob("*.pcm"))], rng

    def take(self, n):
        sound = self.sounds[self.rng.integers(len(self.sounds))]
        at = self.rng.integers(len(sound) - n)
        return sound[at:at + n].astype(np.float32) / 32768


def room(x, rng):
    """A room: the direct sound and an echo that dies away."""
    size = int(rng.uniform(0.08, 0.5) * RATE)
    echo = rng.standard_normal(size) * np.exp(-6.9 * np.arange(size) / size)
    echo *= rng.uniform(0.1, 0.8) / np.sqrt(np.sum(echo ** 2))
    echo[0] = 1
    n = 1 << (len(x) + size).bit_length()
    return np.fft.irfft(np.fft.rfft(x, n) * np.fft.rfft(echo, n), n)[:len(x)]


def color(x, rng):
    """Another microphone: up to 8 dB more or less along the frequencies."""
    spectrum = np.fft.rfft(x)
    curve = np.interp(np.linspace(0, 1, len(spectrum)), np.linspace(0, 1, 7), rng.uniform(-8, 8, 7))
    return np.fft.irfft(spectrum * 10 ** (curve / 20), len(x))


def clip(voice, end, music, speech, rng, snr):
    """The voice ends at `end`, with something before, after and around it."""
    out = np.zeros(CLIP)
    start = max(0, end - len(voice))
    out[start:end] = voice[-(end - start):]
    loud = power(voice)
    if rng.random() < 0.55:  # the order comes right after the name
        after = end + int(rng.uniform(0.02, 0.35) * RATE)
        rest = speech.take(CLIP - after)
        out[after:] += rest * np.sqrt(loud / power(rest)) * rng.uniform(0.5, 1.2)
    if start > 0 and rng.random() < 0.3:
        before = speech.take(start)
        out[:start] += before * np.sqrt(loud / power(before)) * rng.uniform(0.2, 1.0)
    if rng.random() < 0.6:
        out = room(out, rng)
    if snr is not None:
        around = music.take(CLIP) if rng.random() < 0.8 else speech.take(CLIP)
        out += around * np.sqrt(loud / power(around)) * 10 ** (-snr / 20)
    out += rng.standard_normal(CLIP) * np.sqrt(loud) * 10 ** (-rng.uniform(15, 50) / 20)
    if rng.random() < 0.7:
        out = color(out, rng)
    return out / np.abs(out).max() * 10 ** (rng.uniform(-36, -0.5) / 20)


def mixture(job):
    work, kind, part, number, files, snr, seed = job
    rng = np.random.default_rng(seed)
    side = "test" if part == "test" else "train"
    music, speech = Noise(work / f"sounds/music-{side}", rng), Noise(work / f"sounds/speech-{side}", rng)
    sounds, ends = [], []
    for i, path in enumerate(files):
        voice = np.fromfile(path, "<i2").astype(np.float32) / 32768
        end = int(rng.uniform(1.9, 2.6) * RATE)
        level = rng.uniform(-5, 22) if snr == "any" else snr
        if snr == "any" and rng.random() < 0.25:
            level = None
        sounds.append((clip(voice[-end:], end, music, speech, rng, level) * 32767).astype("<i2"))
        ends.append(i * CLIP + end)
    name = work / f"mix/{kind}-{part}-{number}"
    np.concatenate(sounds).tofile(f"{name}.pcm")
    np.save(f"{name}.npy", np.array(ends))
    return name


def background(job):
    """Speech over music, without the name."""
    work, side, number, seed = job
    rng = np.random.default_rng(seed)
    n = RATE * 300
    voice, song = (Noise(work / f"sounds/{k}-{side}", rng).take(n - 1) for k in ("speech", "music"))
    mixed = voice / np.sqrt(power(voice)) + song / np.sqrt(power(song)) * 10 ** (rng.uniform(-10, 10) / 20)
    path = work / f"mix/both-{side}-{number}"
    (mixed / np.abs(mixed).max() * 32767 * rng.uniform(0.05, 1)).astype("<i2").tofile(f"{path}.pcm")
    return path


def voices(folder):
    """Without the files that an interrupted run left empty."""
    return sorted(p for p in folder.glob("*.pcm") if p.stat().st_size > RATE // 5)


def mix(work, program):
    (work / "mix").mkdir(exist_ok=True)
    base = work / "base.bin"
    zero = np.zeros
    export.write(base, work / "dl/melspectrogram.onnx", work / "dl/embedding_model.onnx", 0.5, zero(96), np.ones(96),
                 [(zero((a, b)), zero(b)) for a, b in ((STEPS * 96, HIDDEN), (HIDDEN, HIDDEN), (HIDDEN, 1))])
    rng = np.random.default_rng(1)
    jobs = []
    for kind, times in (("name", 2), ("alike", 2)):
        files = voices(work / f"speech/{kind}-train")
        for turn in range(times):
            order = [files[i] for i in rng.permutation(len(files))]
            jobs += [(work, kind, "train", f"{turn}-{i}", order[i:i + 500], "any", len(jobs)) for i in range(0, len(order), 500)]
        test = voices(work / f"speech/{kind}-test")
        jobs += [(work, kind, "test", f"snr{snr}", test, snr, 9000 + i) for i, snr in enumerate((None, 10, 5, 0, -5))]
    with multiprocessing.Pool(7) as pool:
        done = pool.map(mixture, jobs, chunksize=1)
        done += pool.map(background, [(work, "train", i, 500 + i) for i in range(60)] + [(work, "test", i, 700 + i) for i in range(24)])
    (work / "features").mkdir(exist_ok=True)
    sources = [f"{d}.pcm" for d in done] + [str(p) for p in (work / "sounds").glob("*/*.pcm")]
    lines = []
    for source in map(pathlib.Path, sources):
        name = source.stem if source.parent.name == "mix" else f"{source.parent.name}-{source.stem}"
        lines.append(f"{base}\t{source}\t{work / 'features' / name}.f32")
    subprocess.run([program], input="\n".join(lines) + "\n", text=True, check=True)
    print(len(lines), "files of features")


def features(path):
    """In half of the size: everything has to fit in the memory of a common computer."""
    return np.fromfile(path, "<f4").reshape(-1, 96).astype("f2")


def fit(work, model_path):
    import torch

    torch.manual_seed(0)
    torch.set_num_threads(8)
    rng = np.random.default_rng(0)
    folder = work / "features"

    def windows(kind, part, *groups):
        """Features and, for each group of offsets in seconds from the end of the voice, where the windows end."""
        feats, last, at = [], [[] for _ in groups], 0
        for path in sorted(folder.glob(f"{kind}-{part}-*.f32")):
            x = features(path)
            ends = np.load(work / f"mix/{path.stem}.npy")
            for group, offsets in zip(last, groups):
                for offset in offsets:
                    i = ((ends + offset * RATE) // CHUNK).astype(int) - FIRST
                    group.append(i[(i >= STEPS - 1) & (i < len(x))] + at)
            feats.append(x)
            at += len(x)
        return np.concatenate(feats), *map(np.concatenate, last)

    after = (0.05, 0.13, 0.21, 0.29, 0.37)
    before = (-0.32, -0.45, -0.7)
    names, positive, early = windows("name", "train", after, before)
    alike, close = windows("alike", "train", np.arange(-0.4, 0.8, 0.08))
    others = [features(p) for p in sorted(folder.glob("*-train-*.f32")) if not p.name.startswith(("name", "alike"))]
    close = close + len(names)
    x = np.concatenate([names, alike, *others])
    offset = len(names) + len(alike)
    del names, alike, others
    long = np.arange(offset + STEPS, len(x))
    some = x[rng.integers(len(x), size=200000)].astype("f4")
    mean, scale = some.mean(0), 1 / some.std(0)
    for i in range(0, len(x), 100000):
        x[i:i + 100000] = (x[i:i + 100000] - mean) * scale
    data = torch.from_numpy(x)
    reach = torch.arange(-STEPS + 1, 1)
    net = torch.nn.Sequential(torch.nn.Linear(STEPS * 96, HIDDEN), torch.nn.ReLU(), torch.nn.Dropout(0.3),
                              torch.nn.Linear(HIDDEN, HIDDEN), torch.nn.ReLU(), torch.nn.Linear(HIDDEN, 1))
    pick = lambda i: data[torch.from_numpy(np.asarray(i))[:, None] + reach].float().flatten(1)
    hard = np.concatenate([close, early])
    rounds = ((3000, 1e-3), (3000, 7e-4), (4000, 3e-4), (4000, 1e-4))
    for turn, (steps, rate) in enumerate(rounds):
        optimizer = torch.optim.AdamW(net.parameters(), lr=rate, weight_decay=0.01)
        net.train()
        for _ in range(steps):
            batch = np.concatenate([rng.choice(positive, 256), rng.choice(hard, 512), rng.choice(long, 512)])
            wanted = torch.zeros(len(batch))
            wanted[:256] = 1
            heard = net(pick(batch) + torch.randn(len(batch), STEPS * 96) * 0.1).squeeze(1)
            loss = torch.nn.functional.binary_cross_entropy_with_logits(heard, wanted * 0.98 + 0.01)
            optimizer.zero_grad()
            loss.backward()
            optimizer.step()
        net.eval()
        with torch.no_grad():
            scores = np.concatenate([net(pick(long[i:i + 8192])).squeeze(1).numpy() for i in range(0, len(long), 8192)])
        worst = long[np.argsort(-scores)[:60000]]
        hard = np.concatenate([close, early, worst])
        print(f"round {turn}: loss {loss.item():.4f}, worst background {np.sort(scores)[-5:].round(1)}", flush=True)
    measure(work, folder, net, mean, scale, model_path)


def measure(work, folder, net, mean, scale, model_path):
    import torch

    def scores(path):
        x = torch.from_numpy(((np.fromfile(path, "<f4").reshape(-1, 96) - mean) * scale).astype("f4"))
        with torch.no_grad():
            all_steps = x.unfold(0, STEPS, 1).permute(0, 2, 1).flatten(1)
            s = torch.sigmoid(torch.cat([net(all_steps[i:i + 8192]) for i in range(0, len(all_steps), 8192)])).squeeze(1).numpy()
        both = np.minimum(s[1:], s[:-1])  # two steps in a row
        return np.concatenate([np.zeros(STEPS), both])  # aligned with the features

    background_scores = {k: [scores(p) for p in sorted(folder.glob(f"{k}-*.f32"))]
                         for k in ("speech-dev", "speech-test", "music-test", "both-test")}
    tests = {k: [(p.stem, scores(p), np.load(work / f"mix/{p.stem}.npy")) for p in sorted(folder.glob(f"{k}-test-*.f32"))]
             for k in ("name", "alike")}

    def calls(s, threshold):
        """How many separate calls, with the rest of 2 seconds of the engine."""
        count, free = 0, 0
        for i in np.flatnonzero(s >= threshold):
            if i >= free:
                count, free = count + 1, i + 25
        return count

    def hit(s, ends, threshold):
        last = (ends // CHUNK) - FIRST
        return float(np.mean([s[max(0, i - 2):i + 8].max(initial=0) >= threshold for i in last]))

    chosen = 0.99
    for threshold in (0.5, 0.7, 0.8, 0.9, 0.93, 0.95, 0.97, 0.98):
        hours = {k: sum(map(len, v)) * 0.08 / 3600 for k, v in background_scores.items()}
        false = {k: sum(calls(s, threshold) for s in v) for k, v in background_scores.items()}
        # The threshold is chosen with half of the sounds, and the other half says how good it is.
        rate, unseen = (sum(calls(s, threshold) for v in background_scores.values() for s in v[half::2])
                        / sum(len(s) * 0.08 / 3600 for v in background_scores.values() for s in v[half::2])
                        for half in (0, 1))
        if rate <= FALSE_CALLS_AN_HOUR and threshold < chosen:
            chosen = threshold
        print(f"\nthreshold {threshold}: {rate:.2f} false calls per hour, {unseen:.2f} in the half not used to choose: " +
              ", ".join(f"{k} {false[k]} in {hours[k]:.1f} h" for k in false))
        for kind, all_tests in tests.items():
            print(f"  {kind}: " + ", ".join(f"{n.split('-')[-1] if 'snr-' not in n else 'snr-5'} {hit(s, e, threshold):.0%}" for n, s, e in all_tests))
    dense = [m for m in net if isinstance(m, torch.nn.Linear)]
    export.write(model_path, work / "dl/melspectrogram.onnx", work / "dl/embedding_model.onnx", chosen, mean, scale,
                 [(m.weight.detach().numpy().T, m.bias.detach().numpy()) for m in dense])
    print("\nthreshold of the app:", chosen)


if __name__ == "__main__":
    {"mix": mix, "fit": fit}[sys.argv[1]](pathlib.Path(sys.argv[2]), sys.argv[3])
