from __future__ import annotations

import io
import json
from pathlib import Path
from types import SimpleNamespace

import numpy as np
import pytest
from fastapi.testclient import TestClient
from PIL import Image
from torchvision import datasets

from app.api.media import MAX_UPLOAD_BYTES, get_imagekit
from app.core.auth import FirebaseIdentity, get_clients, verify_firebase_token
from app.core.clients import ServiceClients
from app.main import app
from app.ml.features import extract_lite_features_from_rgb_array
from app.ml.model import predict_lite_from_json

BACKEND_ROOT = Path(__file__).resolve().parents[1]
NATIVE_LITE_PATH = (
    BACKEND_ROOT.parent / "LookbookNative" / "app" / "src" / "main" / "assets" / "garment_classifier_lite.json"
)
MANIFEST_PATH = BACKEND_ROOT / "data" / "datasets" / "split_manifest.json"
CIFAR10_DIR = BACKEND_ROOT / "data" / "datasets" / "cifar10"
CIFAR100_DIR = BACKEND_ROOT / "data" / "datasets" / "cifar100"


class _DummyImageKit:
    def __init__(self) -> None:
        self.uploaded: list[str] = []

    def upload_file(self, file: str, file_name: str, options=None):
        self.uploaded.append(file_name)
        return SimpleNamespace(url=f"https://ik.imagekit.io/demo/{file_name}", file_id="ik-adv-1")


def _to_jpeg(img: Image.Image, exif_orientation: int | None = None, quality: int = 92) -> bytes:
    buf = io.BytesIO()
    if exif_orientation is not None:
        exif = img.getexif()
        exif[0x0112] = exif_orientation
        img.save(buf, format="JPEG", quality=quality, exif=exif.tobytes())
    else:
        img.save(buf, format="JPEG", quality=quality)
    return buf.getvalue()


