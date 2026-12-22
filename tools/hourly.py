"""Batch 168 cumulative masks in the pinned Chronos-3 Mini aggregation head."""
import hashlib
from pathlib import Path
import sys

import numpy as np
import onnx
from onnx import numpy_helper as tensor

BASE = 'c6490685655d25874c7e69b9a4a09cf228e23d615bf4661e78ce355c63ff2927'


def convert(source, target):
    if target.exists() or hashlib.sha256(source.read_bytes()).hexdigest() != BASE:
        raise ValueError('Expected pinned input and a new destination')
    model = onnx.load(source)
    g = model.graph
    init = {v.name: v for v in g.initializer}
    count = 4 + 168
    # Preserve all four original rows, including both sides of a fractional reset.
    g.initializer.append(tensor.from_array(np.arange(1, 169, dtype=np.int64), 'hours'))
    g.node[3010].input.append('hours')
    for key in ('val_4848', 'val_6059', 'val_6071', 'val_6077', 'val_6101',
                'val_6111', 'val_6129', 'val_6203', 'val_6357', 'val_6399'):
        v = init[key]
        a = tensor.to_array(v).copy()
        a[a == 4] = count
        a[a == 1236] = count * 3 * 103
        v.CopyFrom(tensor.from_array(a, key))
    # Broadcast the exact repeated embedding / rotary constants to the new batch.
    for key in ('expand_42', 'new_ones_11', 'unsqueeze_342', 'unsqueeze_343',
                'unsqueeze_345', 'unsqueeze_346'):
        v = init[key]
        a = tensor.to_array(v)
        axis = a.shape.index(4)
        first = a.take([0], axis=axis)
        if not np.all(a == first):
            raise ValueError(key)
        v.CopyFrom(tensor.from_array(np.repeat(first, count, axis=axis), key))
    del g.value_info[:]
    g.output[1].type.tensor_type.shape.dim[0].dim_value = count
    onnx.checker.check_model(model)
    onnx.save(model, target)
    print(hashlib.sha256(target.read_bytes()).hexdigest())


if __name__ == '__main__':
    convert(*map(Path, sys.argv[1:]))
