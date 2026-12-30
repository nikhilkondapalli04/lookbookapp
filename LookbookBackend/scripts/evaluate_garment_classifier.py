from __future__ import annotations

import json
import sys
from pathlib import Path
from typing import Any

import numpy as np
import torch
from sklearn.metrics import accuracy_score, confusion_matrix, f1_score, precision_score, recall_score
from torch.utils.data import DataLoader
from torchvision import datasets

BACKEND_ROOT = Path(__file__).resolve().parents[1]
NATIVE_ROOT = BACKEND_ROOT.parent / "LookbookNative"
if str(BACKEND_ROOT) not in sys.path:
    sys.path.insert(0, str(BACKEND_ROOT))

from app.ml.features import extract_lite_features  # noqa: E402
from app.ml.model import WEARABLE_CATEGORIES, GarmentDualHeadNet, predict_lite_from_json  # noqa: E402
from scripts.train_garment_classifier import (  # noqa: E402
    DATA_DIR,
    MANIFEST_PATH,
    META_OUT_PATH,
    MODEL_OUT_PATH,
    LITE_OUT_PATH,
    SEED,
    GarmentDataset,
)

REPORT_OUT_PATH = BACKEND_ROOT / "reports" / "garment_eval_metrics.json"


def _compute_binary_report(
    y_true: np.ndarray,
    probs: np.ndarray,
    threshold: float,
    categories: list[str],
) -> dict[str, Any]:
    preds = (probs >= threshold).astype(np.int32)
    cm = confusion_matrix(y_true, preds, labels=[0, 1])
    tn, fp, fn, tp = int(cm[0, 0]), int(cm[0, 1]), int(cm[1, 0]), int(cm[1, 1])
    non_clothing_fpr = fp / max(1, fp + tn)

    dress_mask = np.array([c == "DRESSES" for c in categories], dtype=bool)
    dress_recall = (
        float(np.mean(preds[dress_mask] == 1))
        if np.any(dress_mask)
        else 0.0
    )

    return {
        "threshold": round(float(threshold), 6),
        "samples": int(len(y_true)),
        "positives": int(np.sum(y_true == 1)),
        "negatives": int(np.sum(y_true == 0)),
        "accuracy": round(float(accuracy_score(y_true, preds)), 4),
        "precision": round(float(precision_score(y_true, preds, zero_division=0)), 4),
        "recall": round(float(recall_score(y_true, preds, zero_division=0)), 4),
        "f1": round(float(f1_score(y_true, preds, zero_division=0)), 4),
        "non_clothing_fpr": round(float(non_clothing_fpr), 4),
        "dress_recall": round(float(dress_recall), 4),
        "confusion_matrix": [[tn, fp], [fn, tp]],
    }


