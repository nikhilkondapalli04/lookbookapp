import io
from types import SimpleNamespace

from fastapi.testclient import TestClient
from PIL import Image, ImageDraw

from app.api.media import MAX_UPLOAD_BYTES, get_imagekit
from app.core.auth import FirebaseIdentity, get_clients, get_supabase, verify_firebase_token
from app.core.clients import ServiceClients
from app.main import app
from app.schemas.models import Category, ColourFamily, Pattern
from app.services.garment_classifier import GarmentClassificationResult, get_garment_classifier


class FakeTable:
    def __init__(self, rows: list[dict]):
        self._rows = rows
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
    def __init__(self):
        self.tables = {
            "users": [
                {
                    "id": "u1",
                    "firebase_uid": "fb-1",
                    "email": "user1@gmail.com",
                    "name": "User One",
                    "height_cm": 170,
                    "weight_kg": 65.0,
                    "face_color_label": "Medium",
                    "face_color_hex": "#C8917A",
                    "style": "Minimalist & Neutral",
                },
                {
                    "id": "u2",
                    "firebase_uid": "fb-2",
                    "email": "user2@gmail.com",
                    "name": "User Two",
                    "height_cm": 165,
                    "weight_kg": 58.0,
                    "face_color_label": "Light",
                    "face_color_hex": "#E2B99B",
                    "style": "Smart",
                },
            ],
            "wardrobe_items": [],
        }

    def table(self, name: str):
        return FakeTable(self.tables[name])


class FakeImageKit:
    def __init__(self):
        self.deleted_file_ids: list[str] = []
        self.uploaded_files: list[str] = []

    def get_authentication_parameters(self):
        return {"token": "tok-123", "expire": 9999999999, "signature": "sig-abc"}

    def upload_file(self, file: str, file_name: str, options=None):
        self.uploaded_files.append(file_name)
        return SimpleNamespace(url=f"https://ik.imagekit.io/demo/lookbook/fb-1/{file_name}", file_id="ik-new-1")

    def get_file_details(self, file_id: str):
        return SimpleNamespace(file_id=file_id, file_path=f"/lookbook/fb-1/isolated/{file_id}.png")

    def delete_file(self, file_id: str):
        self.deleted_file_ids.append(file_id)


def _make_jpeg_bytes(color=(150, 100, 60), size=(96, 96), draw_shirt: bool = False) -> bytes:
    img = Image.new("RGB", size, color)
    if draw_shirt:
        draw = ImageDraw.Draw(img)
        w, h = size
        draw.rectangle([w * 0.25, h * 0.2, w * 0.75, h * 0.85], fill=(220, 40, 40))
        draw.rectangle([w * 0.1, h * 0.2, w * 0.25, h * 0.45], fill=(220, 40, 40))
        draw.rectangle([w * 0.75, h * 0.2, w * 0.9, h * 0.45], fill=(220, 40, 40))
    buf = io.BytesIO()
    img.save(buf, format="JPEG")
    return buf.getvalue()


def test_direct_upload_signatures_are_not_exposed():
    with TestClient(app) as client:
        assert client.get("/media/imagekit-auth").status_code == 404


def test_wardrobe_crud_isolation_and_imagekit_cleanup():
    fake_db = FakeSupabase()
    fake_ik = FakeImageKit()
    current_identity = {"val": FirebaseIdentity(uid="fb-1", email="user1@gmail.com")}

    app.dependency_overrides[verify_firebase_token] = lambda: current_identity["val"]
    app.dependency_overrides[get_supabase] = lambda: fake_db
    app.dependency_overrides[get_clients] = lambda: ServiceClients(
        firebase_ready=True, supabase=fake_db, imagekit=fake_ik
    )

    try:
        with TestClient(app, headers={"X-AI-Consent": "true"}) as client:
            # Create item as User 1
            res_create = client.post(
                "/wardrobe",
                json={
                    "name": "White Linen Shirt",
                    "category": "TOPS",
                    "colour": "WHITE",
                    "pattern": "SOLID",
                    "formality": "SMART_CASUAL",
                    "vibes": ["MINIMALIST", "SMART"],
                    "image_url": "https://ik.imagekit.io/demo/lookbook/fb-1/shirt.jpg",
                    "imagekit_file_id": "ik-file-99",
                },
            )
            assert res_create.status_code == 201
            item_id = res_create.json()["id"]

            # List with category filter
            assert len(client.get("/wardrobe?category=TOPS").json()) == 1
            assert len(client.get("/wardrobe?category=SHOES").json()) == 0

            # Switch to User 2 -> cannot see or delete User 1's item
            current_identity["val"] = FirebaseIdentity(uid="fb-2", email="user2@gmail.com")
            assert client.get("/wardrobe").json() == []
            assert client.delete(f"/wardrobe/{item_id}").status_code == 404

            # Switch back to User 1 -> update & delete cleans up ImageKit
            current_identity["val"] = FirebaseIdentity(uid="fb-1", email="user1@gmail.com")
            res_patch = client.patch(f"/wardrobe/{item_id}", json={"name": "Crisp Linen Shirt"})
            assert res_patch.status_code == 200
            assert res_patch.json()["name"] == "Crisp Linen Shirt"

            res_del = client.delete(f"/wardrobe/{item_id}")
            assert res_del.status_code == 204
            assert fake_ik.deleted_file_ids == ["ik-file-99"]
    finally:
        app.dependency_overrides.clear()


