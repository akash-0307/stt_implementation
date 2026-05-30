"""
Offline pre-computation of E5 passage embeddings for all taxonomy phrases.
Produces assets/e5/taxonomy_vectors.bin — a flat binary of 694 x 384 float32
values that the Android app loads instead of running 694 on-device forward passes.

Run from the repo root:
    python scripts/precompute_taxonomy_vectors.py

Requirements: onnxruntime, numpy, tokenizers  (all in the Anaconda env)
"""

import json, struct, sys, time
import numpy as np
from pathlib import Path
from tokenizers import Tokenizer
import onnxruntime as ort

ROOT = Path(__file__).parent.parent
TAXONOMY   = ROOT / "app/src/main/assets/scam_taxonomy_flat.json"
MODEL_ONNX = ROOT / "app/src/main/assets/e5/model_quantized.onnx"
TOK_JSON   = ROOT / "app/src/main/assets/e5/tokenizer.json"
OUT_BIN    = ROOT / "app/src/main/assets/e5/taxonomy_vectors.bin"

MAGIC   = 0x53534531   # "SSE1" — must match EmbeddingMatcher.kt MAGIC
VERSION = 1            # bump when model/tokenizer changes
DIM     = 384

def load_phrases(path):
    with open(path, encoding="utf-8") as f:
        data = json.load(f)
    return data["phrases"]   # list of {trigger, severity, cluster, category, ...}

def mean_pool_l2(last_hidden, attention_mask):
    """Mean-pool over non-padding tokens, then L2-normalize."""
    mask = attention_mask[..., np.newaxis].astype(np.float32)  # (1, seq, 1)
    summed = (last_hidden * mask).sum(axis=1)                   # (1, dim)
    counts = mask.sum(axis=1).clip(min=1e-9)
    pooled = summed / counts                                     # (1, dim)
    norm = np.linalg.norm(pooled, axis=-1, keepdims=True).clip(min=1e-9)
    return (pooled / norm).squeeze(0)                           # (dim,)

def embed_batch(sess, tokenizer, texts, is_query):
    prefix = "query: " if is_query else "passage: "
    prefixed = [prefix + t.lower() for t in texts]
    enc = tokenizer.encode_batch(prefixed)
    max_len = max(len(e.ids) for e in enc)
    ids   = np.array([e.ids   + [1] * (max_len - len(e.ids))   for e in enc], dtype=np.int64)
    masks = np.array([e.attention_mask + [0] * (max_len - len(e.attention_mask)) for e in enc], dtype=np.int64)
    types = np.zeros_like(ids)
    out = sess.run(None, {"input_ids": ids, "attention_mask": masks, "token_type_ids": types})
    last_hidden = out[0]  # (batch, seq, dim)
    return np.stack([mean_pool_l2(last_hidden[i:i+1], masks[i:i+1]) for i in range(len(texts))])

def main():
    print(f"Loading taxonomy from {TAXONOMY}")
    phrases = load_phrases(TAXONOMY)
    triggers = [p["trigger"] for p in phrases]
    print(f"  {len(triggers)} phrases")

    print(f"Loading tokenizer from {TOK_JSON}")
    tokenizer = Tokenizer.from_file(str(TOK_JSON))
    tokenizer.enable_truncation(max_length=512)
    tokenizer.enable_padding(pad_id=1, pad_token="<pad>", length=None)  # dynamic

    print(f"Loading ONNX model from {MODEL_ONNX}")
    sess_opts = ort.SessionOptions()
    sess_opts.intra_op_num_threads = 4
    sess = ort.InferenceSession(str(MODEL_ONNX), sess_opts, providers=["CPUExecutionProvider"])

    print(f"Embedding {len(triggers)} passages...")
    t0 = time.time()
    BATCH = 16
    vecs = []
    for i in range(0, len(triggers), BATCH):
        batch = triggers[i : i + BATCH]
        vecs.append(embed_batch(sess, tokenizer, batch, is_query=False))
        done = min(i + BATCH, len(triggers))
        elapsed = time.time() - t0
        eta = elapsed / done * (len(triggers) - done) if done else 0
        print(f"  {done}/{len(triggers)}  {elapsed:.1f}s  ETA {eta:.0f}s", end="\r", flush=True)
    print()

    vectors = np.concatenate(vecs, axis=0)  # (694, 384)
    assert vectors.shape == (len(triggers), DIM), vectors.shape

    OUT_BIN.parent.mkdir(parents=True, exist_ok=True)
    with open(OUT_BIN, "wb") as f:
        f.write(struct.pack(">I", MAGIC))       # big-endian int
        f.write(struct.pack(">I", VERSION))
        f.write(struct.pack(">I", len(triggers)))
        f.write(struct.pack(">I", DIM))
        # vectors as big-endian float32 (Java DataInputStream.readFloat is big-endian)
        for v in vectors:
            f.write(v.astype(">f4").tobytes())

    size_kb = OUT_BIN.stat().st_size // 1024
    print(f"Saved {OUT_BIN} ({size_kb} KB, {len(triggers)} x {DIM} float32)")
    print(f"Total time: {time.time()-t0:.1f}s")

    # Quick sanity: cosine of a known scam phrase with itself should be ~1.0
    test_idx = next(i for i, p in enumerate(phrases) if "OTP" in p["trigger"] or "otp" in p["trigger"].lower())
    q = embed_batch(sess, tokenizer, [triggers[test_idx]], is_query=True)[0]
    score = float(q @ vectors[test_idx])
    print(f"Sanity check — query==passage cosine for '{triggers[test_idx][:60]}': {score:.4f}  (expect ~0.9+)")

if __name__ == "__main__":
    main()
