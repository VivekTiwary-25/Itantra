"""4 bits with less loss: each rounding error is made up for in the numbers that follow (GPTQ, arxiv.org/abs/2210.17323).

What counts is the sound the model hears, so it needs some recordings: features of speech that no test uses.
The result has the size and the format of the ordinary 4 bits (symmetric, as the fast code for phones wants it).
"""
import os, pickle, time
from concurrent.futures import ThreadPoolExecutor
import numpy as np, onnx, onnxruntime as ort
from onnx import helper as h, numpy_helper as nh
from onnxruntime.quantization import matmul_nbits_quantizer as nb

TRIES = np.linspace(0.68, 1.0, 9, dtype=np.float32)
AT_ONCE = 1.2e9  # bytes for the matrices of one pass over the recordings


def features(x):
    """What sherpa-onnx gives a NeMo model: 80 mel bands of 16 kHz sound, each with mean 0 and deviation 1."""
    to = lambda f: np.where(f < 1000, f * 3 / 200, 15 + np.log(np.maximum(f, 1e-9) / 1000) * 27 / np.log(6.4))
    back = lambda m: np.where(m < 15, m * 200 / 3, 1000 * np.exp((m - 15) * np.log(6.4) / 27))
    p = back(np.linspace(to(np.array(0.)), to(np.array(8000.)), 82)); f = np.linspace(0, 8000, 257)
    bank = np.maximum(0, np.minimum((f - p[:-2, None]) / np.diff(p)[:-1, None], (p[2:, None] - f) / np.diff(p)[1:, None])) * (2 / (p[2:] - p[:-2]))[:, None]
    window = np.zeros(512); window[56:456] = np.hanning(400)
    x = np.pad(np.append(x[0], x[1:] - .97 * x[:-1]), 256)
    y = np.log(bank @ (np.abs(np.fft.rfft(np.lib.stride_tricks.sliding_window_view(x, 512)[::160] * window)) ** 2).T + 2 ** -24)
    return ((y - y.mean(1, keepdims=True)) / (y.std(1, ddof=1, keepdims=True) + 1e-5)).astype(np.float32)[None]


def steps(w):
    """The step for each row of w (blocks, numbers) with the smallest squared error among those tried."""
    top = np.take_along_axis(w, np.abs(w).argmax(1)[:, None], 1); best, least = np.zeros_like(top), np.full_like(top, np.inf)
    for side in (-8, 7):
        for f in TRIES:
            s = top * f / side
            q = np.clip(np.rint(np.divide(w, s, out=np.zeros_like(w), where=s != 0)), -8, 7); qq = (q * q).sum(1, keepdims=True)
            s = np.divide((w * q).sum(1, keepdims=True), qq, out=np.zeros_like(top), where=qq > 0)
            e = ((w - q * s) ** 2).sum(1, keepdims=True); best = np.where(e < least, s, best); least = np.minimum(e, least)
    return best


