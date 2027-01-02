from __future__ import annotations

import base64
import io
import json
import os
from pathlib import Path
from types import SimpleNamespace

import numpy as np
import pytest
from fastapi.testclient import TestClient
from PIL import Image
from cifar_samples import CifarSamples

from app.api.media import MAX_UPLOAD_BYTES, get_imagekit
from app.core.auth import FirebaseIdentity, get_clients, get_supabase, verify_firebase_token
from app.core.clients import ServiceClients
from app.core.config import get_settings
from app.main import app

BACKEND_ROOT = Path(__file__).resolve().parents[1]
VERIFICATION_DIR = BACKEND_ROOT / "data" / "samples" / "verification"
MANIFEST_PATH = VERIFICATION_DIR / "manifest.json"
CIFAR10_DIR = BACKEND_ROOT / "data" / "datasets" / "cifar10"
CIFAR100_DIR = BACKEND_ROOT / "data" / "datasets" / "cifar100"


class FakeTable:
    def __init__(self, rows: list[dict], raise_23514_on_accessories: bool = False):
        self._rows = rows
        self._raise_23514 = raise_23514_on_accessories
        self._op = None
        self._payload = None
        self._filters: dict = {}

    def select(self, *_args):
        self._op = "select"
        return self

    def insert(self, row: dict | list[dict]):
        self._op = "insert"
        self._payload = row
        return self

    def update(self, updates: dict):
        self._op = "update"
        self._payload = updates
        return self

    def delete(self):
        self._op = "delete"
        return self

    def eq(self, col: str, val):
        self._filters[col] = val
        return self

    def order(self, *_args, **_kwargs):
        return self

    def limit(self, _n: int):
        return self

    def execute(self):
        if self._op == "insert":
            rows = self._payload if isinstance(self._payload, list) else [self._payload]
            if self._raise_23514 and any(r.get("category") == "ACCESSORIES" for r in rows):
                raise RuntimeError(
                    'new row for relation "wardrobe_items" violates check constraint '
                    '"wardrobe_items_category_check" (SQLSTATE 23514)'
                )
            created = [{"id": f"item-{len(self._rows) + i}", **r} for i, r in enumerate(rows, 1)]
            self._rows.extend(created)
            return SimpleNamespace(data=created)
        if self._op == "select":
            matches = [
                r for r in self._rows
                if all(r.get(k) == v for k, v in self._filters.items())
            ]
            return SimpleNamespace(data=matches)
        if self._op == "update":
            updated = []
            for idx, r in enumerate(self._rows):
                if all(r.get(k) == v for k, v in self._filters.items()):
                    merged = {**r, **self._payload}
                    self._rows[idx] = merged
                    updated.append(merged)
            return SimpleNamespace(data=updated)
        if self._op == "delete":
            kept = []
            deleted = []
            for r in self._rows:
                if all(r.get(k) == v for k, v in self._filters.items()):
                    deleted.append(r)
                else:
                    kept.append(r)
            self._rows[:] = kept
            return SimpleNamespace(data=deleted)
        return SimpleNamespace(data=[])


class FakeSupabase:
    def __init__(self, raise_23514_on_accessories: bool = False):
        self._raise_23514 = raise_23514_on_accessories
        self.tables = {
            "users": [
                {
                    "id": "u1",
                    "firebase_uid": "fb-1",
                    "email": "ava@example.com",
                    "name": "Ava",
                    "height_cm": 168,
                    "weight_kg": 60.0,
                    "face_color_label": "Medium",
                    "face_color_hex": "#C8917A",
                    "style": "Minimalist & Neutral",
                }
            ],
            "wardrobe_items": [],
            "worn_logs": [],
        }

    def table(self, name: str):
        return FakeTable(self.tables[name], raise_23514_on_accessories=self._raise_23514)


class FakeImageKit:
    def __init__(self):
        self.uploaded_files: list[str] = []
        self.uploaded_payloads: list[tuple[str, bytes]] = []
        self.deleted_file_ids: list[str] = []

    def upload_file(self, file: str, file_name: str, options=None):
        self.uploaded_files.append(file_name)
        self.uploaded_payloads.append((file_name, base64.b64decode(file)))
        idx = len(self.uploaded_files)
        return SimpleNamespace(
            url=f"https://ik.imagekit.io/demo/lookbook/fb-1/{file_name}",
            file_id=f"ik-iso-{idx}",
        )

    def get_file_details(self, file_id: str):
        return SimpleNamespace(file_id=file_id, file_path=f"/lookbook/fb-1/isolated/{file_id}.png")

    def delete_file(self, file_id: str):
        self.deleted_file_ids.append(file_id)


def _load_manifest() -> dict:
    assert MANIFEST_PATH.is_file(), (
        f"Missing verification manifest at {MANIFEST_PATH}. Run scripts/fetch_verification_samples.py first."
    )
    return json.loads(MANIFEST_PATH.read_text(encoding="utf-8"))


