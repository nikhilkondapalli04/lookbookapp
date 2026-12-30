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

    def insert(self, row: dict):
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
            new_row = {"id": f"item-{len(self._rows) + 1}", **self._payload}
            self._rows.append(new_row)
            return SimpleNamespace(data=[new_row])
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
        return SimpleNamespace(url=f"https://ik.imagekit.io/demo/{file_name}", file_id="ik-new-1")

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


def test_imagekit_auth_returns_user_folder():
    fake_ik = FakeImageKit()
    app.dependency_overrides[verify_firebase_token] = lambda: FirebaseIdentity(
        uid="fb-1", email="user1@gmail.com"
    )
    app.dependency_overrides[get_imagekit] = lambda: fake_ik
    try:
        with TestClient(app) as client:
            res = client.get("/media/imagekit-auth")
        assert res.status_code == 200
        body = res.json()
        assert body["token"] == "tok-123"
        assert body["folder"] == "/lookbook/fb-1"
    finally:
        app.dependency_overrides.clear()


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
        with TestClient(app) as client:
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
                    "image_url": "https://ik.imagekit.io/demo/shirt.jpg",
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
        with TestClient(app) as client:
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
        with TestClient(app) as client:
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
        with TestClient(app) as client:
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
        with TestClient(app) as client:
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
        with TestClient(app) as client:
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
        with TestClient(app) as client:
            res = client.post(
                "/media/upload",
                files={"file": ("dress.jpg", valid_jpeg, "image/jpeg")},
            )
        assert res.status_code == 200
        body = res.json()
        assert body["image_url"] == "https://ik.imagekit.io/demo/dress.jpg"
        assert fake_ik.uploaded_files == ["dress.jpg"]
    finally:
        app.dependency_overrides.clear()


def test_wardrobe_rejects_unknown_category_with_422():
    fake_db = FakeSupabase()
    app.dependency_overrides[verify_firebase_token] = lambda: FirebaseIdentity(
        uid="fb-1", email="user1@gmail.com"
    )
    app.dependency_overrides[get_supabase] = lambda: fake_db
    try:
        with TestClient(app) as client:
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
