"""Writes the model file that the engine reads (see src/model.rs).

The extractor is the `speech_embedding` of Google, converted by openWakeWord (both Apache 2.0). The classifier is ours.
"""
import numpy as np
import onnx
from onnx import numpy_helper


def tensors(path):
    return onnx.load(path), lambda m: {i.name: numpy_helper.to_array(i) for i in m.graph.initializer}


def extractor_numbers(mel_path, embedding_path):
    mel, read = tensors(mel_path)
    known = read(mel)
    # At the frequency zero the cosine is 1: what is left is the window.
    yield known["0.stft.conv_real.weight"][0, 0]
    yield known["1.melW"]
    net, read = tensors(embedding_path)
    known = read(net)
    convolutions = [n for n in net.graph.node if n.op_type == "Conv"]
    yield next(known[n.input[1]] for n in net.graph.node if n.op_type == "Max").reshape(1)
    for node in convolutions:
        weights = known[node.input[1]]  # output, input, time, bands
        output, inputs = weights.shape[:2]
        yield weights.reshape(output, inputs, -1).transpose(2, 1, 0)  # tap, input, output
        yield known[node.input[2]] if len(node.input) > 2 else np.zeros(output)


def write(path, mel_path, embedding_path, threshold, mean, scale, layers):
    numbers = [*extractor_numbers(mel_path, embedding_path), np.array([threshold]), mean, scale]
    for weights, bias in layers:  # weights: input, output
        numbers += [weights, bias]
    with open(path, "wb") as out:
        out.write(b"KODOWAKE" + (1).to_bytes(4, "little"))
        for n in numbers:
            out.write(np.ascontiguousarray(n, dtype="<f4").tobytes())