def _assert_valid_rgba_cutout(png_bytes: bytes, label: str) -> Image.Image:
    with Image.open(io.BytesIO(png_bytes)) as im:
        im.load()
        assert im.mode == "RGBA", f"{label}: expected RGBA PNG, got {im.mode}"
        assert im.width >= 16 and im.height >= 16, f"{label}: cutout too small ({im.size})"
        arr = np.asarray(im)
        corners = [
            int(arr[0, 0, 3]),
            int(arr[0, -1, 3]),
            int(arr[-1, 0, 3]),
            int(arr[-1, -1, 3]),
        ]
        assert sum(1 for a in corners if a == 0) >= 3, (
            f"{label}: expected transparent outer corners, got corner alphas={corners}"
        )
        assert int(arr[..., 3].max()) > 200, f"{label}: expected opaque foreground alpha > 200"
        return im.copy()


def _to_jpeg(img: Image.Image) -> bytes:
    buf = io.BytesIO()
    img.convert("RGB").save(buf, format="JPEG", quality=92)
    return buf.getvalue()


def test_verification_manifest_covers_all_6_categories_and_multi_item():
    manifest = _load_manifest()
    samples = manifest["samples"]
    singles = [s for s in samples if s["sample_type"] == "single_item"]
    multi_outfits = [s for s in samples if s["sample_type"] == "multi_item_full_outfit"]
    multi_flatlays = [s for s in samples if s["sample_type"] == "multi_item_flatlay"]

    single_cats = {s["expected_category"] for s in singles}
    assert single_cats == {"TOPS", "OUTERWEAR", "BOTTOMS", "DRESSES", "SHOES", "ACCESSORIES"}
    assert any(s.get("article_type") == "Watches" for s in singles), "Expected real Watches sample"
    assert len(multi_outfits) >= 3, "Expected real multi-item full-outfit photos"
    assert len(multi_flatlays) >= 2, "Expected studio multi-item flat-lay photos"
    for s in samples:
        assert (BACKEND_ROOT / s["rel_path"]).is_file(), f"Missing sample file: {s['rel_path']}"


def test_isolate_and_classify_single_items_all_6_categories_and_png_serving(tmp_path, monkeypatch):
    manifest = _load_manifest()
    singles = [s for s in manifest["samples"] if s["sample_type"] == "single_item"]

    monkeypatch.setenv("MEDIA_STORAGE_DIR", str(tmp_path))
    get_settings.cache_clear()
    fake_ik = FakeImageKit()
    app.dependency_overrides[verify_firebase_token] = lambda: FirebaseIdentity(
        uid="fb-1", email="ava@example.com"
    )
    app.dependency_overrides[get_clients] = lambda: ServiceClients(
        firebase_ready=True, imagekit=fake_ik, gemini_api_key=None
    )
    app.dependency_overrides[get_imagekit] = lambda: fake_ik

    try:
        hits_by_cat: dict[str, int] = {}
        totals_by_cat: dict[str, int] = {}

        with TestClient(app, headers={"X-AI-Consent": "true"}) as client:
            for sample in singles:
                exp_cat = sample["expected_category"]
                totals_by_cat[exp_cat] = totals_by_cat.get(exp_cat, 0) + 1
                raw = (BACKEND_ROOT / sample["rel_path"]).read_bytes()

                res = client.post(
                    "/media/isolate-and-classify",
                    files={"file": (Path(sample["rel_path"]).name, raw, "image/jpeg")},
                )
                assert res.status_code == 200, f"{sample['id']}: {res.text}"
                body = res.json()
                assert body["is_wearable"] is True, f"{sample['id']} rejected: {body}"
                assert len(body["items"]) >= 1, f"{sample['id']} returned 0 items"

                for item in body["items"]:
                    assert item["has_alpha"] is True
                    assert 0.0 <= item["bbox"]["x1"] < item["bbox"]["x2"] <= 1.0
                    assert 0.0 <= item["bbox"]["y1"] < item["bbox"]["y2"] <= 1.0
                    assert item["isolated_image_url"].startswith("/media/files/")

                    b64_bytes = base64.b64decode(item["isolated_png_base64"])
                    _assert_valid_rgba_cutout(b64_bytes, f"{sample['id']}:{item['temp_id']}")

                    # Fetch PNG from /media/files/{file_id}
                    file_res = client.get(item["isolated_image_url"])
                    assert file_res.status_code == 200
                    assert file_res.headers["content-type"].startswith("image/png")
                    _assert_valid_rgba_cutout(file_res.content, f"served:{sample['id']}")

                detected_cats = {it["category"] for it in body["items"]}
                if exp_cat in detected_cats:
                    hits_by_cat[exp_cat] = hits_by_cat.get(exp_cat, 0) + 1

            # Orphan prevention: auto_save=False & persist_cdn=False must NOT upload to ImageKit
            assert fake_ik.uploaded_files == []

            for cat, total in totals_by_cat.items():
                assert hits_by_cat.get(cat, 0) >= 1, (
                    f"Expected at least 1 accurate classification for {cat}, got {hits_by_cat.get(cat, 0)}/{total}"
                )
    finally:
        app.dependency_overrides.clear()
        get_settings.cache_clear()


