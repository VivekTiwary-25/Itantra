"""Makes the speech model for the nine Indian languages smaller: IndicConformer 600M, encoder in 4 bits.

    pip install onnx onnxruntime onnx_ir numpy soundfile
    python tools/shrink_indic.py <folder assets of the model> <folder with the files of 1.3> <output folder> <folder with recordings>

assets: huggingface.co/ai4bharat/indic-conformer-600m-multilingual, full precision. The files of 1.3 give
the small parts that stay: decoder, joiners, tokens, and the last layer for Kannada from kn.onnx. The recordings show the
method which rounding errors matter (gptq4bit.py): 16 kHz wav, about two minutes in each language, none from a test.
It takes about an hour and 10 GB of memory.
"""
import glob, os, shutil, sys
import onnx, soundfile
import gptq4bit
from shrink_parakeet import prepare, save, shrink

BLOCK = 32
assets, now, out, recordings = sys.argv[1:5]
encoder = os.path.join(assets, "encoder.onnx")
sounds = [gptq4bit.features(soundfile.read(f, dtype="float32", always_2d=True)[0][:16000 * 20, 0]) for f in sorted(glob.glob(os.path.join(recordings, "**", "*.wav"), recursive=True))]
gptq4bit.use(gptq4bit.learn(prepare(encoder), sounds, BLOCK, out + "-work"))
m = shrink(encoder, BLOCK)

def meta(model, **kv):
    del model.metadata_props[:]
    for k, v in kv.items():
        p = model.metadata_props.add(); p.key, p.value = k, str(v)

# RNN-T for eight languages. sherpa-onnx adds 1 for the blank, so 256 here and 257 below.
meta(m, vocab_size=256, subsampling_factor=8, normalize_type="per_feature", pred_rnn_layers=2, pred_hidden=640, model_type="EncDecHybridRNNTCTCBPEModel")
save(m, out, "rnnt-encoder.onnx")

# CTC for Kannada: the same encoder and the same weights file, and one more layer.
m = onnx.load(os.path.join(out, "rnnt-encoder.onnx"), load_external_data=False)
old = onnx.load(os.path.join(now, "kn.onnx"), load_external_data=False)
m.graph.initializer.extend(i for i in old.graph.initializer if i.name in ("ctc_head_W", "ctc_head_b"))
m.graph.node.extend(n for n in old.graph.node if n.name.startswith("ctc_head_"))
del m.graph.output[:]; m.graph.output.extend(old.graph.output)
meta(m, vocab_size=257, subsampling_factor=8, normalize_type="per_feature", language="kn")
onnx.save(m, os.path.join(out, "kn.onnx"))

shutil.copyfile(os.path.join(now, "rnnt-decoder.int8.onnx"), os.path.join(out, "rnnt-decoder.int8.onnx"))
for l in "hi gu mr ml ta te or bn kn".split():
    os.makedirs(os.path.join(out, "languages", l), exist_ok=True)
    shutil.copyfile(os.path.join(now, "languages", l, "tokens.txt"), os.path.join(out, "languages", l, "tokens.txt"))
    if l != "kn": shutil.copyfile(os.path.join(now, f"{l}-joiner.int8.onnx"), os.path.join(out, f"{l}-joiner.int8.onnx"))
print("MB:", sum(os.path.getsize(os.path.join(r, f)) for r, _, fs in os.walk(out) for f in fs) // 10**6)
