"""Makes the English speech model smaller: Parakeet TDT 0.6B v2, encoder in 4 bits.

    pip install onnx onnxruntime onnx_ir numpy
    python tools/shrink_parakeet.py <folder with encoder.onnx and encoder.weights> <folder of the -int8 package> <output folder> [block size, 32 or 128]

encoder.onnx and encoder.weights: huggingface.co/csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v2, decoder, joiner,
tokens.txt and bpe.vocab: the repository with the same name and -int8. Checksums are in docs/SPEECH_FILES.md.
The output folder is what stage_speech_files.py takes as --part parakeet-en-600m=<folder>.
"""
import os, shutil, sys
import numpy as np, onnx
from onnx import helper as h, numpy_helper as nh
from onnxruntime.quantization.matmul_nbits_quantizer import MatMulNBitsQuantizer, DefaultWeightOnlyQuantConfig

KEEP = 1000  # position table: steps of 80 ms on each side, so recordings up to 80 s. LongSound.kt cuts longer ones.
WEIGHTS = "4bit.bin"


def prepare(path):
    """The encoder of a NeMo Conformer with 24 layers, written so that every big matrix can be shrunk."""
    m = onnx.load(path); g = m.graph
    ini = {i.name: i for i in g.initializer}

    # 1. Convolutions of width 1 are matrix products. Written as such, they can be stored in 4 bits too.
    nodes, extra, c = [], [], 0
    for n in g.node:
        w = ini.get(n.input[1]) if n.op_type == "Conv" else None
        at = {a.name: h.get_attribute_value(a) for a in n.attribute} if w is not None else {}
        if w is None or len(w.dims) != 3 or w.dims[2] != 1 or at.get("group", 1) != 1 or any(p for p in at.get("pads", [0])) or any(s != 1 for s in at.get("strides", [1])):
            nodes.append(n); continue
        extra.append(nh.from_array(nh.to_array(w)[:, :, 0].T.copy(), f"pw{c}_W"))
        nodes.append(h.make_node("Transpose", [n.input[0]], [f"pw{c}_a"], name=f"pw{c}_t1", perm=[0, 2, 1]))
        nodes.append(h.make_node("MatMul", [f"pw{c}_a", f"pw{c}_W"], [f"pw{c}_b"], name=f"pw{c}_MatMul"))
        last = f"pw{c}_b"
        if len(n.input) > 2 and n.input[2]:
            nodes.append(h.make_node("Add", [last, n.input[2]], [f"pw{c}_o"], name=f"pw{c}_add")); last = f"pw{c}_o"
        nodes.append(h.make_node("Transpose", [last], [n.output[0]], name=f"pw{c}_t2", perm=[0, 2, 1])); c += 1
    print("convolutions rewritten:", c)

    # 2. The position table is made for 400 s. Keep its middle and move the middle index.
    old = None
    for n in nodes:
        if n.op_type == "Constant" and n.attribute[0].name == "value" and n.attribute[0].t.ByteSize() > 10**7:
            t = nh.to_array(n.attribute[0].t); old = (t.shape[1] + 1) // 2
            n.attribute[0].t.CopyFrom(nh.from_array(t[:, old - KEEP:old + KEEP - 1].copy()))
    moved = 0
    for n in nodes:
        if n.op_type == "Constant" and n.name.startswith("/pos_enc/") and n.attribute[0].t.ByteSize() < 100:
            v = nh.to_array(n.attribute[0].t)
            if v.size == 1 and v.item() == old: n.attribute[0].t.CopyFrom(nh.from_array(np.array(KEEP, dtype=v.dtype).reshape(v.shape))); moved += 1
    assert c == 48 and old == 5000 and moved == 2, (c, old, moved)

    del g.node[:]; g.node.extend(nodes)
    used = {x for n in nodes for x in n.input}
    keep = [i for i in g.initializer if i.name in used]
    del g.initializer[:]; g.initializer.extend(keep + extra)
    return m


def shrink(path, block, eight=None):
    """The same encoder with its big matrices in 4 bits. eight: a rule that says by the name of a matrix product whether it
    gets 8 bits instead."""
    m = prepare(path)

    # 3. Every matrix in 4 bits, or 8 where the rule says so.
    def quantise(m, bits, leave=()):
        q = MatMulNBitsQuantizer(m, algo_config=DefaultWeightOnlyQuantConfig(block_size=block, is_symmetric=True, accuracy_level=4, bits=bits), nodes_to_exclude=leave)
        q.process()
        return q.model.model
    if eight: m = quantise(m, 8, [n.name for n in m.graph.node if n.op_type == "MatMul" and not eight(n.name)])
    return quantise(m, 4)


def save(model, folder, name):
    """The graph, and its weights beside it in one file."""
    os.makedirs(folder, exist_ok=True)
    weights = os.path.join(folder, WEIGHTS)
    if os.path.exists(weights): os.remove(weights)  # onnx would append to it
    path = os.path.join(folder, name)
    onnx.save(model, path, save_as_external_data=True, all_tensors_to_one_file=True, location=WEIGHTS)
    # The app reads the weights inside its own file, and writes their place there into the graph (ApkGraph.kt). With
    # twelve digits everywhere it can do that without moving anything.
    m = onnx.load(path, load_external_data=False)
    for t in [*m.graph.initializer, *(a.t for n in m.graph.node for a in n.attribute if a.HasField("t"))]:
        for e in t.external_data:
            if e.key == "offset": e.value = f"{int(e.value):012d}"
    onnx.save(m, path)


if __name__ == "__main__":
    src, small, out = sys.argv[1:4]
    save(shrink(os.path.join(src, "encoder.onnx"), int(sys.argv[4]) if len(sys.argv) > 4 else 128), out, "encoder.onnx")
    for f in ("decoder.int8.onnx", "joiner.int8.onnx", "tokens.txt", "bpe.vocab"): shutil.copyfile(os.path.join(small, f), os.path.join(out, f))
    print("MB:", sum(os.path.getsize(os.path.join(out, f)) for f in os.listdir(out)) // 10**6)