def test_isolate_and_classify_multi_item_flatlay_and_full_outfits(tmp_path, monkeypatch):
    manifest = _load_manifest()
    flatlays = [s for s in manifest["samples"] if s["sample_type"] == "multi_item_flatlay"]
    full_outfits = [s for s in manifest["samples"] if s["sample_type"] == "multi_item_full_outfit"]

    monkeypatch.setenv("MEDIA_STORAGE_DIR", str(tmp_path))
    get_settings.cache_clear()
    app.dependency_overrides[verify_firebase_token] = lambda: FirebaseIdentity(
        uid="fb-1", email="ava@example.com"
    )
    app.dependency_overrides[get_clients] = lambda: ServiceClients(
        firebase_ready=True, gemini_api_key=None
    )

    try:
        with TestClient(app, headers={"X-AI-Consent": "true"}) as client:
            for fl in flatlays:
                raw = (BACKEND_ROOT / fl["rel_path"]).read_bytes()
                res = client.post(
                    "/media/isolate-and-classify",
                    files={"file": (Path(fl["rel_path"]).name, raw, "image/jpeg")},
                )
                assert res.status_code == 200
                body = res.json()
                assert body["is_wearable"] is True
                assert body["is_multi_item"] is True, f"{fl['id']} expected multi-item: {body}"
                assert len(body["items"]) >= 3, f"{fl['id']} expected >=3 items, got {len(body['items'])}"
                cats = {it["category"] for it in body["items"]}
                assert "ACCESSORIES" in cats, f"{fl['id']} should detect watch as ACCESSORIES, got {cats}"
                assert "SHOES" in cats, f"{fl['id']} should detect paired shoes, got {cats}"
                for it in body["items"]:
                    _assert_valid_rgba_cutout(base64.b64decode(it["isolated_png_base64"]), fl["id"])

            multi_outfit_hits = 0
            for outfit in full_outfits:
                raw = (BACKEND_ROOT / outfit["rel_path"]).read_bytes()
                res = client.post(
                    "/media/isolate-and-classify",
                    files={"file": (Path(outfit["rel_path"]).name, raw, "image/jpeg")},
                )
                assert res.status_code == 200
                body = res.json()
                assert body["is_wearable"] is True, f"{outfit['id']} should be wearable"
                if body["is_multi_item"] and len(body["items"]) >= 2:
                    multi_outfit_hits += 1
                for it in body["items"]:
                    _assert_valid_rgba_cutout(base64.b64decode(it["isolated_png_base64"]), outfit["id"])

            assert multi_outfit_hits >= 3, (
                f"Expected >=3 real Fashionpedia full-outfit photos to decompose into multi-item drafts, got {multi_outfit_hits}"
            )
    finally:
        app.dependency_overrides.clear()
        get_settings.cache_clear()


def test_isolation_gating_rejects_blank_noise_corrupt_traversal_and_cifar_negatives(tmp_path, monkeypatch):
    monkeypatch.setenv("MEDIA_STORAGE_DIR", str(tmp_path))
    get_settings.cache_clear()
    app.dependency_overrides[verify_firebase_token] = lambda: FirebaseIdentity(
        uid="fb-1", email="ava@example.com"
    )
    app.dependency_overrides[get_clients] = lambda: ServiceClients(
        firebase_ready=True, gemini_api_key=None
    )

    try:
        with TestClient(app, headers={"X-AI-Consent": "true"}) as client:
            # Blank / uniform / random noise -> 200 is_wearable=False
            rng = np.random.default_rng(77)
            for name, img in [
                ("solid_white", Image.new("RGB", (160, 160), (255, 255, 255))),
                ("blank_wall", Image.new("RGB", (160, 160), (190, 186, 180))),
                ("solid_black", Image.new("RGB", (160, 160), (6, 6, 6))),
                ("noise", Image.fromarray(rng.integers(0, 256, (160, 160, 3), dtype=np.uint8))),
            ]:
                r = client.post(
                    "/media/isolate-and-classify",
                    files={"file": (f"{name}.jpg", _to_jpeg(img), "image/jpeg")},
                )
                assert r.status_code == 200
                body = r.json()
                assert body["is_wearable"] is False, f"{name} unexpectedly passed: {body}"
                assert body["items"] == []

            # Corrupt / non-image / oversized
            assert client.post(
                "/media/isolate-and-classify",
                files={"file": ("bad.jpg", b"not-a-jpeg", "image/jpeg")},
            ).status_code == 400
            assert client.post(
                "/media/isolate-and-classify",
                files={"file": ("notes.txt", b"hello", "text/plain")},
            ).status_code == 400
            oversized = b"\xff\xd8\xff" + b"0" * (MAX_UPLOAD_BYTES + 16)
            assert client.post(
                "/media/isolate-and-classify",
                files={"file": ("big.jpg", oversized, "image/jpeg")},
            ).status_code == 413

            # Path traversal / invalid file_id -> 404
            assert client.get("/media/files/..%2Fsecret.png").status_code == 404
            assert client.get("/media/files/nonexistent_file_123.png").status_code == 404

            # Real CIFAR-10 / CIFAR-100 household negatives (including clock, cup, table, lamp, telephone)
            if CIFAR10_DIR.exists() and CIFAR100_DIR.exists():
                c10 = CifarSamples(CIFAR10_DIR, 10)
                c100 = CifarSamples(CIFAR100_DIR, 100)
                target_classes = {"clock", "cup", "table", "lamp", "telephone", "bowl", "keyboard"}
                c100_idxs = [
                    i for i, lbl in enumerate(c100.targets)
                    if c100.classes[int(lbl)] in target_classes
                ][:14]
                c10_idxs = list(range(0, 120, 10))[:12]
                neg_imgs = [c100[i][0] for i in c100_idxs] + [c10[i][0] for i in c10_idxs]

                rejected = 0
                for pil_img in neg_imgs:
                    raw = _to_jpeg(pil_img.resize((128, 128), Image.Resampling.BILINEAR))
                    r = client.post(
                        "/media/isolate-and-classify",
                        files={"file": ("neg.jpg", raw, "image/jpeg")},
                    )
                    assert r.status_code == 200
                    if not r.json()["is_wearable"]:
                        rejected += 1
                assert rejected >= int(0.85 * len(neg_imgs)), (
                    f"Non-clothing rejection too low: {rejected}/{len(neg_imgs)}"
                )
    finally:
        app.dependency_overrides.clear()
        get_settings.cache_clear()


