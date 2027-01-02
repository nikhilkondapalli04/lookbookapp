import json
from types import SimpleNamespace

from fastapi.testclient import TestClient

from app.core.auth import FirebaseIdentity, get_clients, get_supabase, verify_firebase_token
from app.core.clients import ServiceClients
from app.core.config import get_settings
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

    def eq(self, col: str, val):
        self._filters[col] = val
        return self

    def in_(self, column, values):
        self._rows = [row for row in self._rows if row[column] in values]
        return self

    def order(self, *_args, **_kwargs):
        return self

    def limit(self, _n: int):
        return self

    def execute(self):
        if self._op == "insert":
            new_row = {"id": f"log-{len(self._rows) + 1}", **self._payload}
            self._rows.append(new_row)
            return SimpleNamespace(data=[new_row])
        if self._op == "select":
            matches = [
                r for r in self._rows
                if all(r.get(k) == v for k, v in self._filters.items())
            ]
            return SimpleNamespace(data=matches)
        return SimpleNamespace(data=[])


class FakeSupabase:
    def __init__(self):
        self.tables = {
            "users": [
                {
                    "id": "u1",
                    "firebase_uid": "fb-1",
                    "email": "ava@gmail.com",
                    "name": "Ava",
                    "height_cm": 165,
                    "weight_kg": 60.0,
                    "face_color_label": "Medium",
                    "face_color_hex": "#C8917A",
                    "style": "Minimalist & Neutral",
                }
            ],
            "wardrobe_items": [
                {
                    "id": "w-top",
                    "user_id": "u1",
                    "name": "Crisp Linen Shirt",
                    "brand": "",
                    "size": "",
                    "category": "TOPS",
                    "colour": "WHITE",
                    "pattern": "SOLID",
                    "formality": "SMART_CASUAL",
                    "vibes": ["MINIMALIST", "SMART"],
                    "image_url": None,
                    "imagekit_file_id": None,
                },
                {
                    "id": "w-bot",
                    "user_id": "u1",
                    "name": "Tailored Trousers",
                    "brand": "",
                    "size": "",
                    "category": "BOTTOMS",
                    "colour": "NAVY",
                    "pattern": "SOLID",
                    "formality": "FORMAL",
                    "vibes": ["SMART"],
                    "image_url": None,
                    "imagekit_file_id": None,
                },
            ],
            "worn_logs": [],
        }

    def table(self, name: str):
        return FakeTable(self.tables[name])


class FakeOpenAIClient:
    def __init__(self, payload: dict | None = None, should_fail: bool = False):
        self._payload = payload or {}
        self._should_fail = should_fail
        self.chat = SimpleNamespace(
            completions=SimpleNamespace(create=self._create)
        )

    def _create(self, **_kwargs):
        if self._should_fail:
            raise RuntimeError("OpenAI timeout")
        content = json.dumps(self._payload)
        return SimpleNamespace(choices=[SimpleNamespace(message=SimpleNamespace(content=content))])


def test_worn_history_log_and_fetch():
    fake_db = FakeSupabase()
    app.dependency_overrides[verify_firebase_token] = lambda: FirebaseIdentity(
        uid="fb-1", email="ava@gmail.com"
    )
    app.dependency_overrides[get_supabase] = lambda: fake_db
    try:
        with TestClient(app, headers={"X-AI-Consent": "true"}) as client:
            res_post = client.post(
                "/outfits/log-worn",
                json={
                    "outfit_id": "rec-w-top-w-bot",
                    "item_ids": ["w-top", "w-bot"],
                    "occasion": "WORK",
                },
            )
            assert res_post.status_code == 201
            assert res_post.json()["outfit_id"] == "rec-w-top-w-bot"

            res_hist = client.get("/outfits/history")
            assert res_hist.status_code == 200
            assert len(res_hist.json()) == 1
    finally:
        app.dependency_overrides.clear()
        get_settings.cache_clear()


def test_recommendations_ai_and_fallback(monkeypatch):
    monkeypatch.setenv("AI_PROVIDER", "openai")
    get_settings.cache_clear()
    fake_db = FakeSupabase()
    app.dependency_overrides[verify_firebase_token] = lambda: FirebaseIdentity(
        uid="fb-1", email="ava@gmail.com"
    )
    app.dependency_overrides[get_supabase] = lambda: fake_db

    # 1. Mocked OpenAI response
    fake_ai = FakeOpenAIClient(
        payload={
            "outfits": [
                {
                    "title": "Linen & Navy Work Fit",
                    "item_ids": ["w-top", "w-bot", "non-existent-id"],
                    "score": {"completeness": 30, "colour": 20, "formality": 24, "vibe": 10},
                    "why_it_works": ["Crisp white + navy neutral pairing for Work."],
                }
            ]
        }
    )
    app.dependency_overrides[get_clients] = lambda: ServiceClients(
        firebase_ready=True, supabase=fake_db, openai=fake_ai
    )
    try:
        with TestClient(app, headers={"X-AI-Consent": "true"}) as client:
            res_ai = client.post("/recommendations", json={"occasion": "WORK", "vibe": "SMART"})
            assert res_ai.status_code == 200
            body = res_ai.json()
            assert body["source"] == "ai:openai"
            assert len(body["outfits"]) == 1
            assert len(body["outfits"][0]["items"]) == 2
            assert body["outfits"][0]["match_percent"] == 84

            # 2. Provider failure -> graceful fallback
            app.dependency_overrides[get_clients] = lambda: ServiceClients(
                firebase_ready=True,
                supabase=fake_db,
                openai=FakeOpenAIClient(should_fail=True),
            )
            res_fb = client.post("/recommendations", json={"occasion": "WORK"})
            assert res_fb.status_code == 200
            fb_body = res_fb.json()
            assert fb_body["source"] == "rule_fallback"
            assert len(fb_body["outfits"]) == 1
            assert fb_body["outfits"][0]["score"]["completeness"] == 30
    finally:
        app.dependency_overrides.clear()
        get_settings.cache_clear()
