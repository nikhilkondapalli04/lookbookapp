from typing import Any

import numpy as np


def predict_lite_from_json(features: np.ndarray, lite_payload: dict[str, Any]) -> float:
    """
    Pure numpy reference forward pass matching the frozen Kotlin inference math:
      z[i] = (x[i] - mean[i]) / max(std[i], 1e-6)
      h[j] = max(0, b1[j] + sum_i(w1[j][i] * z[i]))
      prob = sigmoid(b2 + sum_j(w2[j] * h[j]))
    """
    mean = np.asarray(lite_payload["mean"], dtype=np.float64)
    std = np.maximum(np.asarray(lite_payload["std"], dtype=np.float64), 1e-6)
    w1 = np.asarray(lite_payload["w1"], dtype=np.float64)
    b1 = np.asarray(lite_payload["b1"], dtype=np.float64)
    w2 = np.asarray(lite_payload["w2"], dtype=np.float64)
    b2 = float(lite_payload["b2"])

    z = (features.astype(np.float64) - mean) / std
    h = np.maximum(0.0, b1 + w1 @ z)
    logit = b2 + float(np.dot(w2, h))
    # Numerically stable sigmoid
    if logit >= 0:
        return float(1.0 / (1.0 + np.exp(-logit)))
    exp_l = float(np.exp(logit))
    return float(exp_l / (1.0 + exp_l))