def test_gemini_bbox_validation_fallback_and_rejection_supremacy(tmp_path, monkeypatch):
    from app.services import garment_isolator as isolator_mod

    manifest = _load_manifest()
    flatlay = next(s for s in manifest["samples"] if s["sample_type"] == "multi_item_flatlay")
    flatlay_bytes = (BACKEND_ROOT / flatlay["rel_path"]).read_bytes()

    monkeypatch.setenv("MEDIA_STORAGE_DIR", str(tmp_path))
    get_settings.cache_clear()
    app.dependency_overrides[verify_firebase_token] = lambda: FirebaseIdentity(
        uid="fb-1", email="ava@example.com"
    )
    app.dependency_overrides[get_clients] = lambda: ServiceClients(
        firebase_ready=True, gemini_api_key="fake-gemini-key"
    )

    try:
        # 1. Pure bbox validator edge cases (0..1000, inverted coords, degenerate, invalid types)
        assert isolator_mod._validate_gemini_bbox([100, 200, 500, 600]) is not None
        inverted = isolator_mod._validate_gemini_bbox([500, 600, 100, 200])
        assert inverted is not None and inverted.x1 < inverted.x2 and inverted.y1 < inverted.y2
        assert isolator_mod._validate_gemini_bbox([100, 100, 105, 105]) is None  # degenerate
        assert isolator_mod._validate_gemini_bbox(["bad", 0, 100, 100]) is None

        # 2. Gemini HTTP failure -> seamless fallback to local CV multi-item decomposition
        monkeypatch.setattr(
            isolator_mod.httpx,
            "post",
            lambda *_args, **_kwargs: (_ for _ in ()).throw(RuntimeError("Gemini 504 timeout")),
        )
        with TestClient(app, headers={"X-AI-Consent": "true"}) as client:
            res_fb = client.post(
                "/media/isolate-and-classify",
                files={"file": ("flatlay.jpg", flatlay_bytes, "image/jpeg")},
            )
            assert res_fb.status_code == 200
            fb_body = res_fb.json()
            assert fb_body["is_wearable"] is True
            assert fb_body["is_multi_item"] is True
            assert len(fb_body["items"]) >= 3

            # 3. Gemini cannot override local blank/noise rejection
            monkeypatch.setattr(
                isolator_mod,
                "_propose_items_with_gemini",
                lambda **_kwargs: [
                    {
                        "label": "Hallucinated Shirt",
                        "category": isolator_mod.Category.TOPS,
                        "bbox": isolator_mod.NormalizedBBox(x1=0.1, y1=0.1, x2=0.8, y2=0.8),
                        "colour": isolator_mod.ColourFamily.WHITE,
                        "pattern": isolator_mod.Pattern.SOLID,
                        "formality": isolator_mod.Formality.CASUAL,
                        "vibes": [isolator_mod.Vibe.MINIMALIST],
                        "confidence": 0.99,
                    }
                ],
            )
            blank_wall = _to_jpeg(Image.new("RGB", (160, 160), (200, 198, 194)))
            res_blank = client.post(
                "/media/isolate-and-classify",
                files={"file": ("wall.jpg", blank_wall, "image/jpeg")},
            )
            assert res_blank.status_code == 200
            assert res_blank.json()["is_wearable"] is False
            assert res_blank.json()["items"] == []
    finally:
        app.dependency_overrides.clear()
        get_settings.cache_clear()


