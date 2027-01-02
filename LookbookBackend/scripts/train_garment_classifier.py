from __future__ import annotations

import json
import os
import random
import sys
import time
from concurrent.futures import ThreadPoolExecutor, as_completed
from pathlib import Path
from typing import Any
from urllib.parse import quote

import httpx
import numpy as np
import torch
import torch.nn as nn
from PIL import Image, ImageDraw
from sklearn.metrics import accuracy_score, f1_score, precision_score, recall_score
from sklearn.model_selection import train_test_split
from torch.utils.data import DataLoader, Dataset
from torchvision import datasets, transforms

BACKEND_ROOT = Path(__file__).resolve().parents[1]
NATIVE_ROOT = BACKEND_ROOT.parent / "LookbookNative"
if str(BACKEND_ROOT) not in sys.path:
    sys.path.insert(0, str(BACKEND_ROOT))

from app.ml.features import FEATURE_DIM, extract_lite_features  # noqa: E402
from app.ml.model import (  # noqa: E402
    IMAGENET_MEAN,
    IMAGENET_STD,
    WEARABLE_CATEGORIES,
    GarmentDualHeadNet,
    LiteWearableMLP,
)

SEED = 42
INPUT_SIZE = 128
DATA_DIR = BACKEND_ROOT / "data" / "datasets"
HF_CACHE_DIR = DATA_DIR / "hf_fashion"
SYNTH_NEG_DIR = DATA_DIR / "synth_negatives"
MANIFEST_PATH = DATA_DIR / "split_manifest.json"
ARTIFACTS_DIR = BACKEND_ROOT / "app" / "ml" / "artifacts"
MODEL_OUT_PATH = ARTIFACTS_DIR / "garment_classifier.pt"
META_OUT_PATH = ARTIFACTS_DIR / "garment_classifier_meta.json"
LITE_OUT_PATH = NATIVE_ROOT / "app" / "src" / "main" / "assets" / "garment_classifier_lite.json"

CATEGORY_TO_IDX = {cat: idx for idx, cat in enumerate(WEARABLE_CATEGORIES)}

# FashionMNIST class mapping (strictly excluding 8: Bag)
FASHION_MNIST_MAP: dict[int, str] = {
    0: "TOPS",       # T-shirt/top
    1: "BOTTOMS",    # Trouser
    2: "OUTERWEAR",  # Pullover
    3: "DRESSES",    # Dress
    4: "OUTERWEAR",  # Coat
    5: "SHOES",      # Sandal
    6: "TOPS",       # Shirt
    7: "SHOES",      # Sneaker
    9: "SHOES",      # Ankle boot
}

# HuggingFace ashraq/fashion-product-images-small balanced articleType queries
HF_CATEGORY_SPECS: list[tuple[str, list[tuple[str, int]]]] = [
    ("DRESSES", [("Dresses", 464), ("Kurtas", 300), ("Tunics", 180), ("Jumpsuit", 40)]),
    ("TOPS", [("Tops", 350), ("Shirts", 350), ("Tshirts", 350)]),
    ("BOTTOMS", [("Jeans", 250), ("Trousers", 250), ("Shorts", 200), ("Skirts", 150), ("Track Pants", 100)]),
    ("OUTERWEAR", [("Jackets", 260), ("Blazers", 180), ("Sweaters", 260), ("Sweatshirts", 250)]),
    ("SHOES", [("Casual Shoes", 250), ("Sports Shoes", 250), ("Formal Shoes", 180), ("Heels", 180), ("Sandals", 140)]),
]

# CIFAR-100 classes to exclude (people could wear visible clothes)
CIFAR100_EXCLUDED_LABELS = {"baby", "boy", "girl", "man", "woman"}


def set_deterministic(seed: int = SEED) -> None:
    random.seed(seed)
    np.random.seed(seed)
    torch.manual_seed(seed)


def _fetch_hf_rows(article_type: str, target_count: int) -> list[dict[str, Any]]:
    rows: list[dict[str, Any]] = []
    offset = 0
    where_clause = quote(f"\"articleType\"='{article_type}'", safe="")
    with httpx.Client(timeout=30.0) as client:
        while len(rows) < target_count:
            length = min(100, target_count - len(rows))
            url = (
                "https://datasets-server.huggingface.co/filter"
                f"?dataset=ashraq%2Ffashion-product-images-small&config=default&split=train"
                f"&where={where_clause}&offset={offset}&length={length}"
            )
            resp = client.get(url)
            if resp.status_code != 200:
                print(f"[warn] HF filter status {resp.status_code} for {article_type} at offset {offset}")
                break
            payload = resp.json()
            batch = payload.get("rows") or []
            if not batch:
                break
            rows.extend(batch)
            offset += len(batch)
            if len(batch) < length:
                break
    return rows[:target_count]


