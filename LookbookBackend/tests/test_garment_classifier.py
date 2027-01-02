from __future__ import annotations

import io
import json
from pathlib import Path

import numpy as np
import pytest
from PIL import Image, ImageDraw

from app.ml.features import (
    FEATURE_DIM,
    LITE_INPUT_SIZE,
    analyze_colour_and_pattern,
    extract_lite_features,
    extract_lite_features_from_rgb_array,
)
from app.ml.lite import predict_lite_from_json
from app.schemas.models import Category, ColourFamily, Pattern
from app.services.garment_classifier import GarmentClassifierService, decode_image_bytes

BACKEND_ROOT = Path(__file__).resolve().parents[1]
NATIVE_LITE_PATH = BACKEND_ROOT.parent / "LookbookNative" / "app" / "src" / "main" / "assets" / "garment_classifier_lite.json"
METRICS_PATH = BACKEND_ROOT / "reports" / "garment_eval_metrics.json"
MANIFEST_PATH = BACKEND_ROOT / "data" / "datasets" / "split_manifest.json"


def test_decode_image_bytes_rejects_corrupt_and_empty():
    with pytest.raises(ValueError):
        decode_image_bytes(b"")
    with pytest.raises(ValueError):
        decode_image_bytes(b"not-an-image-at-all")


def test_lite_feature_extractor_exact_frozen_contract():
    # 32x32 image: left half pure red (255, 0, 0), right half pure blue (0, 0, 255)
    arr = np.zeros((LITE_INPUT_SIZE, LITE_INPUT_SIZE, 3), dtype=np.uint8)
    arr[:, :16, 0] = 255
    arr[:, 16:, 2] = 255

    feat = extract_lite_features_from_rgb_array(arr)
    assert feat.shape == (FEATURE_DIM,)
    assert feat.dtype == np.float32
    assert np.all(np.isfinite(feat))

    # Grid cell (0, 0) is all red -> (1.0, 0.0, 0.0)
    assert np.allclose(feat[0:3], [1.0, 0.0, 0.0], atol=1e-5)
    # Grid cell (0, 3) is all blue -> (0.0, 0.0, 1.0)
    cell_0_3 = 3 * 3
    assert np.allclose(feat[cell_0_3 : cell_0_3 + 3], [0.0, 0.0, 1.0], atol=1e-5)

    # Hue histogram: red has H=0 (bin 0), blue has H=240 (bin 8), 512 px each -> 0.5 each
    assert np.isclose(feat[96 + 0], 0.5, atol=1e-5)
    assert np.isclose(feat[96 + 8], 0.5, atol=1e-5)
    assert np.isclose(np.sum(feat[96:108]), 1.0, atol=1e-5)

    # Saturation & Value histograms: all pixels have S=1.0 (bin 3) and V=1.0 (bin 3)
    assert np.isclose(feat[108 + 3], 1.0, atol=1e-5)
    assert np.isclose(feat[112 + 3], 1.0, atol=1e-5)

    # Center 16x16 is half red, half blue -> center_R = 0.5, center_G = 0.0, center_B = 0.5
    assert np.allclose(feat[120:123], [0.5, 0.0, 0.5], atol=1e-5)
    # Border is also symmetric half red, half blue
    assert np.allclose(feat[123:126], [0.5, 0.0, 0.5], atol=1e-5)


def test_lite_json_schema_and_inference_alignment():
    assert NATIVE_LITE_PATH.is_file(), f"Missing Android lite weights at {NATIVE_LITE_PATH}"
    payload = json.loads(NATIVE_LITE_PATH.read_text(encoding="utf-8"))

    assert payload["version"] == 1
    assert payload["input_size"] == 32
    assert payload["feature_dim"] == 128
    hdim = payload["hidden_dim"]
    assert isinstance(hdim, int) and hdim > 0
    assert len(payload["mean"]) == 128
    assert len(payload["std"]) == 128
    assert len(payload["w1"]) == hdim
    assert all(len(row) == 128 for row in payload["w1"])
    assert len(payload["b1"]) == hdim
    assert len(payload["w2"]) == hdim
    assert isinstance(payload["b2"], (int, float))
    assert 0.0 < float(payload["threshold"]) < 1.0

    img = Image.new("RGB", (64, 64), (190, 190, 190))
    feat = extract_lite_features(img)
    prob = predict_lite_from_json(feat, payload)
    assert 0.0 <= prob <= 1.0