def test_wardrobe_batch_by_category_auto_save_and_constraint_guard(tmp_path, monkeypatch):
    monkeypatch.setenv("MEDIA_STORAGE_DIR", str(tmp_path))
    get_settings.cache_clear()

    fake_db = FakeSupabase()
    fake_ik = FakeImageKit()
    app.dependency_overrides[verify_firebase_token] = lambda: FirebaseIdentity(
        uid="fb-1", email="ava@example.com"
    )
    app.dependency_overrides[get_supabase] = lambda: fake_db
    app.dependency_overrides[get_clients] = lambda: ServiceClients(
        firebase_ready=True, supabase=fake_db, imagekit=fake_ik
    )
    app.dependency_overrides[get_imagekit] = lambda: fake_ik

    manifest = _load_manifest()
    flatlay = next(s for s in manifest["samples"] if s["sample_type"] == "multi_item_flatlay")
    flatlay_bytes = (BACKEND_ROOT / flatlay["rel_path"]).read_bytes()

    try:
        with TestClient(app, headers={"X-AI-Consent": "true"}) as client:
            # 1. Batch save with ACCESSORIES + TOPS
            res_batch = client.post(
                "/wardrobe/batch",
                json={
                    "items": [
                        {
                            "name": "White Linen Shirt",
                            "category": "TOPS",
                            "colour": "WHITE",
                            "pattern": "SOLID",
                            "formality": "SMART_CASUAL",
                            "vibes": ["MINIMALIST", "SMART"],
                            "image_url": "https://ik.imagekit.io/demo/lookbook/fb-1/iso_shirt.png",
                        },
                        {
                            "name": "Silver Chrono Watch",
                            "category": "ACCESSORIES",
                            "colour": "GREY",
                            "pattern": "SOLID",
                            "formality": "SMART_CASUAL",
                            "vibes": ["SMART"],
                            "image_url": "https://ik.imagekit.io/demo/lookbook/fb-1/iso_watch.png",
                        },
                    ]
                },
            )
            assert res_batch.status_code == 201
            assert len(res_batch.json()) == 2

            # Reject UNKNOWN in batch with 422
            res_bad = client.post(
                "/wardrobe/batch",
                json={
                    "items": [
                        {
                            "name": "Unknown Thing",
                            "category": "UNKNOWN",
                            "colour": "BLACK",
                            "pattern": "SOLID",
                            "formality": "CASUAL",
                            "vibes": [],
                        }
                    ]
                },
            )
            assert res_bad.status_code == 422

            # 2. Grouped retrieval & ACCESSORIES filter
            res_grouped = client.get("/wardrobe/by-category")
            assert res_grouped.status_code == 200
            grouped = res_grouped.json()
            assert grouped["total_count"] == 2
            assert set(["TOPS", "OUTERWEAR", "BOTTOMS", "DRESSES", "SHOES", "ACCESSORIES"]).issubset(
                grouped["categories"].keys()
            )
            assert len(grouped["categories"]["ACCESSORIES"]) == 1
            assert len(client.get("/wardrobe?category=ACCESSORIES").json()) == 1

            # 3. auto_save=true & persist_cdn=true uploads to ImageKit and saves into wardrobe_items
            res_auto = client.post(
                "/media/isolate-and-classify?auto_save=true&persist_cdn=true",
                files={"file": ("flatlay.jpg", flatlay_bytes, "image/jpeg")},
            )
            assert res_auto.status_code == 200
            auto_items = res_auto.json()["items"]
            assert len(auto_items) >= 3
            assert len(fake_ik.uploaded_files) == len(auto_items)
            assert all(it["imagekit_file_id"] is not None for it in auto_items)

            after_grouped = client.get("/wardrobe/by-category").json()
            assert after_grouped["total_count"] == 2 + len(auto_items)

            # Deleting an auto-saved item cleans up its ImageKit file
            first_ik_id = auto_items[0]["imagekit_file_id"]
            saved_rows = client.get("/wardrobe").json()
            target_row = next(r for r in saved_rows if r.get("imagekit_file_id") == first_ik_id)
            assert client.delete(f"/wardrobe/{target_row['id']}").status_code == 204
            assert first_ik_id in fake_ik.deleted_file_ids

        # 4. PostgreSQL check constraint 23514 gives clear 500 diagnostic
        unmigrated_db = FakeSupabase(raise_23514_on_accessories=True)
        app.dependency_overrides[get_supabase] = lambda: unmigrated_db
        app.dependency_overrides[get_clients] = lambda: ServiceClients(
            firebase_ready=True, supabase=unmigrated_db, imagekit=fake_ik
        )
        with TestClient(app, headers={"X-AI-Consent": "true"}) as client:
            r_23514 = client.post(
                "/wardrobe",
                json={
                    "name": "Leather Watch",
                    "category": "ACCESSORIES",
                    "colour": "BLACK",
                    "pattern": "SOLID",
                    "formality": "SMART_CASUAL",
                    "vibes": ["SMART"],
                },
            )
            assert r_23514.status_code == 500
            assert "002_accessories_and_flatlay.sql" in r_23514.json()["detail"]
    finally:
        app.dependency_overrides.clear()
        get_settings.cache_clear()