def _download_one_hf_image(item: dict[str, Any]) -> dict[str, Any] | None:
    out_path = Path(item["path"])
    if out_path.is_file() and out_path.stat().st_size > 200:
        return item
    out_path.parent.mkdir(parents=True, exist_ok=True)
    url = item["url"]
    for attempt in range(3):
        try:
            with httpx.Client(timeout=20.0, follow_redirects=True) as client:
                r = client.get(url)
                if r.status_code == 200 and len(r.content) > 200:
                    out_path.write_bytes(r.content)
                    # Verify decodable RGB image
                    with Image.open(out_path) as im:
                        im.verify()
                    return item
        except Exception:
            time.sleep(0.3 * (attempt + 1))
    return None


def prepare_hf_fashion_rgb() -> list[dict[str, Any]]:
    meta_cache = HF_CACHE_DIR / "hf_index.json"
    if meta_cache.is_file():
        cached = json.loads(meta_cache.read_text(encoding="utf-8"))
        valid = [r for r in cached if (BACKEND_ROOT / r["rel_path"]).is_file()]
        if len(valid) >= 4000:
            print(f"[data] Using {len(valid)} cached HF RGB fashion images.")
            return valid

    HF_CACHE_DIR.mkdir(parents=True, exist_ok=True)
    pending: list[dict[str, Any]] = []
    seen_ids: set[int] = set()

    for category, specs in HF_CATEGORY_SPECS:
        for article_type, count in specs:
            rows = _fetch_hf_rows(article_type, count)
            print(f"[hf] Fetched {len(rows)} metadata rows for {category}/{article_type}")
            for row_wrap in rows:
                row = row_wrap.get("row") or {}
                item_id = int(row.get("id", -1))
                img_obj = row.get("image") or {}
                src = img_obj.get("src")
                if item_id < 0 or not src or item_id in seen_ids:
                    continue
                seen_ids.add(item_id)
                rel_path = Path("data/datasets/hf_fashion") / category / f"{item_id}.jpg"
                pending.append(
                    {
                        "id": f"hf_{item_id}",
                        "source": "hf_fashion",
                        "is_wearable": 1,
                        "category": category,
                        "article_type": article_type,
                        "rel_path": rel_path.as_posix(),
                        "path": str(BACKEND_ROOT / rel_path),
                        "url": src,
                    }
                )

    print(f"[hf] Downloading {len(pending)} RGB garment/dress images...")
    completed: list[dict[str, Any]] = []
    with ThreadPoolExecutor(max_workers=16) as pool:
        futures = [pool.submit(_download_one_hf_image, item) for item in pending]
        for fut in as_completed(futures):
            res = fut.result()
            if res is not None:
                completed.append(
                    {
                        "id": res["id"],
                        "source": res["source"],
                        "is_wearable": 1,
                        "category": res["category"],
                        "rel_path": res["rel_path"],
                    }
                )

    completed.sort(key=lambda x: x["id"])
    meta_cache.write_text(json.dumps(completed, indent=2), encoding="utf-8")
    print(f"[hf] Successfully downloaded & verified {len(completed)} HF RGB positives.")
    return completed


