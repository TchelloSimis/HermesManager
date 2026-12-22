"""Compare each dense cumulative mask to the original variable-horizon model."""
from pathlib import Path
import hashlib
import sys
import numpy as np
import onnxruntime as ort
from hourly import BASE


def session(path):
    opts = ort.SessionOptions()
    opts.intra_op_num_threads = 2
    opts.graph_optimization_level = ort.GraphOptimizationLevel.ORT_ENABLE_BASIC
    return ort.InferenceSession(str(path), opts, providers=['CPUExecutionProvider'])


def compare(original, hourly):
    if hashlib.sha256(original.read_bytes()).hexdigest() != BASE:
        raise ValueError('Wrong reference')
    ref, dense = session(original), session(hourly)
    rng = np.random.default_rng(170)
    worst = 0.
    cases = [np.zeros(336), np.arange(336) % 5, rng.poisson(.2, 336),
             np.r_[np.full(240, np.nan), rng.poisson(1., 96)],
             np.where(np.arange(336) % 7 == 0, np.nan, rng.poisson(.6, 336)),
             np.where(np.arange(336) % 24 == 10, 24., 0.)]
    for i, values in enumerate(cases):
        inputs = dict(history=values.astype(np.float32)[None], remaining=np.array([137], np.int64))
        q, ext = dense.run(None, inputs)
        if ext.shape != (172, 3) or not (np.isfinite(ext).all() and (ext >= 0).all() and (np.diff(ext, axis=1) >= 0).all()):
            raise ValueError('Invalid quantiles')
        for h in range(1, 169):
            inputs['remaining'][0] = h
            short, old = ref.run(None, inputs)
            np.testing.assert_array_equal(short, q)
            np.testing.assert_allclose(ext[h+3], old[2], rtol=2e-4, atol=.002)
            worst = max(worst, float(np.max(np.abs(ext[h+3] - old[2]))))
            if h == 137:
                np.testing.assert_allclose(ext[:4], old, rtol=2e-4, atol=.002)
        print(i + 1, 'histories x 168 hours; worst absolute difference', worst, flush=True)


if __name__ == '__main__':
    compare(*map(Path, sys.argv[1:]))
