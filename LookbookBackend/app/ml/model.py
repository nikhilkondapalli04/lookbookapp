from __future__ import annotations

from typing import Any

import numpy as np
import torch
import torch.nn as nn
from torchvision.models import MobileNet_V3_Small_Weights, mobilenet_v3_small

from app.ml.features import FEATURE_DIM, LITE_INPUT_SIZE

WEARABLE_CATEGORIES = ("TOPS", "BOTTOMS", "OUTERWEAR", "DRESSES", "SHOES")
IMAGENET_MEAN = (0.485, 0.456, 0.406)
IMAGENET_STD = (0.229, 0.224, 0.225)


class GarmentDualHeadNet(nn.Module):
    """
    Original dual-head garment classifier on top of torchvision MobileNetV3-Small.
    Head 1: binary `is_wearable` logit.
    Head 2: 5-class garment category logits (TOPS, BOTTOMS, OUTERWEAR, DRESSES, SHOES).
    """

    def __init__(self, num_categories: int = len(WEARABLE_CATEGORIES), pretrained: bool = False):
        super().__init__()
        weights = MobileNet_V3_Small_Weights.DEFAULT if pretrained else None
        backbone = mobilenet_v3_small(weights=weights)
        self.features = backbone.features
        self.avgpool = backbone.avgpool
        self.shared_proj = nn.Sequential(
            nn.Linear(576, 256),
            nn.Hardswish(),
            nn.Dropout(p=0.2),
        )
        self.wearable_head = nn.Linear(256, 1)
        self.category_head = nn.Linear(256, num_categories)

    def forward(self, x: torch.Tensor) -> tuple[torch.Tensor, torch.Tensor]:
        feat = self.features(x)
        pooled = self.avgpool(feat)
        flat = torch.flatten(pooled, 1)
        emb = self.shared_proj(flat)
        wearable_logit = self.wearable_head(emb).squeeze(-1)
        category_logits = self.category_head(emb)
        return wearable_logit, category_logits


class LiteWearableMLP(nn.Module):
    """
    Compact 2-layer ReLU MLP operating on the frozen 128-dim feature vector
    for on-device Android inference via garment_classifier_lite.json.
    """

    def __init__(self, input_dim: int = FEATURE_DIM, hidden_dim: int = 64):
        super().__init__()
        self.input_dim = input_dim
        self.hidden_dim = hidden_dim
        self.fc1 = nn.Linear(input_dim, hidden_dim)
        self.relu = nn.ReLU()
        self.dropout = nn.Dropout(p=0.15)
        self.fc2 = nn.Linear(hidden_dim, 1)

    def forward(self, x: torch.Tensor) -> torch.Tensor:
        h = self.relu(self.fc1(x))
        h = self.dropout(h)
        return self.fc2(h).squeeze(-1)

    def export_json_dict(
        self,
        mean: np.ndarray,
        std: np.ndarray,
        threshold: float,
    ) -> dict[str, Any]:
        with torch.no_grad():
            w1 = self.fc1.weight.detach().cpu().numpy().astype(float)
            b1 = self.fc1.bias.detach().cpu().numpy().astype(float)
            w2 = self.fc2.weight.detach().cpu().numpy().reshape(-1).astype(float)
            b2 = float(self.fc2.bias.detach().cpu().item())

        return {
            "version": 1,
            "input_size": LITE_INPUT_SIZE,
            "feature_dim": self.input_dim,
            "hidden_dim": self.hidden_dim,
            "mean": [round(float(v), 6) for v in mean],
            "std": [round(float(v), 6) for v in std],
            "w1": [[round(float(v), 6) for v in row] for row in w1],
            "b1": [round(float(v), 6) for v in b1],
            "w2": [round(float(v), 6) for v in w2],
            "b2": round(b2, 6),
            "threshold": round(float(threshold), 6),
        }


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