def test_tailored_recommendations_react_to_inputs_and_respect_score_bounds():
    fake_db = FakeSupabase()
    fake_db.tables["wardrobe_items"] = [
        {
            "id": "top-white",
            "user_id": "u1",
            "name": "Crisp Linen Shirt",
            "brand": "",
            "size": "",
            "category": "TOPS",
            "colour": "WHITE",
            "pattern": "SOLID",
            "formality": "SMART_CASUAL",
            "vibes": ["MINIMALIST", "SMART"],
            "image_url": "/media/files/top_white.png",
            "imagekit_file_id": None,
        },
        {
            "id": "top-red",
            "user_id": "u1",
            "name": "Crimson Graphic Tee",
            "brand": "",
            "size": "",
            "category": "TOPS",
            "colour": "RED",
            "pattern": "GRAPHIC",
            "formality": "CASUAL",
            "vibes": ["STREETWEAR"],
            "image_url": "/media/files/top_red.png",
            "imagekit_file_id": None,
        },
        {
            "id": "bot-grey",
            "user_id": "u1",
            "name": "Tailored Trousers",
            "brand": "",
            "size": "",
            "category": "BOTTOMS",
            "colour": "GREY",
            "pattern": "SOLID",
            "formality": "FORMAL",
            "vibes": ["SMART", "MINIMALIST"],
            "image_url": "/media/files/bot_grey.png",
            "imagekit_file_id": None,
        },
        {
            "id": "bot-brown",
            "user_id": "u1",
            "name": "Earth Chinos",
            "brand": "",
            "size": "",
            "category": "BOTTOMS",
            "colour": "BROWN",
            "pattern": "SOLID",
            "formality": "SMART_CASUAL",
            "vibes": ["MINIMALIST"],
            "image_url": "/media/files/bot_brown.png",
            "imagekit_file_id": None,
        },
        {
            "id": "out-blazer",
            "user_id": "u1",
            "name": "Tailored Brown Blazer",
            "brand": "",
            "size": "",
            "category": "OUTERWEAR",
            "colour": "BROWN",
            "pattern": "SOLID",
            "formality": "FORMAL",
            "vibes": ["SMART"],
            "image_url": "/media/files/out_blazer.png",
            "imagekit_file_id": None,
        },
        {
            "id": "sho-loafers",
            "user_id": "u1",
            "name": "Black Leather Loafers",
            "brand": "",
            "size": "",
            "category": "SHOES",
            "colour": "BLACK",
            "pattern": "SOLID",
            "formality": "FORMAL",
            "vibes": ["SMART"],
            "image_url": "/media/files/sho_loafers.png",
            "imagekit_file_id": None,
        },
        {
            "id": "acc-watch",
            "user_id": "u1",
            "name": "Silver Chrono Watch",
            "brand": "",
            "size": "",
            "category": "ACCESSORIES",
            "colour": "GREY",
            "pattern": "SOLID",
            "formality": "SMART_CASUAL",
            "vibes": ["SMART", "MINIMALIST"],
            "image_url": "/media/files/acc_watch.png",
            "imagekit_file_id": None,
        },
    ]

    app.dependency_overrides[verify_firebase_token] = lambda: FirebaseIdentity(
        uid="fb-1", email="ava@example.com"
    )
    app.dependency_overrides[get_supabase] = lambda: fake_db
    app.dependency_overrides[get_clients] = lambda: ServiceClients(
        firebase_ready=True, supabase=fake_db
    )

    try:
        with TestClient(app, headers={"X-AI-Consent": "true"}) as client:
            # 1. Cold + Layered + Earth Tones + Accessories enabled
            res_cold = client.post(
                "/recommendations",
                json={
                    "occasion": "WORK",
                    "vibe": "SMART",
                    "weather": "COLD",
                    "preferred_palette": "EARTH_TONES",
                    "layering": "LAYERED",
                    "include_accessories": True,
                    "style_notes": "blazer",
                },
            )
            assert res_cold.status_code == 200
            cold_outfits = res_cold.json()["outfits"]
            assert len(cold_outfits) >= 1
            top_cold = cold_outfits[0]
            cold_cats = {it["category"] for it in top_cold["items"]}
            assert "OUTERWEAR" in cold_cats
            assert "ACCESSORIES" in cold_cats
            assert any("blazer" in r.lower() or "outerwear" in r.lower() for r in top_cold["why_it_works"])

            # 2. Warm + Light + Bold Accent + Accessories disabled
            res_warm = client.post(
                "/recommendations",
                json={
                    "occasion": "CASUAL",
                    "weather": "WARM",
                    "preferred_palette": "BOLD_ACCENT",
                    "layering": "LIGHT",
                    "include_accessories": False,
                    "style_notes": "crimson",
                },
            )
            assert res_warm.status_code == 200
            warm_outfits = res_warm.json()["outfits"]
            assert len(warm_outfits) >= 1
            top_warm = warm_outfits[0]
            warm_cats = {it["category"] for it in top_warm["items"]}
            assert "OUTERWEAR" not in warm_cats
            assert "ACCESSORIES" not in warm_cats
            assert any(it["id"] == "top-red" for it in top_warm["items"])

            # 3. Verify strict ScoreBreakdownSchema bounds across all returned outfits
            for outfit in cold_outfits + warm_outfits:
                sc = outfit["score"]
                assert sc["completeness"] in {30, 35, 40}
                assert 0 <= sc["colour"] <= 20
                assert 4 <= sc["formality"] <= 25
                assert 0 <= sc["vibe"] <= 15
                assert 0 <= outfit["match_percent"] <= 100
    finally:
        app.dependency_overrides.clear()