def solve(weight, H, block, damp=0.01, group=128):
    """weight (inputs, outputs) and H = the sum of x x^T over its inputs x. Whole numbers -8..7 and steps, per output and block."""
    K, N = weight.shape; W = weight.T.astype(np.float32).copy(); H = H.astype(np.float64)
    dead = np.diag(H) == 0; H[dead, dead] = 1
    H[np.diag_indices(K)] += damp * np.mean(np.diag(H))
    L = np.linalg.cholesky(np.linalg.inv(H)).T.astype(np.float32)  # upper
    n = -(-K // block); Q = np.zeros((N, n * block), np.int8); S = np.zeros((N, n), np.float32)
    for a in range(0, K, group):
        b = min(a + group, K); E = np.zeros((N, b - a), np.float32)
        for i in range(a, b):
            if i % block == 0: s = steps(W[:, i:min(i + block, K)]); S[:, i // block] = s[:, 0]
            w = W[:, i]; q = np.clip(np.rint(np.divide(w, s[:, 0], out=np.zeros_like(w), where=s[:, 0] != 0)), -8, 7)
            Q[:, i] = q; e = (w - q * s[:, 0]) / L[i, i]; E[:, i - a] = e
            W[:, i + 1:b] -= np.outer(e, L[i, i + 1:b])
        W[:, b:] -= E @ L[a:b, b:]
    return Q, S


def products(m):
    ini = {i.name: i for i in m.graph.initializer}
    return [(n, ini[n.input[1]]) for n in m.graph.node if n.op_type == "MatMul" and n.input[1] in ini and len(ini[n.input[1]].dims) == 2]


def learn(m, sounds, block, work, threads=6):
    """{weight name: (whole numbers, steps)} for all big matrices of the prepared model m. work: a folder with room for the model."""
    os.makedirs(work, exist_ok=True); path = os.path.join(work, "full.onnx")
    if os.path.exists(path + ".bin"): os.remove(path + ".bin")
    kept = os.path.join(work, "learnt.pkl"); done = pickle.load(open(kept, "rb")) if os.path.exists(kept) else {}  # goes on where it was stopped
    todo = [x for x in products(m) if x[1].name not in done]; outputs = list(m.graph.output); first = [i.name for i in m.graph.input]
    onnx.save(m, path, save_as_external_data=True, all_tensors_to_one_file=True, location="full.onnx.bin", convert_attribute=False)
    small = onnx.load(path, load_external_data=False)
    while todo:
        part, size = [], 0
        while todo and (not part or size + todo[0][1].dims[0] ** 2 * 4 < AT_ONCE): size += todo[0][1].dims[0] ** 2 * 4; part.append(todo.pop(0))
        names = sorted({n.input[0] for n, _ in part}); t = time.time()
        g = onnx.ModelProto(); g.CopyFrom(small); g.graph.output.extend(h.make_tensor_value_info(x, onnx.TensorProto.FLOAT, None) for x in names if x not in {o.name for o in outputs})
        p = os.path.join(work, "part.onnx"); onnx.save(g, p)
        o = ort.SessionOptions(); o.intra_op_num_threads = threads; o.log_severity_level = 3
        s = ort.InferenceSession(p, o, providers=["CPUExecutionProvider"]); H, wait = {}, {name: [] for name in names}
        def add(name):  # many recordings at a time: each sum is as big as the matrix squared
            v = np.concatenate(wait[name]); wait[name].clear()
            if name in H: H[name] += v.T @ v
            else: H[name] = v.T @ v
        for k, x in enumerate(sounds, 1):
            for name, v in zip(names, s.run(names, {first[0]: x, first[1]: np.array([x.shape[2]], np.int64)})): wait[name].append(v.reshape(-1, v.shape[-1]))
            if k % 12 == 0 or k == len(sounds):
                for name in names: add(name)
        del s; heard = time.time() - t
        def one(job): n, i = job; done[i.name] = solve(nh.to_array(i, work), H[n.input[0]], block)
        with ThreadPoolExecutor(3) as pool: list(pool.map(one, part))
        pickle.dump(done, open(kept, "wb"))
        print("%d matrices left, heard %.0f s, solved %.0f s" % (len(todo), heard, time.time() - t - heard), flush=True)
    return done


def use(done):
    """Lets onnxruntime's quantiser store what was learnt."""
    class Quantiser(nb.DefaultWeightOnlyQuantizer):
        def quantize_matmul(self, node, graph_stack): self.name = node.input[1]; return super().quantize_matmul(node, graph_stack)
        def qbits_block_quant(self, weight):
            if self.config.bits != 4 or self.name not in done: return super().qbits_block_quant(weight)
            Q, S = done[self.name]; u = (Q + 8).astype(np.uint8)
            return (u[:, 0::2] | (u[:, 1::2] << 4)).reshape(S.shape[0], S.shape[1], -1), S.astype(weight.dtype), np.zeros(1, np.uint8)
    nb.DefaultWeightOnlyQuantizer = Quantiser