def test_analyze_garment_rejects_non_wearable(monkeypatch):
    from app.api import media as media_module

    app.dependency_overrides[verify_firebase_token] = lambda: FirebaseIdentity(
        uid="fb-1", email="user1@gmail.com"
    )
    app.dependency_overrides[get_clients] = lambda: ServiceClients(
        firebase_ready=True, gemini_api_key="fake-key"
    )
    monkeypatch.setattr(
        media_module,
        "_analyze_with_gemini",
        lambda **_kwargs: media_module.GarmentAnalysisResponse(
            is_wearable=False,
            reason="This appears to be a wooden table surface, not a garment.",
            category=Category.UNKNOWN,
            colour=ColourFamily.UNKNOWN,
            pattern=Pattern.UNKNOWN,
            confidence=0.95,
        ),
    )
    try:
        valid_jpeg = _make_jpeg_bytes(color=(135, 90, 50))
        with TestClient(app, headers={"X-AI-Consent": "true"}) as client:
            res = client.post(
                "/media/analyze-garment",
                files={"file": ("table.jpg", valid_jpeg, "image/jpeg")},
            )
        assert res.status_code == 200
        body = res.json()
        assert body["is_wearable"] is False
        assert "table" in body["reason"].lower()
    finally:
        app.dependency_overrides.clear()


def test_analyze_garment_local_classifier_without_gemini_key():
    app.dependency_overrides[verify_firebase_token] = lambda: FirebaseIdentity(
        uid="fb-1", email="user1@gmail.com"
    )
    app.dependency_overrides[get_clients] = lambda: ServiceClients(
        firebase_ready=True, gemini_api_key=None
    )
    try:
        blank_wall = _make_jpeg_bytes(color=(185, 182, 175))
        with TestClient(app, headers={"X-AI-Consent": "true"}) as client:
            res = client.post(
                "/media/analyze-garment",
                files={"file": ("wall.jpg", blank_wall, "image/jpeg")},
            )
        assert res.status_code == 200
        body = res.json()
        assert body["is_wearable"] is False
    finally:
        app.dependency_overrides.clear()


def test_analyze_garment_gemini_cannot_override_local_rejection(monkeypatch):
    from app.api import media as media_module

    class RejectingClassifier:
        def predict_image(self, _img):
            return GarmentClassificationResult(
                is_wearable=False,
                wearable_prob=0.14,
                category=Category.UNKNOWN,
                category_confidence=0.0,
                colour=ColourFamily.UNKNOWN,
                pattern=Pattern.UNKNOWN,
                confidence=0.86,
                reason="No wearable clothing item or footwear detected (local model).",
            )

    app.dependency_overrides[verify_firebase_token] = lambda: FirebaseIdentity(
        uid="fb-1", email="user1@gmail.com"
    )
    app.dependency_overrides[get_clients] = lambda: ServiceClients(
        firebase_ready=True, gemini_api_key="fake-key"
    )
    app.dependency_overrides[get_garment_classifier] = lambda: RejectingClassifier()
    monkeypatch.setattr(
        media_module,
        "_analyze_with_gemini",
        lambda **_kwargs: media_module.GarmentAnalysisResponse(
            is_wearable=True,
            reason="Gemini mistakenly thought this was a top.",
            category=Category.TOPS,
            colour=ColourFamily.BLUE,
            pattern=Pattern.SOLID,
            confidence=0.92,
        ),
    )
    try:
        valid_jpeg = _make_jpeg_bytes(color=(100, 120, 140))
        with TestClient(app, headers={"X-AI-Consent": "true"}) as client:
            res = client.post(
                "/media/analyze-garment",
                files={"file": ("object.jpg", valid_jpeg, "image/jpeg")},
            )
        assert res.status_code == 200
        body = res.json()
        assert body["is_wearable"] is False
        assert body["category"] == "UNKNOWN"
        assert body["colour"] == "UNKNOWN"
        assert body["pattern"] == "UNKNOWN"
        assert "local model" in body["reason"].lower()
    finally:
        app.dependency_overrides.clear()