def test_adversarial_blank_noise_corrupt_and_oversized_rejected_end_to_end():
    fake_ik = _DummyImageKit()
    app.dependency_overrides[verify_firebase_token] = lambda: FirebaseIdentity(
        uid="adv-user", email="adv@example.com"
    )
    app.dependency_overrides[get_clients] = lambda: ServiceClients(
        firebase_ready=True, imagekit=fake_ik
    )
    app.dependency_overrides[get_imagekit] = lambda: fake_ik

    try:
        blank_wall = Image.new("RGB", (160, 160), (195, 192, 186))
        solid_white = Image.new("RGB", (160, 160), (255, 255, 255))
        solid_black = Image.new("RGB", (160, 160), (5, 5, 5))
        rng = np.random.default_rng(123)
        noise_img = Image.fromarray(rng.integers(0, 256, (160, 160, 3), dtype=np.uint8), mode="RGB")

        with TestClient(app) as client:
            for name, img in [
                ("blank_wall", blank_wall),
                ("solid_white", solid_white),
                ("solid_black", solid_black),
                ("random_noise", noise_img),
            ]:
                raw = _to_jpeg(img)
                r_analyze = client.post(
                    "/media/analyze-garment",
                    files={"file": (f"{name}.jpg", raw, "image/jpeg")},
                )
                assert r_analyze.status_code == 200, f"{name}: {r_analyze.text}"
                assert r_analyze.json()["is_wearable"] is False, f"{name} unexpectedly accepted: {r_analyze.json()}"

                r_upload = client.post(
                    "/media/upload",
                    files={"file": (f"{name}.jpg", raw, "image/jpeg")},
                )
                assert r_upload.status_code == 422, f"{name} upload expected 422, got {r_upload.status_code}"

            # Truncated JPEG -> 400
            valid_jpeg = _to_jpeg(blank_wall)
            truncated = valid_jpeg[: max(16, len(valid_jpeg) // 4)]
            assert (
                client.post(
                    "/media/analyze-garment",
                    files={"file": ("trunc.jpg", truncated, "image/jpeg")},
                ).status_code
                == 400
            )
            assert (
                client.post(
                    "/media/upload",
                    files={"file": ("trunc.jpg", truncated, "image/jpeg")},
                ).status_code
                == 400
            )

            # Empty body -> 400
            assert (
                client.post(
                    "/media/analyze-garment",
                    files={"file": ("empty.jpg", b"", "image/jpeg")},
                ).status_code
                == 400
            )

            # > 10 MB payload -> 413
            oversized = b"\xff\xd8\xff" + b"0" * (MAX_UPLOAD_BYTES + 10)
            assert (
                client.post(
                    "/media/analyze-garment",
                    files={"file": ("big.jpg", oversized, "image/jpeg")},
                ).status_code
                == 413
            )
            assert (
                client.post(
                    "/media/upload",
                    files={"file": ("big.jpg", oversized, "image/jpeg")},
                ).status_code
                == 413
            )

        assert fake_ik.uploaded == []
    finally:
        app.dependency_overrides.clear()


def test_unseen_household_objects_clothing_and_exif_gating():
    if not MANIFEST_PATH.is_file() or not CIFAR10_DIR.exists() or not CIFAR100_DIR.exists():
        pytest.skip("Held-out local dataset cache not present.")

    manifest = json.loads(MANIFEST_PATH.read_text(encoding="utf-8"))
    test_records = [r for r in manifest["records"] if r["split"] == "test"]
    hf_dresses = [
        r for r in test_records
        if r["source"] == "hf_fashion" and r["category"] == "DRESSES" and (BACKEND_ROOT / r["rel_path"]).is_file()
    ][:15]
    hf_other = [
        r for r in test_records
        if r["source"] == "hf_fashion" and r["category"] != "DRESSES" and (BACKEND_ROOT / r["rel_path"]).is_file()
    ][:15]

    # Official unseen test splits (never touched during train/val/calibration)
    cifar10_test = datasets.CIFAR10(root=str(CIFAR10_DIR), train=False, download=False)
    cifar100_test = datasets.CIFAR100(root=str(CIFAR100_DIR), train=False, download=False)
    household_classes = {"cup", "table", "chair", "bottle", "bowl", "lamp", "keyboard", "telephone", "couch", "clock"}
    household_indices = [
        i for i, lbl in enumerate(cifar100_test.targets)
        if cifar100_test.classes[int(lbl)] in household_classes
    ][:20]
    cifar10_indices = list(range(0, 200, 10))[:20]

    lite_payload = json.loads(NATIVE_LITE_PATH.read_text(encoding="utf-8"))
    lite_thr = float(lite_payload["threshold"])

    fake_ik = _DummyImageKit()
    app.dependency_overrides[verify_firebase_token] = lambda: FirebaseIdentity(
        uid="heldout-user", email="heldout@example.com"
    )
    app.dependency_overrides[get_clients] = lambda: ServiceClients(
        firebase_ready=True, imagekit=fake_ik
    )
    app.dependency_overrides[get_imagekit] = lambda: fake_ik

    try:
        with TestClient(app) as client:
            clothing_hits = 0
            lite_clothing_hits = 0
            clothing_batch = hf_dresses + hf_other
            for rec in clothing_batch:
                raw = (BACKEND_ROOT / rec["rel_path"]).read_bytes()
                r_a = client.post("/media/analyze-garment", files={"file": ("cloth.jpg", raw, "image/jpeg")})
                assert r_a.status_code == 200
                if r_a.json()["is_wearable"]:
                    clothing_hits += 1
                    r_u = client.post("/media/upload", files={"file": ("cloth.jpg", raw, "image/jpeg")})
                    assert r_u.status_code == 200

                arr32 = np.asarray(
                    Image.open(io.BytesIO(raw)).convert("RGB").resize((32, 32), Image.Resampling.BILINEAR),
                    dtype=np.uint8,
                )
                prob = predict_lite_from_json(extract_lite_features_from_rgb_array(arr32), lite_payload)
                if prob >= lite_thr:
                    lite_clothing_hits += 1

            assert clothing_hits >= int(0.9 * len(clothing_batch)), (
                f"Backend clothing recall too low: {clothing_hits}/{len(clothing_batch)}"
            )
            assert lite_clothing_hits >= int(0.8 * len(clothing_batch)), (
                f"Lite clothing recall too low: {lite_clothing_hits}/{len(clothing_batch)}"
            )

            # Unseen CIFAR-10 + CIFAR-100 household objects (cup, table, chair, bottle, etc.)
            neg_images = [cifar10_test[i][0] for i in cifar10_indices] + [cifar100_test[i][0] for i in household_indices]
            neg_backend_rejected = 0
            neg_lite_rejected = 0
            for pil_img in neg_images:
                raw = _to_jpeg(pil_img.resize((128, 128), Image.Resampling.BILINEAR))
                r_a = client.post("/media/analyze-garment", files={"file": ("obj.jpg", raw, "image/jpeg")})
                assert r_a.status_code == 200
                if not r_a.json()["is_wearable"]:
                    neg_backend_rejected += 1
                    assert (
                        client.post("/media/upload", files={"file": ("obj.jpg", raw, "image/jpeg")}).status_code
                        == 422
                    )

                arr32 = np.asarray(
                    pil_img.convert("RGB").resize((32, 32), Image.Resampling.BILINEAR),
                    dtype=np.uint8,
                )
                prob = predict_lite_from_json(extract_lite_features_from_rgb_array(arr32), lite_payload)
                if prob < lite_thr:
                    neg_lite_rejected += 1

            assert neg_backend_rejected >= int(0.9 * len(neg_images)), (
                f"Backend non-clothing rejection too low: {neg_backend_rejected}/{len(neg_images)}"
            )
            assert neg_lite_rejected >= int(0.8 * len(neg_images)), (
                f"Lite non-clothing rejection too low: {neg_lite_rejected}/{len(neg_images)}"
            )

            # EXIF-rotated dress image (orientation=6)
            dress_img = Image.open(BACKEND_ROOT / hf_dresses[0]["rel_path"]).convert("RGB")
            rotated_for_exif6 = dress_img.rotate(90, expand=True)
            exif6_bytes = _to_jpeg(rotated_for_exif6, exif_orientation=6)
            r_exif = client.post(
                "/media/analyze-garment",
                files={"file": ("exif_dress.jpg", exif6_bytes, "image/jpeg")},
            )
            assert r_exif.status_code == 200
            assert r_exif.json()["is_wearable"] is True
    finally:
        app.dependency_overrides.clear()
