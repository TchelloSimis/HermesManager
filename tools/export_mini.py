"""Export the local, pinned Amazon Chronos-3 Mini. See docs/BUILD.md.

CPU, no remote code or personal observations. Kept outside the Android build.
"""
import argparse
from collections import namedtuple
import hashlib
import inspect
from pathlib import Path
import tempfile
import textwrap
import types

import chronos
import numpy as np
import onnx
import onnxruntime as ort
import torch

PINS = {'model.safetensors': 'dc42c2b3f18cfac3838af76fc325a54a88ddf44b170268a80f719b133504ca4c',
        'config.json': '3cef5aa4c2a8621292c12b2918b43a817a303efca30af38859726c4245a7b014'}


def digest(path):
    with path.open('rb') as f:
        return hashlib.file_digest(f, 'sha256').hexdigest()


class Mobile(torch.nn.Module):
    def __init__(self, net):
        super().__init__()
        self.net = net

    def aggregate(self, history, patches, mask):
        pred = self.net(context=history, future_covariates=torch.full((1, patches * 16), torch.nan),
                        num_output_patches=patches, aggregation_mask=mask).aggregate_preds
        return pred[0, :, 0, :][:, [11, 51, 91]].clamp(min=0)

    def forward(self, history, remaining):
        # Preserve the original three calls and rounding, also used for the 5 h window.
        short = [self.aggregate(history, n, torch.ones(1, 1, h, dtype=torch.bool))
                 for h, n in ((6, 1), (24, 2), (48, 3))]
        hour = remaining.clamp(1, 168)
        ends = torch.cat([torch.tensor([72, 96]), hour, (hour - 1).clamp(min=1)])
        mask = torch.arange(176).reshape(1, 1, -1) < ends.reshape(1, 4, 1)
        return torch.cat(short, dim=0).round(), self.aggregate(history, 11, mask)


Max = namedtuple('Max', 'values')


def cumulative_max(x, dim=-1):
    if dim != -1 and dim != x.ndim - 1:
        return Max(cumulative_max(x.transpose(dim, -1)).values.transpose(dim, -1))
    mask = torch.ones(x.shape[-1], x.shape[-1], dtype=torch.bool).tril()
    return Max(torch.where(mask, x.unsqueeze(-2), -torch.inf).amax(-1))


def nanmean(x, dim=None, keepdim=False, **kwargs):
    return torch.where(x.isnan(), 0., x).sum(dim, keepdim=keepdim) / (~x.isnan()).float().sum(dim, keepdim=keepdim)


def export(model, args, path):
    # Tensor-only equivalent operations. The constructed masks are nonempty by design;
    # the data-dependent Python guard cannot be traced by dynamo.
    fn = type(model.net)._aggregates
    scope = fn.__globals__.copy()
    source = textwrap.dedent(inspect.getsource(fn))
    guard = 'if not self.training and not (aggregation_mask > 0).any(-1).all():'
    if source.count(guard) != 1:
        raise ValueError('Unsupported Chronos implementation')
    exec(source.replace(guard, 'if False:'), scope)
    original = torch.Tensor.cummax, torch.nanmean, torch.Tensor.nanmean
    for name in ('asinh', 'sinh', 'cosh'):
        torch.onnx.register_custom_op_symbolic('aten::' + name, lambda g, x, op=name.title(): g.op(op, x), 18)
    try:
        model.net._aggregates = types.MethodType(scope['_aggregates'], model.net)
        torch.Tensor.cummax = cumulative_max
        torch.nanmean = torch.Tensor.nanmean = nanmean
        torch.onnx.export(model, args, str(path), dynamo=True, external_data=False, opset_version=20,
                          input_names=['history', 'remaining'], output_names=['q', 'extended'])
    finally:
        torch.Tensor.cummax, torch.nanmean, torch.Tensor.nanmean = original
        model.net._aggregates = types.MethodType(fn, model.net)


def strip(message):
    for field, value in list(message.ListFields()):
        if field.name in ('metadata_props', 'doc_string'):
            message.ClearField(field.name)
        elif field.message_type is not None:
            for obj in value if field.is_repeated else (value,):
                strip(obj)


def parity(model, path):
    opts = ort.SessionOptions()
    opts.intra_op_num_threads = 2
    opts.graph_optimization_level = ort.GraphOptimizationLevel.ORT_ENABLE_BASIC
    s = ort.InferenceSession(str(path), opts, providers=['CPUExecutionProvider'])
    rng = np.random.default_rng(150)
    histories = [np.zeros(336), np.arange(336)%5, rng.poisson(.3,336), rng.poisson(2,336)]
    histories.append(np.r_[np.full(240,np.nan),rng.poisson(1.1,96)])
    histories.append(np.where(np.arange(336)%7==0, np.nan, rng.poisson(.6,336)))
    worst = 0.
    for values in histories:
        x = np.asarray(values, dtype=np.float32)[None]
        for h in (1, 2, 6, 24, 48, 61, 72, 96, 137, 168):
            rem = np.array([h],dtype=np.int64)
            q, extended = s.run(None, {'history':x, 'remaining':rem})
            if q.shape != (3,3) or extended.shape != (4,3):
                raise ValueError('Shapes')
            with torch.no_grad():
                ref = model(torch.from_numpy(x),torch.from_numpy(rem))
            for a,b in zip((q,extended), ref):
                if not (np.isfinite(a).all() and (a>=0).all() and (np.diff(a,axis=1)>=0).all()):
                    raise ValueError('Invalid output')
                worst = max(worst,float(np.abs(a-b.numpy()).max()))
                np.testing.assert_allclose(a,b.numpy(),rtol=0.0002,atol=0.002)
    print('60 parity cases, max abs error',worst)


def main():
    parser=argparse.ArgumentParser()
    parser.add_argument('weights',type=Path)
    parser.add_argument('output',type=Path)
    args=parser.parse_args()
    if args.output.exists() or {p.name for p in args.weights.iterdir()} != set(PINS):
        raise ValueError('Use a fresh output and a directory with only the two pinned inputs')
    if any(digest(args.weights/name)!=pin for name,pin in PINS.items()):
        raise ValueError('Weight or config digest')
    torch.set_num_threads(2)
    net=chronos.Chronos3Pipeline.from_pretrained(str(args.weights),local_files_only=True,
                                                device_map='cpu',dtype='float32').model
    model=Mobile(net).eval()
    with tempfile.TemporaryDirectory(dir=args.output.parent) as tmp:
        path=Path(tmp)/'graph.onnx'
        export(model, ((torch.arange(336)%5).float()[None],torch.tensor([137])), path)
        graph=onnx.load(path)
        strip(graph)
        onnx.checker.check_model(graph)
        onnx.save(graph,path)
        del graph
        parity(model,path)
        print('SHA256',digest(path),path.stat().st_size)
        path.replace(args.output)


if __name__=='__main__':
    main()