def prepare_synthetic_wall_and_blank_negatives(count: int = 400) -> list[dict[str, Any]]:
    """
    Generate flat-wall, gradient, wood/tile-like noise & blank frame negatives so empty/wall shots
    are explicitly suppressed in addition to CIFAR-10 and CIFAR-100 objects.
    """
    SYNTH_NEG_DIR.mkdir(parents=True, exist_ok=True)
    rng = np.random.default_rng(SEED)
    records: list[dict[str, Any]] = []
    for idx in range(count):
        rel = Path("data/datasets/synth_negatives") / f"bg_{idx:04d}.jpg"
        full = BACKEND_ROOT / rel
        if not full.is_file():
            mode = idx % 4
            if mode == 0:
                # Solid / slight sensor noise wall
                base = rng.integers(10, 245, size=(1, 1, 3), dtype=np.int16)
                noise = rng.normal(0, 4.0, size=(64, 64, 3))
                arr = np.clip(base + noise, 0, 255).astype(np.uint8)
                im = Image.fromarray(arr, mode="RGB")
            elif mode == 1:
                # Smooth linear gradient (desk/floor/ceiling lighting)
                c1 = rng.integers(20, 235, size=(3,)).astype(np.float32)
                c2 = rng.integers(20, 235, size=(3,)).astype(np.float32)
                t = np.linspace(0.0, 1.0, 64, dtype=np.float32)
                grid = t[:, None] if idx % 2 == 0 else t[None, :]
                arr = np.clip((1.0 - grid[..., None]) * c1 + grid[..., None] * c2, 0, 255).astype(np.uint8)
                arr = np.broadcast_to(arr, (64, 64, 3)).copy()
                im = Image.fromarray(arr, mode="RGB")
            elif mode == 2:
                # Geometric lines / grid (window blinds, tiles, keyboard-like bars)
                bg = tuple(int(v) for v in rng.integers(30, 220, size=3))
                fg = tuple(int(v) for v in rng.integers(30, 220, size=3))
                im = Image.new("RGB", (64, 64), bg)
                draw = ImageDraw.Draw(im)
                step = int(rng.integers(6, 16))
                for p in range(0, 64, step):
                    draw.line([(p, 0), (p, 64)], fill=fg, width=2)
                    if idx % 3 == 0:
                        draw.line([(0, p), (64, p)], fill=fg, width=2)
            else:
                # Random textured noise / blurred surface
                arr = rng.integers(0, 256, size=(32, 32, 3), dtype=np.uint8)
                im = Image.fromarray(arr, mode="RGB").resize((64, 64), Image.Resampling.BILINEAR)
            im.save(full, format="JPEG", quality=90)
        records.append(
            {
                "id": f"synth_neg_{idx:04d}",
                "source": "synth_neg",
                "is_wearable": 0,
                "category": "NONE",
                "rel_path": rel.as_posix(),
            }
        )
    return records


def build_datasets_and_manifest() -> tuple[
    list[dict[str, Any]],
    Any,
    Any,
    Any,
]:
    """
    Download FashionMNIST, CIFAR10, CIFAR100, HF fashion RGB, and build deterministic 70/15/15 split.
    """
    DATA_DIR.mkdir(parents=True, exist_ok=True)
    set_deterministic(SEED)

    fmnist_train = datasets.FashionMNIST(root=str(DATA_DIR / "fashion_mnist"), train=True, download=True)
    cifar10_train = datasets.CIFAR10(root=str(DATA_DIR / "cifar10"), train=True, download=True)
    cifar100_train = datasets.CIFAR100(root=str(DATA_DIR / "cifar100"), train=True, download=True)

    hf_records = prepare_hf_fashion_rgb()
    synth_neg_records = prepare_synthetic_wall_and_blank_negatives(400)

    # Balanced FashionMNIST subset (excluding 8: Bag), 1000 per category = 5000 positives
    rng = random.Random(SEED)
    fmnist_by_cat: dict[str, list[int]] = {c: [] for c in WEARABLE_CATEGORIES}
    for idx in range(len(fmnist_train)):
        label = int(fmnist_train.targets[idx].item())
        if label == 8 or label not in FASHION_MNIST_MAP:
            continue
        fmnist_by_cat[FASHION_MNIST_MAP[label]].append(idx)

    fmnist_records: list[dict[str, Any]] = []
    for cat in WEARABLE_CATEGORIES:
        pool = fmnist_by_cat[cat]
        rng.shuffle(pool)
        for idx in pool[:1000]:
            fmnist_records.append(
                {
                    "id": f"fmnist_{idx}",
                    "source": "fashion_mnist",
                    "index": idx,
                    "is_wearable": 1,
                    "category": cat,
                }
            )

    # Balanced CIFAR10 negatives: 500 per class = 5000 negatives
    cifar10_by_cls: dict[int, list[int]] = {c: [] for c in range(10)}
    for idx, label in enumerate(cifar10_train.targets):
        cifar10_by_cls[int(label)].append(idx)

    cifar10_records: list[dict[str, Any]] = []
    for cls_id in range(10):
        pool = cifar10_by_cls[cls_id]
        rng.shuffle(pool)
        for idx in pool[:500]:
            cifar10_records.append(
                {
                    "id": f"cifar10_{idx}",
                    "source": "cifar10",
                    "index": idx,
                    "is_wearable": 0,
                    "category": "NONE",
                }
            )

    # CIFAR100 non-people negatives: 4000 images across non-people classes
    cifar100_classes = cifar100_train.classes
    excluded_ids = {i for i, name in enumerate(cifar100_classes) if name in CIFAR100_EXCLUDED_LABELS}
    c100_pool = [i for i, lbl in enumerate(cifar100_train.targets) if int(lbl) not in excluded_ids]
    rng.shuffle(c100_pool)
    cifar100_records = [
        {
            "id": f"cifar100_{idx}",
            "source": "cifar100",
            "index": idx,
            "is_wearable": 0,
            "category": "NONE",
        }
        for idx in c100_pool[:4000]
    ]

    all_records = hf_records + fmnist_records + cifar10_records + cifar100_records + synth_neg_records
    strat_keys = [f"{r['source']}_{r['category']}" for r in all_records]

    train_idx, temp_idx = train_test_split(
        np.arange(len(all_records)),
        test_size=0.30,
        random_state=SEED,
        stratify=strat_keys,
    )
    temp_keys = [strat_keys[i] for i in temp_idx]
    val_rel, test_rel = train_test_split(
        np.arange(len(temp_idx)),
        test_size=0.50,
        random_state=SEED,
        stratify=temp_keys,
    )
    val_idx = temp_idx[val_rel]
    test_idx = temp_idx[test_rel]

    for i in train_idx:
        all_records[int(i)]["split"] = "train"
    for i in val_idx:
        all_records[int(i)]["split"] = "val"
    for i in test_idx:
        all_records[int(i)]["split"] = "test"

    manifest = {
        "seed": SEED,
        "counts": {
            "total": len(all_records),
            "train": len(train_idx),
            "val": len(val_idx),
            "test": len(test_idx),
            "hf_fashion": len(hf_records),
            "fashion_mnist": len(fmnist_records),
            "cifar10": len(cifar10_records),
            "cifar100": len(cifar100_records),
            "synth_neg": len(synth_neg_records),
        },
        "records": all_records,
    }
    MANIFEST_PATH.write_text(json.dumps(manifest, indent=2), encoding="utf-8")
    print(f"[manifest] Saved split manifest: {manifest['counts']}")
    return all_records, fmnist_train, cifar10_train, cifar100_train


