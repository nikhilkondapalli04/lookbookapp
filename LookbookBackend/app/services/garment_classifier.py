from __future__ import annotations

import io
import json
import logging
from dataclasses import dataclass
from functools import lru_cache
from pathlib import Path

import numpy as np
from PIL import Image, ImageOps, UnidentifiedImageError

try:
    import torch
    from app.ml.model import (
        IMAGENET_MEAN,
        IMAGENET_STD,
        WEARABLE_CATEGORIES,
        GarmentDualHeadNet,
    )
    _TORCH_AVAILABLE = True
except ImportError:
    torch = None  # type: ignore[assignment]
    IMAGENET_MEAN = (0.485, 0.456, 0.406)
    IMAGENET_STD = (0.229, 0.224, 0.225)
    WEARABLE_CATEGORIES = ["DRESSES", "TOPS", "BOTTOMS", "OUTERWEAR", "SHOES"]
    GarmentDualHeadNet = None  # type: ignore[assignment,misc]
    _TORCH_AVAILABLE = False

from app.core.config import get_settings
from app.ml.features import analyze_colour_and_pattern, extract_lite_features
from app.schemas.models import Category, ColourFamily, Pattern

logger = logging.getLogger("lookbook.garment_classifier")

BACKEND_ROOT = Path(__file__).resolve().parents[2]


@dataclass(frozen=True)
class GarmentClassificationResult:
    is_wearable: bool
    wearable_prob: float
    category: Category
    category_confidence: float
    colour: ColourFamily
    pattern: Pattern
    confidence: float
    reason: str


def decode_image_bytes(raw_bytes: bytes) -> Image.Image:
    """
    Validate and decode raw image bytes into an EXIF-oriented RGB PIL Image.
    Raises ValueError if bytes are empty, unreadable, corrupt, or exceed PIL decompression limits.
    """
    if not raw_bytes:
        raise ValueError("Image payload is empty.")
    try:
        with Image.open(io.BytesIO(raw_bytes)) as opened:
            transposed = ImageOps.exif_transpose(opened)
            transposed.load()
            return transposed.convert("RGB")
    except (UnidentifiedImageError, OSError, Image.DecompressionBombError, ValueError) as exc:
        raise ValueError(f"Unreadable or corrupt image: {exc}") from exc