def _premultiply_or_zero_transparent_rgb(png_bytes: bytes) -> bytes:
    """Simulate Android Bitmap.compress(PNG) which zeroes RGB where alpha == 0."""
    with Image.open(io.BytesIO(png_bytes)) as im:
        rgba = im.convert("RGBA")
        arr = np.asarray(rgba, dtype=np.uint8).copy()
        arr[arr[..., 3] == 0, :3] = 0
        out = io.BytesIO()
        Image.fromarray(arr, mode="RGBA").save(out, format="PNG")
        return out.getvalue()


def test_isolated_rgba_cutouts_upload_to_imagekit_and_batch_save_end_to_end(tmp_path, monkeypatch):
    manifest = _load_manifest()
    singles = [s for s in manifest["samples"] if s["sample_type"] == "single_item"]

    # Select real verification samples across ACCESSORIES (watch/sunglasses/handbag), DRESSES, SHOES, TOPS
    wanted_samples = [
        next(s for s in singles if Path(s["rel_path"]).name.startswith("hf_watches_") and s["id"] == "single_accessories_13841"),
        next(s for s in singles if Path(s["rel_path"]).name.startswith("hf_sunglasses_")),
        next(s for s in singles if Path(s["rel_path"]).name.startswith("hf_handbags_")),
        next(s for s in singles if Path(s["rel_path"]).name.startswith("hf_dresses_") and s["id"] == "single_dresses_27223"),
        next(s for s in singles if Path(s["rel_path"]).name.startswith("hf_casual_shoes_")),
        next(s for s in singles if Path(s["rel_path"]).name.startswith("hf_shirts_") and s["id"] == "single_tops_51408"),
    ]

    monkeypatch.setenv("MEDIA_STORAGE_DIR", str(tmp_path))
    get_settings.cache_clear()
    fake_db = FakeSupabase()
    fake_ik = FakeImageKit()
    app.dependency_overrides[verify_firebase_token] = lambda: FirebaseIdentity(
        uid="fb-1", email="ava@example.com"
    )
    app.dependency_overrides[get_supabase] = lambda: fake_db
    app.dependency_overrides[get_clients] = lambda: ServiceClients(
        firebase_ready=True, supabase=fake_db, imagekit=fake_ik, gemini_api_key=None
    )
    app.dependency_overrides[get_imagekit] = lambda: fake_ik

    try:
        with TestClient(app, headers={"X-AI-Consent": "true"}) as client:
            batch_items: list[dict] = []
            for idx, sample in enumerate(wanted_samples):
                raw = (BACKEND_ROOT / sample["rel_path"]).read_bytes()
                iso_res = client.post(
                    "/media/isolate-and-classify",
                    files={"file": (Path(sample["rel_path"]).name, raw, "image/jpeg")},
                )
                assert iso_res.status_code == 200, f"{sample['id']}: {iso_res.text}"
                iso_body = iso_res.json()
                assert iso_body["is_wearable"] is True
                assert len(iso_body["items"]) >= 1

                first_item = iso_body["items"][0]
                raw_png = base64.b64decode(first_item["isolated_png_base64"])
                # Simulate Android Bitmap.compress(PNG) zeroing RGB under alpha == 0
                android_png = _premultiply_or_zero_transparent_rgb(raw_png)

                up_name = f"isolated_{sample['id']}_{idx}.png"
                up_res = client.post(
                    "/media/upload",
                    files={"file": (up_name, android_png, "image/png")},
                )
                assert up_res.status_code == 200, f"{sample['id']} upload rejected: {up_res.text}"
                up_body = up_res.json()
                assert up_body["image_url"].startswith("https://ik.imagekit.io/demo/lookbook/fb-1/")
                assert up_body["imagekit_file_id"].startswith("ik-iso-")

                sent_name, sent_bytes = fake_ik.uploaded_payloads[-1]
                assert sent_name == "garment.png"
                with Image.open(io.BytesIO(android_png)) as original, Image.open(io.BytesIO(sent_bytes)) as cleaned:
                    assert original.tobytes() == cleaned.tobytes()
                    assert not cleaned.getexif()
                with Image.open(io.BytesIO(sent_bytes)) as uploaded_im:
                    assert uploaded_im.mode == "RGBA"

                batch_items.append(
                    {
                        "name": first_item["suggested_name"],
                        "category": first_item["category"],
                        "colour": first_item["colour"],
                        "pattern": first_item["pattern"],
                        "formality": first_item["formality"],
                        "vibes": first_item["vibes"],
                        "image_url": up_body["image_url"],
                        "imagekit_file_id": up_body["imagekit_file_id"],
                    }
                )

            batch_res = client.post("/wardrobe/batch", json={"items": batch_items})
            assert batch_res.status_code == 201, batch_res.text
            saved = batch_res.json()
            assert len(saved) == len(wanted_samples)
            assert all(row["imagekit_file_id"] is not None for row in saved)

            # Reject 100%-transparent PNG, blank frame, random noise, and CIFAR negatives with 422
            prev_ik_count = len(fake_ik.uploaded_files)
            transparent_png_buf = io.BytesIO()
            Image.new("RGBA", (96, 96), (0, 0, 0, 0)).save(transparent_png_buf, format="PNG")
            assert (
                client.post(
                    "/media/upload",
                    files={"file": ("empty_alpha.png", transparent_png_buf.getvalue(), "image/png")},
                ).status_code
                == 422
            )
            assert (
                client.post(
                    "/media/upload",
                    files={"file": ("blank.jpg", _to_jpeg(Image.new("RGB", (128, 128), (200, 198, 194))), "image/jpeg")},
                ).status_code
                == 422
            )
            rng = np.random.default_rng(99)
            noise_img = Image.fromarray(rng.integers(0, 256, (128, 128, 3), dtype=np.uint8), mode="RGB")
            assert (
                client.post(
                    "/media/upload",
                    files={"file": ("noise.jpg", _to_jpeg(noise_img), "image/jpeg")},
                ).status_code
                == 422
            )
            if CIFAR10_DIR.exists() and CIFAR100_DIR.exists():
                c100 = CifarSamples(CIFAR100_DIR, 100)
                clock_idx = next(i for i, lbl in enumerate(c100.targets) if c100.classes[int(lbl)] == "clock")
                cup_idx = next(i for i, lbl in enumerate(c100.targets) if c100.classes[int(lbl)] == "cup")
                for neg_idx, label in [(clock_idx, "clock"), (cup_idx, "cup")]:
                    neg_raw = _to_jpeg(c100[neg_idx][0].resize((128, 128), Image.Resampling.BILINEAR))
                    r_neg = client.post(
                        "/media/upload",
                        files={"file": (f"{label}.jpg", neg_raw, "image/jpeg")},
                    )
                    assert r_neg.status_code == 422, f"{label} unexpectedly accepted on /media/upload"

            assert len(fake_ik.uploaded_files) == prev_ik_count
    finally:
        app.dependency_overrides.clear()
        get_settings.cache_clear()