class GarmentDataset(Dataset):
    def __init__(
        self,
        records: list[dict[str, Any]],
        fmnist_ds: Any,
        cifar10_ds: Any,
        cifar100_ds: Any,
        is_train: bool,
        seed: int = SEED,
        image_cache: dict[str, Image.Image] | None = None,
    ):
        self.records = records
        self.fmnist_ds = fmnist_ds
        self.cifar10_ds = cifar10_ds
        self.cifar100_ds = cifar100_ds
        self.is_train = is_train
        self.rng = random.Random(seed + (0 if is_train else 999))
        self.np_rng = np.random.default_rng(seed + (0 if is_train else 999))
        self.image_cache = image_cache if image_cache is not None else {}

        self.train_tf = transforms.Compose(
            [
                transforms.RandomResizedCrop(INPUT_SIZE, scale=(0.68, 1.0), ratio=(0.8, 1.25)),
                transforms.RandomHorizontalFlip(p=0.5),
                transforms.RandomRotation(degrees=14),
                transforms.ColorJitter(brightness=0.25, contrast=0.25, saturation=0.25, hue=0.05),
                transforms.ToTensor(),
                transforms.Normalize(mean=IMAGENET_MEAN, std=IMAGENET_STD),
            ]
        )
        self.eval_tf = transforms.Compose(
            [
                transforms.Resize((INPUT_SIZE, INPUT_SIZE)),
                transforms.ToTensor(),
                transforms.Normalize(mean=IMAGENET_MEAN, std=IMAGENET_STD),
            ]
        )

    def __len__(self) -> int:
        return len(self.records)

    def _random_natural_bg(self, size: int = INPUT_SIZE) -> Image.Image:
        if self.rng.random() < 0.7:
            c_idx = self.rng.randrange(len(self.cifar10_ds))
            bg_img, _ = self.cifar10_ds[c_idx]
            return bg_img.convert("RGB").resize((size, size), Image.Resampling.BILINEAR)
        # Soft indoor/room tone gradient
        c1 = self.np_rng.integers(35, 220, size=3).astype(np.float32)
        c2 = self.np_rng.integers(35, 220, size=3).astype(np.float32)
        t = np.linspace(0.0, 1.0, size, dtype=np.float32)[:, None, None]
        arr = np.clip((1.0 - t) * c1 + t * c2, 0, 255).astype(np.uint8)
        arr = np.broadcast_to(arr, (size, size, 3)).copy()
        return Image.fromarray(arr, mode="RGB")

    def _composite_studio_garment(self, fg: Image.Image, deterministic_seed: int | None = None) -> Image.Image:
        """
        Domain-gap mitigation: extract foreground garment from uniform studio background
        and place onto varied natural/CIFAR backgrounds at random scale.
        """
        fg_rgb = fg.convert("RGB").resize((INPUT_SIZE, INPUT_SIZE), Image.Resampling.BILINEAR)
        arr = np.asarray(fg_rgb, dtype=np.float32)
        # Estimate border background color from 4 corners
        corners = np.concatenate(
            [arr[:6, :6].reshape(-1, 3), arr[:6, -6:].reshape(-1, 3), arr[-6:, :6].reshape(-1, 3), arr[-6:, -6:].reshape(-1, 3)],
            axis=0,
        )
        bg_col = np.median(corners, axis=0)
        dist = np.linalg.norm(arr - bg_col[None, None, :], axis=-1)
        mask = np.clip((dist - 16.0) / 22.0, 0.0, 1.0)[..., None]

        if deterministic_seed is not None:
            loc_rng = random.Random(deterministic_seed)
            c_idx = loc_rng.randrange(len(self.cifar10_ds))
            bg_img, _ = self.cifar10_ds[c_idx]
            bg_arr = np.asarray(bg_img.convert("RGB").resize((INPUT_SIZE, INPUT_SIZE), Image.Resampling.BILINEAR), dtype=np.float32)
        else:
            bg_arr = np.asarray(self._random_natural_bg(INPUT_SIZE), dtype=np.float32)

        blended = np.clip(arr * mask + bg_arr * (1.0 - mask), 0, 255).astype(np.uint8)
        return Image.fromarray(blended, mode="RGB")

    def _render_fmnist_rgb(self, raw_gray: Image.Image, deterministic_seed: int | None = None) -> Image.Image:
        g = np.asarray(raw_gray.resize((INPUT_SIZE, INPUT_SIZE), Image.Resampling.BILINEAR), dtype=np.float32) / 255.0
        if deterministic_seed is not None:
            loc_rng = np.random.default_rng(deterministic_seed)
            tint = loc_rng.uniform(0.25, 0.98, size=(1, 1, 3)).astype(np.float32)
            bg_c = loc_rng.integers(0, len(self.cifar10_ds))
            bg_img, _ = self.cifar10_ds[int(bg_c)]
            bg_arr = np.asarray(bg_img.convert("RGB").resize((INPUT_SIZE, INPUT_SIZE), Image.Resampling.BILINEAR), dtype=np.float32)
        else:
            tint = self.np_rng.uniform(0.25, 0.98, size=(1, 1, 3)).astype(np.float32)
            bg_arr = np.asarray(self._random_natural_bg(INPUT_SIZE), dtype=np.float32)
            if self.rng.random() < 0.3:
                # Clean light studio background 30% of the time
                light = float(self.rng.randint(215, 250))
                bg_arr = np.full((INPUT_SIZE, INPUT_SIZE, 3), light, dtype=np.float32)

        fg_rgb = np.clip(g[..., None] * tint * 255.0, 0, 255)
        alpha = np.clip((g - 0.08) / 0.15, 0.0, 1.0)[..., None]
        out = np.clip(fg_rgb * alpha + bg_arr * (1.0 - alpha), 0, 255).astype(np.uint8)
        return Image.fromarray(out, mode="RGB")

    def load_pil_image(self, idx: int, apply_domain_aug: bool = True) -> Image.Image:
        rec = self.records[idx]
        src = rec["source"]
        if src in {"hf_fashion", "synth_neg"}:
            rel_path = rec["rel_path"]
            pil_img = self.image_cache.get(rel_path)
            if pil_img is None:
                with Image.open(BACKEND_ROOT / rel_path) as im:
                    pil_img = im.convert("RGB")
                self.image_cache[rel_path] = pil_img
            if src == "hf_fashion" and apply_domain_aug:
                if self.is_train and self.rng.random() < 0.65:
                    pil_img = self._composite_studio_garment(pil_img)
                elif not self.is_train and (idx % 3 == 0):
                    pil_img = self._composite_studio_garment(pil_img, deterministic_seed=SEED + idx)
            return pil_img
        if src == "fashion_mnist":
            raw_img, _ = self.fmnist_ds[rec["index"]]
            det_seed = None if self.is_train else (SEED + 10000 + idx)
            return self._render_fmnist_rgb(raw_img, deterministic_seed=det_seed)
        if src == "cifar10":
            img, _ = self.cifar10_ds[rec["index"]]
            return img.convert("RGB")
        if src == "cifar100":
            img, _ = self.cifar100_ds[rec["index"]]
            return img.convert("RGB")
        raise ValueError(f"Unknown source: {src}")

    def __getitem__(self, idx: int) -> tuple[torch.Tensor, float, int]:
        rec = self.records[idx]
        pil_img = self.load_pil_image(idx, apply_domain_aug=True)
        tensor = self.train_tf(pil_img) if self.is_train else self.eval_tf(pil_img)
        is_wearable = float(rec["is_wearable"])
        cat_idx = CATEGORY_TO_IDX[rec["category"]] if rec["is_wearable"] == 1 else -1
        return tensor, is_wearable, cat_idx