class GarmentClassifierService:
    """
    Local trained clothing-vs-object classifier + colour/pattern analyzer.
    """

    def __init__(
        self,
        model_path: str | Path | None = None,
        meta_path: str | Path | None = None,
        threshold_override: float | None = None,
    ):
        settings = get_settings()
        resolved_model = Path(model_path or settings.classifier_model_path)
        resolved_meta = Path(meta_path or settings.classifier_meta_path)
        if not resolved_model.is_absolute():
            resolved_model = BACKEND_ROOT / resolved_model
        if not resolved_meta.is_absolute():
            resolved_meta = BACKEND_ROOT / resolved_meta

        self.device = None
        self.model = None
        self.lite_weights: dict | None = None

        self.numpy_model = None
        archive = resolved_model.with_suffix(".npz")
        use_torch = _TORCH_AVAILABLE and resolved_model.is_file()
        if (use_torch or archive.is_file()) and resolved_meta.is_file():
            self.meta = json.loads(resolved_meta.read_text(encoding="utf-8"))
            self.input_size: int = int(self.meta.get("input_size", 128))
            self.categories: list[str] = list(self.meta.get("categories", WEARABLE_CATEGORIES))
            self.mean = np.asarray(self.meta.get("mean", IMAGENET_MEAN), dtype=np.float32).reshape(3, 1, 1)
            self.std = np.asarray(self.meta.get("std", IMAGENET_STD), dtype=np.float32).reshape(3, 1, 1)
            base_threshold = float(self.meta.get("threshold", 0.65))
            if threshold_override is not None:
                self.threshold = float(threshold_override)
            elif settings.classifier_threshold_override is not None:
                self.threshold = float(settings.classifier_threshold_override)
            else:
                self.threshold = max(0.65, base_threshold)

            if not use_torch:
                from app.ml.numpy_model import NumpyGarmentModel
                self.numpy_model = NumpyGarmentModel(archive)
                return
            self.device = torch.device("cpu")
            self.model = GarmentDualHeadNet(num_categories=len(self.categories), pretrained=False)
            state = torch.load(resolved_model, map_location=self.device, weights_only=True)
            if isinstance(state, dict) and "state_dict" in state:
                state = state["state_dict"]
            self.model.load_state_dict(state)
            self.model.eval()
            logger.info(
                "Loaded GarmentClassifierService (torch, input=%dx%d, threshold=%.3f)",
                self.input_size,
                self.input_size,
                self.threshold,
            )
        else:
            lite_path = BACKEND_ROOT.parent / "LookbookNative" / "app" / "src" / "main" / "assets" / "garment_classifier_lite.json"
            if not lite_path.is_file():
                lite_path = BACKEND_ROOT / "app" / "ml" / "artifacts" / "garment_classifier_lite.json"
            if not lite_path.is_file():
                raise FileNotFoundError(
                    f"Garment classifier artifacts missing: model={resolved_model}, lite={lite_path}"
                )
            self.lite_weights = json.loads(lite_path.read_text(encoding="utf-8"))
            self.categories = list(self.lite_weights.get("categories", WEARABLE_CATEGORIES))
            self.threshold = float(
                threshold_override
                or settings.classifier_threshold_override
                or self.lite_weights.get("threshold", 0.50)
            )
            logger.info("Loaded GarmentClassifierService (numpy-lite, threshold=%.3f)", self.threshold)

    def _preprocess(self, img: Image.Image):
        resized = img.convert("RGB").resize(
            (self.input_size, self.input_size),
            Image.Resampling.BILINEAR,
        )
        arr = np.asarray(resized, dtype=np.float32) / 255.0
        chw = np.transpose(arr, (2, 0, 1))
        norm = (chw - self.mean) / np.maximum(self.std, 1e-6)
        if self.numpy_model is not None:
            return norm
        return torch.from_numpy(norm).unsqueeze(0).to(self.device)

    def _predict_lite(self, rgb_img: Image.Image) -> tuple[float, np.ndarray]:
        w = self.lite_weights or {}
        feats = extract_lite_features(rgb_img)
        mean = np.asarray(w["mean"], dtype=np.float32)
        std = np.asarray(w["std"], dtype=np.float32)
        x = (feats - mean) / np.maximum(std, 1e-6)
        h1 = np.maximum(0.0, x @ np.asarray(w["w1"], dtype=np.float32).T + np.asarray(w["b1"], dtype=np.float32))
        w_logit = float((h1 @ np.asarray(w["w2"], dtype=np.float32).T + np.asarray(w["b2"], dtype=np.float32)).item())
        wearable_prob = float(1.0 / (1.0 + np.exp(-np.clip(w_logit, -30.0, 30.0))))

        # Aspect-ratio category distribution when running lite NumPy mode
        aspect = rgb_img.height / max(rgb_img.width, 1)
        cat_probs = np.full(len(self.categories), 0.1, dtype=np.float32)
        cat_map = {c: i for i, c in enumerate(self.categories)}
        if aspect > 1.45 and "DRESSES" in cat_map:
            cat_probs[cat_map["DRESSES"]] = 0.6
        elif aspect < 0.85 and "OUTERWEAR" in cat_map:
            cat_probs[cat_map["OUTERWEAR"]] = 0.5
        elif "TOPS" in cat_map:
            cat_probs[cat_map["TOPS"]] = 0.55
        cat_probs = cat_probs / np.sum(cat_probs)
        return wearable_prob, cat_probs

    def predict_image(self, img: Image.Image) -> GarmentClassificationResult:
        rgb_img = ImageOps.exif_transpose(img).convert("RGB")
        if self.numpy_model is not None:
            wearable_prob, cat_probs = self.numpy_model.predict(self._preprocess(rgb_img))
        elif self.model is not None:
            tensor = self._preprocess(rgb_img)
            with torch.no_grad():
                wearable_logit, category_logits = self.model(tensor)
                wearable_prob = float(torch.sigmoid(wearable_logit).item())
                cat_probs = torch.softmax(category_logits, dim=-1).squeeze(0).cpu().numpy()
        else:
            wearable_prob, cat_probs = self._predict_lite(rgb_img)

        top_idx = int(np.argmax(cat_probs))
        cat_conf = float(cat_probs[top_idx])
        raw_cat = self.categories[top_idx]
        is_wearable = wearable_prob >= self.threshold

        if not is_wearable:
            return GarmentClassificationResult(
                is_wearable=False,
                wearable_prob=wearable_prob,
                category=Category.UNKNOWN,
                category_confidence=0.0,
                colour=ColourFamily.UNKNOWN,
                pattern=Pattern.UNKNOWN,
                confidence=round(1.0 - wearable_prob, 4),
                reason=(
                    f"No wearable clothing item or footwear detected "
                    f"(wearable confidence {wearable_prob:.0%} below {self.threshold:.0%} threshold)."
                ),
            )

        try:
            category = Category(raw_cat)
        except ValueError:
            category = Category.UNKNOWN

        colour, _colour_conf, pattern, _pattern_conf = analyze_colour_and_pattern(rgb_img)
        # The five-class head has no accessory output, even for a clear watch.
        # Keep the wearable gate intact and reuse the isolation shape checks.
        from app.services.garment_isolator import classify_accessory_crop

        accessory = classify_accessory_crop(rgb_img)
        if accessory.is_accessory:
            return GarmentClassificationResult(
                is_wearable=True,
                wearable_prob=wearable_prob,
                category=Category.ACCESSORIES,
                category_confidence=accessory.confidence,
                colour=colour,
                pattern=pattern,
                confidence=accessory.confidence,
                reason=accessory.reason,
            )
        return GarmentClassificationResult(
            is_wearable=True,
            wearable_prob=wearable_prob,
            category=category,
            category_confidence=cat_conf,
            colour=colour,
            pattern=pattern,
            confidence=round(wearable_prob, 4),
            reason=(
                f"Detected {category.value.lower()} ({wearable_prob:.0%} wearable confidence, "
                f"{colour.value.lower()} {pattern.value.lower()})."
            ),
        )

    def predict_bytes(self, raw_bytes: bytes) -> GarmentClassificationResult:
        img = decode_image_bytes(raw_bytes)
        return self.predict_image(img)


@lru_cache(maxsize=1)
def get_garment_classifier() -> GarmentClassifierService:
    return GarmentClassifierService()