def main() -> None:
    if not MANIFEST_PATH.is_file():
        raise FileNotFoundError(f"Split manifest not found: {MANIFEST_PATH}. Run train_garment_classifier.py first.")
    if not MODEL_OUT_PATH.is_file() or not META_OUT_PATH.is_file():
        raise FileNotFoundError("Trained PyTorch checkpoint or meta file missing.")
    if not LITE_OUT_PATH.is_file():
        raise FileNotFoundError(f"Lite JSON weights missing: {LITE_OUT_PATH}")

    manifest = json.loads(MANIFEST_PATH.read_text(encoding="utf-8"))
    test_records = [r for r in manifest["records"] if r["split"] == "test"]
    if not test_records:
        raise RuntimeError("No held-out test records found in manifest.")

    fmnist_ds = datasets.FashionMNIST(root=str(DATA_DIR / "fashion_mnist"), train=True, download=False)
    cifar10_ds = datasets.CIFAR10(root=str(DATA_DIR / "cifar10"), train=True, download=False)
    cifar100_ds = datasets.CIFAR100(root=str(DATA_DIR / "cifar100"), train=True, download=False)

    test_ds = GarmentDataset(test_records, fmnist_ds, cifar10_ds, cifar100_ds, is_train=False, seed=SEED)
    test_loader = DataLoader(test_ds, batch_size=64, shuffle=False, num_workers=0)

    meta = json.loads(META_OUT_PATH.read_text(encoding="utf-8"))
    threshold = float(meta["threshold"])
    categories = [r["category"] for r in test_records]

    model = GarmentDualHeadNet(num_categories=len(WEARABLE_CATEGORIES), pretrained=False)
    state = torch.load(MODEL_OUT_PATH, map_location="cpu", weights_only=True)
    model.load_state_dict(state)
    model.eval()

    probs_list: list[np.ndarray] = []
    y_true_list: list[np.ndarray] = []
    cat_preds_list: list[np.ndarray] = []
    cat_true_list: list[np.ndarray] = []

    with torch.no_grad():
        for x, y_wear, y_cat in test_loader:
            w_logit, c_logits = model(x)
            probs_list.append(torch.sigmoid(w_logit).numpy())
            y_true_list.append(y_wear.numpy())
            cat_preds_list.append(torch.argmax(c_logits, dim=-1).numpy())
            cat_true_list.append(y_cat.numpy())

    y_true = np.concatenate(y_true_list).astype(np.int32)
    backend_probs = np.concatenate(probs_list)
    cat_preds = np.concatenate(cat_preds_list)
    cat_true = np.concatenate(cat_true_list)

    backend_report = _compute_binary_report(y_true, backend_probs, threshold, categories)
    pos_mask = cat_true >= 0
    backend_report["category_accuracy_on_positives"] = round(
        float(accuracy_score(cat_true[pos_mask], cat_preds[pos_mask])),
        4,
    )

    # Evaluate Android lite MLP on the exact same held-out test split
    lite_payload = json.loads(LITE_OUT_PATH.read_text(encoding="utf-8"))
    lite_threshold = float(lite_payload["threshold"])
    lite_probs = np.zeros((len(test_ds),), dtype=np.float64)
    for i in range(len(test_ds)):
        pil_img = test_ds.load_pil_image(i, apply_domain_aug=True)
        feat = extract_lite_features(pil_img)
        lite_probs[i] = predict_lite_from_json(feat, lite_payload)

    lite_report = _compute_binary_report(y_true, lite_probs, lite_threshold, categories)

    report = {
        "seed": manifest.get("seed", SEED),
        "split": "test",
        "dataset_counts": manifest.get("counts", {}),
        # Top-level summary mirrors backend metrics for convenience
        "accuracy": backend_report["accuracy"],
        "precision": backend_report["precision"],
        "recall": backend_report["recall"],
        "f1": backend_report["f1"],
        "non_clothing_fpr": backend_report["non_clothing_fpr"],
        "dress_recall": backend_report["dress_recall"],
        "confusion_matrix": backend_report["confusion_matrix"],
        "backend": backend_report,
        "lite": lite_report,
        "acceptance_checks": {
            "backend_accuracy_ge_0_90": backend_report["accuracy"] >= 0.90,
            "backend_precision_ge_0_90": backend_report["precision"] >= 0.90,
            "backend_recall_ge_0_88": backend_report["recall"] >= 0.88,
            "backend_non_clothing_fpr_le_0_05": backend_report["non_clothing_fpr"] <= 0.05,
            "lite_accuracy_ge_0_82": lite_report["accuracy"] >= 0.82,
            "lite_non_clothing_fpr_le_0_12": lite_report["non_clothing_fpr"] <= 0.12,
        },
    }

    REPORT_OUT_PATH.parent.mkdir(parents=True, exist_ok=True)
    REPORT_OUT_PATH.write_text(json.dumps(report, indent=2), encoding="utf-8")
    print(json.dumps(report, indent=2))

    failed = [k for k, ok in report["acceptance_checks"].items() if not ok]
    if failed:
        raise SystemExit(f"Acceptance checks failed: {failed}")


if __name__ == "__main__":
    main()