def evaluate_predictions(y_true: np.ndarray, probs: np.ndarray, threshold: float) -> dict[str, float]:
    preds = (probs >= threshold).astype(np.int32)
    tn = int(np.sum((y_true == 0) & (preds == 0)))
    fp = int(np.sum((y_true == 0) & (preds == 1)))
    fn = int(np.sum((y_true == 1) & (preds == 0)))
    tp = int(np.sum((y_true == 1) & (preds == 1)))
    fpr = fp / max(1, fp + tn)
    return {
        "threshold": threshold,
        "accuracy": float(accuracy_score(y_true, preds)),
        "precision": float(precision_score(y_true, preds, zero_division=0)),
        "recall": float(recall_score(y_true, preds, zero_division=0)),
        "f1": float(f1_score(y_true, preds, zero_division=0)),
        "non_clothing_fpr": float(fpr),
        "tn": tn,
        "fp": fp,
        "fn": fn,
        "tp": tp,
    }


def calibrate_threshold(
    y_true: np.ndarray,
    probs: np.ndarray,
    min_threshold: float,
    max_fpr: float,
) -> float:
    best_t = min_threshold
    best_f1 = -1.0
    candidates = np.linspace(min_threshold, 0.94, 30)
    for t in candidates:
        metrics = evaluate_predictions(y_true, probs, float(t))
        if metrics["non_clothing_fpr"] <= max_fpr and metrics["f1"] > best_f1:
            best_f1 = metrics["f1"]
            best_t = float(t)
    if best_f1 < 0.0:
        # Pick threshold with lowest FPR above min_threshold
        best_fpr = 1.0
        for t in candidates:
            metrics = evaluate_predictions(y_true, probs, float(t))
            if metrics["non_clothing_fpr"] < best_fpr:
                best_fpr = metrics["non_clothing_fpr"]
                best_t = float(t)
    return round(best_t, 4)