def test_classifier_service_rejects_blank_and_noise_images():
    svc = GarmentClassifierService()

    # Solid flat wall / blank image
    flat_img = Image.new("RGB", (128, 128), (185, 180, 172))
    buf = io.BytesIO()
    flat_img.save(buf, format="JPEG")
    res_flat = svc.predict_bytes(buf.getvalue())
    assert res_flat.is_wearable is False
    assert res_flat.category == Category.UNKNOWN

    # Random high-frequency static noise
    rng = np.random.default_rng(7)
    noise_arr = rng.integers(0, 256, size=(128, 128, 3), dtype=np.uint8)
    noise_img = Image.fromarray(noise_arr, mode="RGB")
    res_noise = svc.predict_image(noise_img)
    assert res_noise.is_wearable is False


def test_classifier_service_handles_exif_and_held_out_samples():
    svc = GarmentClassifierService()

    # Verify colour & pattern extractor on a crisp striped blue/white garment swatch
    striped = Image.new("RGB", (96, 96), (255, 255, 255))
    draw = ImageDraw.Draw(striped)
    for x in range(0, 96, 8):
        draw.rectangle([x, 0, x + 3, 96], fill=(25, 45, 110))
    colour, _, pattern, _ = analyze_colour_and_pattern(striped)
    assert colour in {ColourFamily.NAVY, ColourFamily.BLUE, ColourFamily.WHITE, ColourFamily.GREY}
    assert pattern in {Pattern.STRIPED, Pattern.CHECKED}

    # If held-out manifest & cached HF images exist locally, check real held-out clothing samples
    if MANIFEST_PATH.is_file():
        manifest = json.loads(MANIFEST_PATH.read_text(encoding="utf-8"))
        hf_test = [
            r for r in manifest["records"]
            if r["split"] == "test" and r["source"] == "hf_fashion"
        ]
        if hf_test:
            sample = hf_test[:12]
            wearable_hits = 0
            for rec in sample:
                img_path = BACKEND_ROOT / rec["rel_path"]
                if img_path.is_file():
                    res = svc.predict_bytes(img_path.read_bytes())
                    if res.is_wearable:
                        wearable_hits += 1
            assert wearable_hits >= int(0.8 * len(sample))


def test_eval_metrics_report_meets_acceptance_bars():
    assert METRICS_PATH.is_file(), f"Missing evaluation report at {METRICS_PATH}"
    report = json.loads(METRICS_PATH.read_text(encoding="utf-8"))

    backend = report["backend"]
    lite = report["lite"]
    assert backend["accuracy"] >= 0.90
    assert backend["precision"] >= 0.90
    assert backend["recall"] >= 0.88
    assert backend["non_clothing_fpr"] <= 0.05
    assert lite["accuracy"] >= 0.82
    assert lite["non_clothing_fpr"] <= 0.12
    assert "dress_recall" in backend
    assert len(backend["confusion_matrix"]) == 2


def test_numpy_backend_uses_trained_category_head(monkeypatch):
    from app.services import garment_classifier as classifier

    native = GarmentClassifierService() if classifier._TORCH_AVAILABLE else None
    monkeypatch.setattr(classifier, "_TORCH_AVAILABLE", False)
    service = GarmentClassifierService()
    assert service.numpy_model is not None
    samples = BACKEND_ROOT / "data/samples/verification/single_items"
    for category in ("BOTTOMS", "SHOES", "OUTERWEAR"):
        predictions = []
        for path in sorted((samples / category).glob("*.jpg")):
            image = path.read_bytes()
            result = service.predict_bytes(image)
            predictions.append(result.category.value)
            if native is not None:
                expected = native.predict_bytes(image)
                assert result.category == expected.category
                assert result.wearable_prob == pytest.approx(expected.wearable_prob, abs=1e-4)
                assert result.category_confidence == pytest.approx(expected.category_confidence, abs=1e-4)
        assert category in predictions

def test_direct_classifier_single_item_categories():
    service = GarmentClassifierService()
    manifest = json.loads((BACKEND_ROOT / "data/samples/verification/manifest.json").read_text())
    singles = [s for s in manifest["samples"] if s["sample_type"] == "single_item"]
    assert len(singles) >= 18
    for sample in singles:
        result = service.predict_bytes((BACKEND_ROOT / sample["rel_path"]).read_bytes())
        assert result.is_wearable and result.category.value == sample["expected_category"], sample["id"]