def test_media_upload_and_analyze_reject_corrupt_and_oversized():
    fake_ik = FakeImageKit()
    app.dependency_overrides[verify_firebase_token] = lambda: FirebaseIdentity(
        uid="fb-1", email="user1@gmail.com"
    )
    app.dependency_overrides[get_clients] = lambda: ServiceClients(
        firebase_ready=True, imagekit=fake_ik
    )
    app.dependency_overrides[get_imagekit] = lambda: fake_ik
    try:
        oversized = b"x" * (MAX_UPLOAD_BYTES + 1)
        with TestClient(app, headers={"X-AI-Consent": "true"}) as client:
            # Corrupt bytes -> 400
            r_corrupt_a = client.post(
                "/media/analyze-garment",
                files={"file": ("bad.jpg", b"fake-jpeg-bytes", "image/jpeg")},
            )
            assert r_corrupt_a.status_code == 400

            r_corrupt_u = client.post(
                "/media/upload",
                files={"file": ("bad.jpg", b"fake-jpeg-bytes", "image/jpeg")},
            )
            assert r_corrupt_u.status_code == 400

            # Non-image MIME -> 400
            r_mime = client.post(
                "/media/analyze-garment",
                files={"file": ("notes.txt", b"hello", "text/plain")},
            )
            assert r_mime.status_code == 400

            # Oversized (> 10 MB) -> 413
            r_big_a = client.post(
                "/media/analyze-garment",
                files={"file": ("big.jpg", oversized, "image/jpeg")},
            )
            assert r_big_a.status_code == 413

            r_big_u = client.post(
                "/media/upload",
                files={"file": ("big.jpg", oversized, "image/jpeg")},
            )
            assert r_big_u.status_code == 413
        assert fake_ik.uploaded_files == []
    finally:
        app.dependency_overrides.clear()


def test_media_upload_rejects_non_wearable_422_before_imagekit():
    fake_ik = FakeImageKit()

    class RejectingClassifier:
        def predict_image(self, _img):
            return GarmentClassificationResult(
                is_wearable=False,
                wearable_prob=0.12,
                category=Category.UNKNOWN,
                category_confidence=0.0,
                colour=ColourFamily.UNKNOWN,
                pattern=Pattern.UNKNOWN,
                confidence=0.88,
                reason="Detected non-clothing surface.",
            )

    app.dependency_overrides[verify_firebase_token] = lambda: FirebaseIdentity(
        uid="fb-1", email="user1@gmail.com"
    )
    app.dependency_overrides[get_clients] = lambda: ServiceClients(
        firebase_ready=True, imagekit=fake_ik
    )
    app.dependency_overrides[get_imagekit] = lambda: fake_ik
    app.dependency_overrides[get_garment_classifier] = lambda: RejectingClassifier()
    try:
        valid_jpeg = _make_jpeg_bytes(color=(120, 120, 120))
        with TestClient(app, headers={"X-AI-Consent": "true"}) as client:
            res = client.post(
                "/media/upload",
                files={"file": ("desk.jpg", valid_jpeg, "image/jpeg")},
            )
        assert res.status_code == 422
        assert "non-clothing" in res.json()["detail"].lower()
        assert fake_ik.uploaded_files == []
    finally:
        app.dependency_overrides.clear()


def test_media_upload_accepts_wearable_and_calls_imagekit():
    fake_ik = FakeImageKit()

    class AcceptingClassifier:
        def predict_image(self, _img):
            return GarmentClassificationResult(
                is_wearable=True,
                wearable_prob=0.96,
                category=Category.DRESSES,
                category_confidence=0.91,
                colour=ColourFamily.RED,
                pattern=Pattern.SOLID,
                confidence=0.96,
                reason="Detected dresses (96% wearable confidence).",
            )

    app.dependency_overrides[verify_firebase_token] = lambda: FirebaseIdentity(
        uid="fb-1", email="user1@gmail.com"
    )
    app.dependency_overrides[get_clients] = lambda: ServiceClients(
        firebase_ready=True, imagekit=fake_ik
    )
    app.dependency_overrides[get_imagekit] = lambda: fake_ik
    app.dependency_overrides[get_garment_classifier] = lambda: AcceptingClassifier()
    try:
        valid_jpeg = _make_jpeg_bytes(color=(245, 245, 245), draw_shirt=True)
        with TestClient(app, headers={"X-AI-Consent": "true"}) as client:
            res = client.post(
                "/media/upload",
                files={"file": ("dress.jpg", valid_jpeg, "image/jpeg")},
            )
        assert res.status_code == 200
        body = res.json()
        assert body["image_url"] == "https://ik.imagekit.io/demo/lookbook/fb-1/garment.jpg"
        assert fake_ik.uploaded_files == ["garment.jpg"]
    finally:
        app.dependency_overrides.clear()