def train_backend_model(
    train_ds: GarmentDataset,
    val_ds: GarmentDataset,
    epochs: int = 8,
    batch_size: int = 64,
) -> tuple[GarmentDualHeadNet, float, np.ndarray]:
    device = torch.device("cpu")
    train_loader = DataLoader(train_ds, batch_size=batch_size, shuffle=True, num_workers=0)
    val_loader = DataLoader(val_ds, batch_size=batch_size, shuffle=False, num_workers=0)

    try:
        model = GarmentDualHeadNet(num_categories=len(WEARABLE_CATEGORIES), pretrained=True).to(device)
        print("[train] Initialized MobileNetV3-Small with ImageNet pretrained weights.")
    except Exception as exc:
        print(f"[warn] Could not load pretrained weights ({exc}); training from scratch.")
        model = GarmentDualHeadNet(num_categories=len(WEARABLE_CATEGORIES), pretrained=False).to(device)

    optimizer = torch.optim.AdamW(model.parameters(), lr=6e-4, weight_decay=1e-4)
    scheduler = torch.optim.lr_scheduler.CosineAnnealingLR(optimizer, T_max=epochs)
    bce = nn.BCEWithLogitsLoss()
    ce = nn.CrossEntropyLoss()

    best_score = -1.0
    best_state: dict[str, torch.Tensor] | None = None

    for epoch in range(1, epochs + 1):
        t0 = time.time()
        model.train()
        running_loss = 0.0
        n_batches = 0
        for x, y_wear, y_cat in train_loader:
            x = x.to(device)
            y_wear = y_wear.to(device)
            y_cat = y_cat.to(device)

            optimizer.zero_grad()
            w_logit, c_logits = model(x)
            loss_w = bce(w_logit, y_wear)

            pos_mask = y_cat >= 0
            if torch.any(pos_mask):
                loss_c = ce(c_logits[pos_mask], y_cat[pos_mask])
                loss = loss_w + 0.6 * loss_c
            else:
                loss = loss_w

            loss.backward()
            optimizer.step()
            running_loss += float(loss.item())
            n_batches += 1

        scheduler.step()

        # Validation pass
        model.eval()
        val_probs_list: list[np.ndarray] = []
        val_true_list: list[np.ndarray] = []
        with torch.no_grad():
            for x, y_wear, _ in val_loader:
                w_logit, _ = model(x.to(device))
                val_probs_list.append(torch.sigmoid(w_logit).cpu().numpy())
                val_true_list.append(y_wear.numpy())

        val_probs = np.concatenate(val_probs_list)
        val_true = np.concatenate(val_true_list).astype(np.int32)
        m65 = evaluate_predictions(val_true, val_probs, 0.65)
        score = m65["f1"] - max(0.0, m65["non_clothing_fpr"] - 0.03) * 2.0
        dt = time.time() - t0
        print(
            f"[epoch {epoch}/{epochs}] loss={running_loss / max(1, n_batches):.4f} "
            f"val_acc@0.65={m65['accuracy']:.4f} val_f1={m65['f1']:.4f} "
            f"val_fpr={m65['non_clothing_fpr']:.4f} ({dt:.1f}s)"
        )
        if score > best_score:
            best_score = score
            best_state = {k: v.detach().cpu().clone() for k, v in model.state_dict().items()}

    assert best_state is not None
    model.load_state_dict(best_state)
    model.eval()

    # Final validation calibration
    val_probs_list = []
    val_true_list = []
    with torch.no_grad():
        for x, y_wear, _ in val_loader:
            w_logit, _ = model(x.to(device))
            val_probs_list.append(torch.sigmoid(w_logit).cpu().numpy())
            val_true_list.append(y_wear.numpy())

    val_probs = np.concatenate(val_probs_list)
    val_true = np.concatenate(val_true_list).astype(np.int32)
    threshold = calibrate_threshold(val_true, val_probs, min_threshold=0.65, max_fpr=0.03)
    val_metrics = evaluate_predictions(val_true, val_probs, threshold)
    print(f"[val-calibrated] threshold={threshold:.4f} metrics={val_metrics}")

    # Also compute teacher probabilities on train split for Lite MLP distillation
    teacher_loader = DataLoader(
        GarmentDataset(
            train_ds.records,
            train_ds.fmnist_ds,
            train_ds.cifar10_ds,
            train_ds.cifar100_ds,
            is_train=False,
            seed=SEED,
            image_cache=train_ds.image_cache,
        ),
        batch_size=batch_size,
        shuffle=False,
        num_workers=0,
    )
    teacher_probs_list: list[np.ndarray] = []
    with torch.no_grad():
        for x, _, _ in teacher_loader:
            w_logit, _ = model(x.to(device))
            teacher_probs_list.append(torch.sigmoid(w_logit).cpu().numpy())
    teacher_train_probs = np.concatenate(teacher_probs_list)

    return model, threshold, teacher_train_probs


