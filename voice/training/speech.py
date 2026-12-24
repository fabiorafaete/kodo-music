"""Makes the speech of the training with Piper: many voices saying "Kodo", and phrases that only sound like it, alone and
with an order in the same breath ("Kodo próxima"). The names of these end with where the first part ends, in samples.

    python speech.py VOICES_FOLDER OUTPUT_FOLDER

Every voice reads Brazilian phonemes, whatever its language: that is what gives hundreds of speakers.
"""
import multiprocessing
import pathlib
import random
import sys

import numpy as np

# "Kodo" is said with the closed and with the open vowel.
# Some people greet it first, and that also works.
NAME = ["Kôdo", "Kôdo!", "Kôdo.", "Kôdu", "Kôdô", "Kódo", "Kódo!", "Ei Kôdo", "Ei, Kôdo!", "Oi Kôdo"]
ALIKE = """e quando|ei todo|ei todo mundo|ei cara|código|eu como tudo|ei corpo|e todo mundo|aí como|rei do gado|ei coisa|
quando|e com todo|ei couro|ecoando|sei como|ei você|ei Google|Alexa|ok Google|ei cacau|tudo|ei Cláudio|ei Camilo|ei Rodrigo|
ei Cota|ei|ei gente|ei quando for|eu quero tudo|e o Caio|lei do cão|meio copo|ei doutor|e contudo|ei Pedro|sei quanto|
ei com dó|ei moço|falei com todos|peguei quando|veio todo mundo|ei Diogo|ei pode|ei tudo bem|o rei comeu|ei povo|hei de cantar|
ei conta tudo|bem cotado|cheio de dor|é o Costa|ei Cadu|ei Toddy|ei Bento|aquele todo|deitei cedo|ei Marcos|e como|ecoou|
ei toque|próxima música|toca a música|aumenta o volume|pausa|playlist sertanejo|ei coloca|ei corre|e corro|ei Codinho|
todo|toda|todo dia|como|como é|corro|corpo|copo|gordo|acordo|de acordo|acorde|concordo|coco|toco|foto|moto|voto|modo|lodo|rodo|
bordo|banco do Brasil|pouco do|disco do|palco do|marco do|fico do|com o do|como do|picolé do|cobra|conto|condomínio|
código de barras|podo|bode|pode|pôde|onde|cadê o|cadeado|quando|quanto|codorna|colo|couro|coro|corda|cota|copa|comigo""".replace("\n", "").split("|")
ORDERS = """próxima|próxima música|próxima playlist|pausa|pausar|para|para a música|toca Evidências|toca a playlist forró|
toque sertanejo|toque a playlist de rock|toca uma música|anterior|volta|volta a música|continua|aumenta o volume|aumenta|
abaixa o volume|abaixa|volume cinco|volume cinquenta|que música é essa|coloca Djavan|coloca a próxima|pula|pula essa|pula para a música cinco|
modo aleatório|curtir|baixa essa música|procure a música Asa Branca|procura Legião Urbana|passa|avança|ajuda|cancela|desliga|
playlist anterior|recomeça|quero ouvir samba|bota um pagode""".replace("\n", "").split("|")
HELD_OUT_ORDERS = ["encerra", "diminui o volume", "repete", "tocar Marisa Monte", "seguinte", "mais alto", "mostra os comandos"]
KINDS = {"name": (NAME, False), "alike": (ALIKE, False), "joined": (NAME, True), "mixed": (ALIKE, True)}
HELD_OUT_VOICES = ("pt_BR-jeff",)
PROCESSES = 4  # each one has a whole voice in memory
HELD_OUT_EVERY = 9  # speakers of the large voice


def render(job):
    voice_path, out, kind, count, seed = job
    import onnx
    import onnxruntime
    from piper_tts import PiperVoice, SynthesisConfig
    from piper_tts.patch_voice_with_alignment import add_alignment_output
    from scipy.signal import resample_poly

    rng = random.Random(seed)
    voice = PiperVoice.load(voice_path, include_alignments=True)
    options = onnxruntime.SessionOptions()
    options.intra_op_num_threads = 1
    model = onnx.load(str(voice_path))
    add_alignment_output(model)
    voice.session = onnxruntime.InferenceSession(model.SerializeToString(), options, providers=["CPUExecutionProvider"])
    del model
    speakers = voice.config.num_speakers
    voice.config.espeak_voice = "pt-br"
    known = voice.config.phoneme_id_map
    rate = voice.config.sample_rate
    name = pathlib.Path(voice_path).stem.replace("-medium", "")
    for i in range(count):
        speaker = rng.randrange(speakers)
        held = name.startswith(HELD_OUT_VOICES) or (speakers > 100 and speaker % HELD_OUT_EVERY == 0)
        texts, with_order = KINDS[kind]
        first = rng.choice(texts)
        phonemes = lambda text: [p for sentence in voice.phonemize(text) for p in sentence if p in known]
        if with_order:
            first = first.rstrip("!.").replace(",", "")
            ids = phonemes(f"{first} {rng.choice(ORDERS + HELD_OUT_ORDERS if held else ORDERS)}")
            # The first part ends at the same space as when it is said alone.
            spaces = [at for at, p in enumerate(ids) if p == " "]
            first_ids = ids[:spaces[phonemes(first).count(" ")]]
        else:
            ids = first_ids = phonemes(first)
        settings = SynthesisConfig(
            speaker_id=speaker if speakers > 1 else None,
            length_scale=rng.uniform(0.95, 1.6) if with_order else rng.uniform(0.75, 1.45), noise_scale=rng.uniform(0.3, 1.0), noise_w_scale=rng.uniform(0.3, 1.0),
        )
        sound, lengths = voice.phoneme_ids_to_audio(voice.phonemes_to_ids(ids), settings, include_alignments=True)
        first_end = int(lengths[:len(voice.phonemes_to_ids(first_ids)) - 1].sum()) * 16000 // rate
        sound = resample_poly(sound, 16000, rate)
        loud = np.flatnonzero(np.abs(sound) > 0.03 * np.abs(sound).max())
        sound = sound[loud[0]:loud[-1] + 1]
        folder = out / f"{kind}-{'test' if held else 'train'}"
        end = f"-e{first_end - loud[0]}" if with_order else ""
        (sound / np.abs(sound).max() * 30000).astype("<i2").tofile(folder / f"{name}-{speaker}-{seed}-{i}{end}.pcm")
    return name, kind, count


def main():
    voices, out = map(pathlib.Path, sys.argv[1:3])
    for kind in KINDS:
        for part in ("train", "test"):
            (out / f"{kind}-{part}").mkdir(parents=True, exist_ok=True)
    jobs = []
    for path in sorted(voices.glob("*-medium.onnx")):
        many = "libritts" in path.name
        for kind, count in (("name", 6400 if many else 420), ("alike", 4800 if many else 300),
                            ("joined", 6400 if many else 420), ("mixed", 4800 if many else 300)):
            parts = 16 if many else 1
            jobs += [(path, out, kind, count // parts, len(jobs) * 100 + p) for p in range(parts)]
    with multiprocessing.Pool(PROCESSES) as pool:
        for done in pool.imap_unordered(render, jobs):
            print(*done, flush=True)


if __name__ == "__main__":
    main()
