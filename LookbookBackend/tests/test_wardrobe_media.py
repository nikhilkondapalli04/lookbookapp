from types import SimpleNamespace

from fastapi.testclient import TestClient

from app.api.media import get_imagekit
from app.core.auth import FirebaseIdentity, get_clients, get_supabase, verify_firebase_token
from app.core.clients import ServiceClients
from app.main import app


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

    def get_authentication_parameters(self):
        return {"token": "tok-123", "expire": 9999999999, "signature": "sig-abc"}

    def delete_file(self, file_id: str):
        self.deleted_file_ids.append(file_id)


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