def test_uppercase_json_markdown_fence_parsing_in_gemini_and_recommender(monkeypatch):
    from app.schemas.models import Occasion
    from app.services import ai_recommender as rec_mod
    from app.services import garment_isolator as isolator_mod

    # 1. _propose_items_with_gemini strips uppercase ```JSON ... ``` fences cleanly
    uppercase_gemini_json = (
        "```JSON\n"
        '{"items": [{"label": "Tailored Navy Blazer", "category": "OUTERWEAR", '
        '"bbox": [100, 120, 620, 540], "colour": "NAVY", "pattern": "SOLID", '
        '"formality": "SMART_CASUAL", "vibes": ["SMART"], "confidence": 0.91}]}\n'
        "```"
    )
    monkeypatch.setattr(
        isolator_mod.httpx,
        "post",
        lambda *_args, **_kwargs: SimpleNamespace(
            raise_for_status=lambda: None,
            json=lambda: {"outputs": [{"text": uppercase_gemini_json}]},
        ),
    )
    props = isolator_mod._propose_items_with_gemini(
        raw_bytes=b"img",
        mime_type="image/jpeg",
        api_key="fake-key",
        model="gemini-2.5-flash",
        interactions_url="https://example.invalid/interactions",
    )
    assert len(props) == 1
    assert props[0]["label"] == "Tailored Navy Blazer"
    assert props[0]["category"] == isolator_mod.Category.OUTERWEAR

    # 2. _parse_ai_outfits strips uppercase ```JSON ... ``` fences cleanly
    wardrobe_by_id = {
        "w-top": {
            "id": "w-top",
            "user_id": "u1",
            "name": "White Shirt",
            "brand": "",
            "size": "",
            "category": "TOPS",
            "colour": "WHITE",
            "pattern": "SOLID",
            "formality": "SMART_CASUAL",
            "vibes": ["SMART"],
            "image_url": None,
            "imagekit_file_id": None,
        }
    }
    uppercase_rec_json = (
        "```JSON\n"
        '{"outfits": [{"title": "Smart Shirt Look", "item_ids": ["w-top"], '
        '"score": {"completeness": 30, "colour": 20, "formality": 22, "vibe": 12}, '
        '"why_it_works": ["Crisp shirt matches Work."]}]}\n'
        "```"
    )
    parsed = rec_mod._parse_ai_outfits(
        raw_json=uppercase_rec_json,
        wardrobe_by_id=wardrobe_by_id,
        occasion=Occasion.WORK,
        max_results=3,
    )
    assert len(parsed) == 1
    assert parsed[0].title == "Smart Shirt Look"
    assert parsed[0].match_percent == 84


@pytest.mark.skipif(
    os.environ.get("RUN_LIVE_GEMINI") != "1",
    reason="Set RUN_LIVE_GEMINI=1 to run optional live Gemini smoke test.",
)
def test_live_gemini_isolation_smoke():
    manifest = _load_manifest()
    flatlay = next(s for s in manifest["samples"] if s["sample_type"] == "multi_item_flatlay")
    raw = (BACKEND_ROOT / flatlay["rel_path"]).read_bytes()
    app.dependency_overrides[verify_firebase_token] = lambda: FirebaseIdentity(
        uid="fb-live", email="live@example.com"
    )
    try:
        with TestClient(app, headers={"X-AI-Consent": "true"}) as client:
            res = client.post(
                "/media/isolate-and-classify",
                files={"file": ("flatlay.jpg", raw, "image/jpeg")},
            )
        assert res.status_code == 200
        assert res.json()["is_wearable"] is True
    finally:
        app.dependency_overrides.clear()
