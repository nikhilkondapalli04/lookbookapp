"""CPU inference for the trained MobileNetV3 Small dual-head network."""
from pathlib import Path

import numpy as np
from numpy.lib.stride_tricks import sliding_window_view


def hard_swish(x):
    return x * np.clip(x + 3, 0, 6) / 6


class NumpyGarmentModel:
    def __init__(self, path: Path):
        with np.load(path, allow_pickle=False) as archive:
            self.weights = dict(archive)

    def _linear(self, x, name):
        w = self.weights
        return w[name + ".weight"].reshape(-1, x.size) @ x + w[name + ".bias"]

    def _conv_bn(self, x, name, stride=1):
        w = self.weights
        kernel = w[name + ".0.weight"]
        size = kernel.shape[-1]
        if size == 1:
            out = np.einsum("oc,chw->ohw", kernel[:, :, 0, 0], x)
        else:
            pad = size // 2
            padded = np.pad(x, ((0, 0), (pad, pad), (pad, pad)))
            patches = sliding_window_view(padded, (size, size), axis=(1, 2))
            patches = patches[:, ::stride, ::stride]
            if kernel.shape[1] == 1:
                out = np.einsum("cij,chwij->chw", kernel[:, 0], patches)
            else:
                out = np.einsum("ocij,chwij->ohw", kernel, patches)
        bn = name + ".1."
        scale = w[bn + "weight"] / np.sqrt(w[bn + "running_var"] + 0.001)
        bias = w[bn + "bias"] - scale * w[bn + "running_mean"]
        return out * scale[:, None, None] + bias[:, None, None]

    def predict(self, x: np.ndarray) -> tuple[float, np.ndarray]:
        x = hard_swish(self._conv_bn(x, "features.0", 2))
        for i in range(1, 12):
            residual = x
            prefix = f"features.{i}.block."
            activate = hard_swish if i >= 4 else lambda t: np.maximum(t, 0)
            depth = 0 if i == 1 else 1
            if depth:
                x = activate(self._conv_bn(x, prefix + "0"))
            stride = 2 if i in (1, 2, 4, 9) else 1
            x = activate(self._conv_bn(x, prefix + str(depth), stride))
            project = depth + 1
            if i not in (2, 3):
                se = prefix + str(project)
                hidden = np.maximum(self._linear(x.mean((1, 2)), se + ".fc1"), 0)
                gate = np.clip(self._linear(hidden, se + ".fc2") + 3, 0, 6) / 6
                x *= gate[:, None, None]
                project += 1
            x = self._conv_bn(x, prefix + str(project))
            if stride == 1 and x.shape == residual.shape:
                x += residual

        pooled = hard_swish(self._conv_bn(x, "features.12")).mean((1, 2))
        embedding = hard_swish(self._linear(pooled, "shared_proj.0"))
        logit = float(self._linear(embedding, "wearable_head")[0])
        logits = self._linear(embedding, "category_head")
        probs = np.exp(logits - logits.max())
        return float(np.exp(-np.logaddexp(0, -logit))), probs / probs.sum()
