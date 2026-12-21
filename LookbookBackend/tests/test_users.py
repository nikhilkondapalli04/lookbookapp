from types import SimpleNamespace

from fastapi.testclient import TestClient

from app.core.auth import FirebaseIdentity, get_supabase, verify_firebase_token
from app.main import app


class FakeTable:
    def __init__(self, rows: dict[str, dict]):
        self._rows = rows
        self._op = None
        self._payload = None
        self._filters = {}

    def select(self, *_args):
        self._op = "select"
        return self

    def upsert(self, row: dict, on_conflict: str = "firebase_uid"):
        self._op = "upsert"
        self._payload = row
        return self

    def update(self, updates: dict):
        self._op = "update"
        self._payload = updates
        return self

    def eq(self, col: str, val):
        self._filters[col] = val
        return self

    def limit(self, _n: int):
        return self

    def execute(self):
        if self._op == "upsert":
            uid = self._payload["firebase_uid"]
            existing = self._rows.get(uid, {"id": f"uuid-{uid}"})
            merged = {**existing, **self._payload}
            self._rows[uid] = merged
            return SimpleNamespace(data=[merged])
        if self._op == "select":
            matches = [
                r for r in self._rows.values()
                if all(r.get(k) == v for k, v in self._filters.items())
            ]
            return SimpleNamespace(data=matches)
        if self._op == "update":
            updated = []
            for uid, row in self._rows.items():
                if all(row.get(k) == v for k, v in self._filters.items()):
                    merged = {**row, **self._payload}
                    self._rows[uid] = merged
                    updated.append(merged)
            return SimpleNamespace(data=updated)
        return SimpleNamespace(data=[])


class FakeSupabase:
    def __init__(self):
        self.users_rows: dict[str, dict] = {}

    def table(self, name: str):
        assert name == "users"
        return FakeTable(self.users_rows)


def test_missing_token_returns_401():
    with TestClient(app) as client:
        res = client.get("/users/me")
    assert res.status_code == 401


def test_sync_get_and_patch_user():
    fake_db = FakeSupabase()
    fake_identity = FirebaseIdentity(uid="fb-123", email="ava@example.com", name="Ava")

    app.dependency_overrides[verify_firebase_token] = lambda: fake_identity
    app.dependency_overrides[get_supabase] = lambda: fake_db
    try:
        with TestClient(app) as client:
            # Before sync -> 404
            res_missing = client.get("/users/me")
            assert res_missing.status_code == 404

            # Sync user -> 200
            res_sync = client.post(
                "/users/sync",
                json={
                    "name": "Ava",
                    "height_cm": 165,
                    "weight_kg": 60.0,
                    "face_color_label": "Medium",
                    "face_color_hex": "#C8917A",
                    "style": "Minimalist & Neutral",
                },
            )
            assert res_sync.status_code == 200
            assert res_sync.json()["email"] == "ava@example.com"

            # Get me -> 200
            res_me = client.get("/users/me")
            assert res_me.status_code == 200
            assert res_me.json()["name"] == "Ava"

            # Patch me -> 200
            res_patch = client.patch("/users/me", json={"height_cm": 168, "style": "Smart"})
            assert res_patch.status_code == 200
            assert res_patch.json()["height_cm"] == 168
            assert res_patch.json()["style"] == "Smart"

            # Invalid height -> 422
            res_bad = client.patch("/users/me", json={"height_cm": 50})
            assert res_bad.status_code == 422
    finally:
        app.dependency_overrides.clear()