def test_wardrobe_rejects_unknown_category_with_422():
    fake_db = FakeSupabase()
    app.dependency_overrides[verify_firebase_token] = lambda: FirebaseIdentity(
        uid="fb-1", email="user1@gmail.com"
    )
    app.dependency_overrides[get_supabase] = lambda: fake_db
    try:
        with TestClient(app, headers={"X-AI-Consent": "true"}) as client:
            res = client.post(
                "/wardrobe",
                json={
                    "name": "Mystery Object",
                    "category": "UNKNOWN",
                    "colour": "GREY",
                    "pattern": "SOLID",
                    "formality": "CASUAL",
                    "vibes": ["MINIMALIST"],
                },
            )
        assert res.status_code == 422
        assert "UNKNOWN" in res.json()["detail"]
    finally:
        app.dependency_overrides.clear()


def test_cleanup_skips_other_user_folder():
    from app.api.wardrobe import delete_wardrobe_item

    db = FakeSupabase()
    db.tables["wardrobe_items"].append({"id": "test", "user_id": "u1", "imagekit_file_id": "foreign"})
    ik = FakeImageKit()
    ik.get_file_details = lambda file_id: SimpleNamespace(file_id=file_id, file_path="/lookbook/fb-10/photo.png")
    delete_wardrobe_item("test", db.tables["users"][0], db, ServiceClients(imagekit=ik))
    assert not ik.deleted_file_ids
    assert not db.tables["wardrobe_items"]


def test_batch_uses_one_insert_and_propagates_failure(monkeypatch):
    import pytest
    from app.api.wardrobe import create_wardrobe_batch
    from app.schemas.models import WardrobeBatchCreate

    calls = []

    def reject(self, rows):
        calls.append(rows)
        raise RuntimeError("transaction rejected")

    monkeypatch.setattr(FakeTable, "insert", reject)
    payload = WardrobeBatchCreate(items=[
        {"name": name, "category": "TOPS", "colour": "WHITE"} for name in ("One", "Two")
    ])
    with pytest.raises(RuntimeError, match="transaction rejected"):
        create_wardrobe_batch(payload, {"id": "u1"}, FakeSupabase())
    assert len(calls) == 1
    assert [row["name"] for row in calls[0]] == ["One", "Two"]


def test_auto_save_avoids_partial_rows_when_second_upload_fails(monkeypatch):
    from app.api import media
    from app.schemas.models import Formality

    db = FakeSupabase()
    ik = FakeImageKit()
    draft = SimpleNamespace(
        temp_id="one", suggested_name="Shirt", category=Category.TOPS,
        colour=ColourFamily.WHITE, pattern=Pattern.SOLID, formality=Formality.CASUAL,
        vibes=[], confidence=0.9, bbox=dict(x1=0, y1=0, x2=1, y2=1),
        png_bytes=b"fixture", isolated_png_base64=None, has_alpha=True,
    )
    monkeypatch.setattr(media, "isolate_and_classify", lambda **_: SimpleNamespace(
        is_wearable=True, items=[draft, draft], reason="fixture"
    ))
    first_upload = ik.upload_file

    def upload(**kwargs):
        if ik.uploaded_files:
            raise RuntimeError("CDN unavailable")
        return first_upload(**kwargs)

    ik.upload_file = upload
    app.dependency_overrides[verify_firebase_token] = lambda: FirebaseIdentity(uid="fb-1", email="user1@gmail.com")
    app.dependency_overrides[get_clients] = lambda: ServiceClients(supabase=db, imagekit=ik)
    app.dependency_overrides[media._resolve_optional_imagekit] = lambda: ik
    app.dependency_overrides[get_garment_classifier] = lambda: object()
    try:
        with TestClient(app, headers={"X-AI-Consent": "true"}) as client:
            result = client.post("/media/isolate-and-classify?auto_save=true",
                                 files={"file": ("test.jpg", _make_jpeg_bytes(), "image/jpeg")})
        assert result.status_code == 503
        assert len(ik.uploaded_files) == 1
        assert ik.deleted_file_ids == ["ik-new-1"]
        assert db.tables["wardrobe_items"] == []
    finally:
        app.dependency_overrides.clear()

def test_preview_expiry_and_cleanup(tmp_path, monkeypatch):
    import os
    import time
    from app.services import media_storage as media

    monkeypatch.setattr(media, "get_media_storage_dir", lambda: tmp_path)
    old = time.time() - media.PREVIEW_TTL_SECONDS - 1
    expired = tmp_path / "iso_123456789abc.png"
    unrelated = tmp_path / "iso_archive.png"
    for path in (expired, unrelated):
        path.write_bytes(b"old")
        os.utime(path, (old, old))
    fresh = media.save_png(b"preview")
    assert not expired.exists()
    assert unrelated.read_bytes() == b"old"
    assert media.load_png(fresh) == b"preview"
    os.utime(tmp_path / fresh, (old, old))
    assert media.load_png(fresh) is None
    assert not (tmp_path / fresh).exists()