def extract_features_for_split(ds: GarmentDataset) -> tuple[np.ndarray, np.ndarray]:
    feats = np.zeros((len(ds), FEATURE_DIM), dtype=np.float32)
    labels = np.zeros((len(ds),), dtype=np.float32)
    for i in range(len(ds)):
        pil_img = ds.load_pil_image(i, apply_domain_aug=True)
        feats[i] = extract_lite_features(pil_img)
        labels[i] = float(ds.records[i]["is_wearable"])
    return feats, labels


def train_and_export_lite_mlp(
    train_records: list[dict[str, Any]],
    val_records: list[dict[str, Any]],
    fmnist_ds: Any,
    cifar10_ds: Any,
    cifar100_ds: Any,
    teacher_train_probs: np.ndarray,
    image_cache: dict[str, Image.Image] | None = None,
) -> dict[str, Any]:
    print("[lite] Extracting 128-dim features for train and val splits...")
    train_eval_ds = GarmentDataset(train_records, fmnist_ds, cifar10_ds, cifar100_ds, is_train=False, seed=SEED, image_cache=image_cache)
    val_eval_ds = GarmentDataset(val_records, fmnist_ds, cifar10_ds, cifar100_ds, is_train=False, seed=SEED, image_cache=image_cache)

    x_train, y_train = extract_features_for_split(train_eval_ds)
    x_val, y_val = extract_features_for_split(val_eval_ds)

    mean = x_train.mean(axis=0)
    std = np.maximum(x_train.std(axis=0), 1e-6)

    x_train_n = torch.from_numpy(((x_train - mean) / std).astype(np.float32))
    y_train_t = torch.from_numpy(y_train.astype(np.float32))
    t_probs_t = torch.from_numpy(teacher_train_probs.astype(np.float32))
    x_val_n = torch.from_numpy(((x_val - mean) / std).astype(np.float32))

    # Distilled soft target: 70% ground truth + 30% teacher probability
    y_distill = 0.7 * y_train_t + 0.3 * t_probs_t

    lite_model = LiteWearableMLP(input_dim=FEATURE_DIM, hidden_dim=64)
    opt = torch.optim.AdamW(lite_model.parameters(), lr=2e-3, weight_decay=5e-4)
    sched = torch.optim.lr_scheduler.CosineAnnealingLR(opt, T_max=60)
    bce = nn.BCEWithLogitsLoss()

    batch_size = 128
    n_train = x_train_n.shape[0]
    best_score = -1.0
    best_state = None

    for epoch in range(1, 61):
        lite_model.train()
        perm = torch.randperm(n_train)
        for start in range(0, n_train, batch_size):
            idx = perm[start : start + batch_size]
            opt.zero_grad()
            logits = lite_model(x_train_n[idx])
            loss = bce(logits, y_distill[idx])
            loss.backward()
            opt.step()
        sched.step()

        if epoch % 10 == 0 or epoch == 60:
            lite_model.eval()
            with torch.no_grad():
                val_probs = torch.sigmoid(lite_model(x_val_n)).numpy()
            m = evaluate_predictions(y_val.astype(np.int32), val_probs, 0.55)
            score = m["f1"] - max(0.0, m["non_clothing_fpr"] - 0.08) * 1.5
            if score > best_score:
                best_score = score
                best_state = {k: v.detach().cpu().clone() for k, v in lite_model.state_dict().items()}

    assert best_state is not None
    lite_model.load_state_dict(best_state)
    lite_model.eval()
    with torch.no_grad():
        val_probs = torch.sigmoid(lite_model(x_val_n)).numpy()

    threshold = calibrate_threshold(y_val.astype(np.int32), val_probs, min_threshold=0.50, max_fpr=0.08)
    val_metrics = evaluate_predictions(y_val.astype(np.int32), val_probs, threshold)
    print(f"[lite-val] threshold={threshold:.4f} metrics={val_metrics}")

    lite_dict = lite_model.export_json_dict(mean=mean, std=std, threshold=threshold)
    LITE_OUT_PATH.parent.mkdir(parents=True, exist_ok=True)
    LITE_OUT_PATH.write_text(json.dumps(lite_dict, indent=2), encoding="utf-8")
    print(f"[lite] Exported Android lite weights to {LITE_OUT_PATH}")
    return lite_dict


def main() -> None:
    set_deterministic(SEED)
    all_records, fmnist_ds, cifar10_ds, cifar100_ds = build_datasets_and_manifest()

    train_records = [r for r in all_records if r["split"] == "train"]
    val_records = [r for r in all_records if r["split"] == "val"]

    shared_cache: dict[str, Image.Image] = {}
    train_ds = GarmentDataset(train_records, fmnist_ds, cifar10_ds, cifar100_ds, is_train=True, seed=SEED, image_cache=shared_cache)
    val_ds = GarmentDataset(val_records, fmnist_ds, cifar10_ds, cifar100_ds, is_train=False, seed=SEED, image_cache=shared_cache)

    model, threshold, teacher_train_probs = train_backend_model(train_ds, val_ds, epochs=4, batch_size=64)

    ARTIFACTS_DIR.mkdir(parents=True, exist_ok=True)
    torch.save(model.state_dict(), MODEL_OUT_PATH)
    # Keep the CPU-only deployment archive in sync with the trained heads.
    np.savez_compressed(
        MODEL_OUT_PATH.with_suffix(".npz"),
        **{k: v.detach().cpu().numpy() for k, v in model.state_dict().items() if v.ndim},
    )
    meta = {
        "version": 1,
        "backbone": "mobilenet_v3_small",
        "input_size": INPUT_SIZE,
        "categories": list(WEARABLE_CATEGORIES),
        "mean": list(IMAGENET_MEAN),
        "std": list(IMAGENET_STD),
        "threshold": threshold,
        "seed": SEED,
        "datasets": {
            "positives": ["ashraq/fashion-product-images-small", "FashionMNIST (excl. Bag)"],
            "negatives": ["CIFAR-10", "CIFAR-100 (excl. people)", "Synthetic wall/gradient/grid"],
        },
    }
    META_OUT_PATH.write_text(json.dumps(meta, indent=2), encoding="utf-8")
    print(f"[save] Saved PyTorch checkpoint to {MODEL_OUT_PATH}")
    print(f"[save] Saved metadata to {META_OUT_PATH}")

    train_and_export_lite_mlp(
        train_records=train_records,
        val_records=val_records,
        fmnist_ds=fmnist_ds,
        cifar10_ds=cifar10_ds,
        cifar100_ds=cifar100_ds,
        teacher_train_probs=teacher_train_probs,
        image_cache=shared_cache,
    )


if __name__ == "__main__":
    main()
