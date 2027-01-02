import time
from unittest.mock import Mock

import pytest
from fastapi import HTTPException
from fastapi.testclient import TestClient
from app.api import users
from app.core.auth import FirebaseIdentity, enforce_budget, verify_firebase_token
from app.core.clients import ServiceClients
from app.main import app
from app.services import media_storage


def test_private_previews(tmp_path, monkeypatch):
    monkeypatch.setattr(media_storage, "get_media_storage_dir", lambda: tmp_path)
    photo = media_storage.save_png(b"test", uid="owner")
    url = "/media/files/" + photo
    with TestClient(app) as client:
        assert client.get(url).status_code == 401
        try:
            app.dependency_overrides[verify_firebase_token] = lambda: FirebaseIdentity("other", "a@b.co")
            assert client.get(url).status_code == 404
            app.dependency_overrides[verify_firebase_token] = lambda: FirebaseIdentity("owner", "a@b.co")
            result = client.get(url)
            assert result.content == b"test" and "no-store" in result.headers["cache-control"]
            media_storage.purge_previews("owner")
            assert client.get(url).status_code == 404
        finally:
            app.dependency_overrides.pop(verify_firebase_token, None)


def test_delete_requires_fresh_auth_and_orders_cleanup(monkeypatch):
    db, cdn, auth, purge = Mock(), Mock(), Mock(), Mock()
    monkeypatch.setattr(users.firebase_auth, "delete_user", auth)
    monkeypatch.setattr(users, "purge_previews", purge)
    user = FirebaseIdentity("uid1", "user@example.com")
    clients = ServiceClients(imagekit=cdn)
    with pytest.raises(HTTPException) as stale:
        users.delete_account(user, db, clients)
    assert stale.value.status_code == 403
    cdn.delete_folder.assert_not_called()
    user.auth_time = int(time.time())
    cdn.delete_folder.side_effect = RuntimeError()
    with pytest.raises(HTTPException) as failed:
        users.delete_account(user, db, clients)
    assert failed.value.status_code == 503
    db.table.assert_not_called()
    auth.assert_not_called()
    cdn.delete_folder.side_effect = None
    users.delete_account(user, db, clients)
    assert cdn.delete_folder.call_args.kwargs["options"].folder_path == "/lookbook/uid1"
    purge.assert_called_once_with("uid1")
    db.table.return_value.delete.return_value.eq.assert_called_once_with("firebase_uid", "uid1")
    auth.assert_called_once_with("uid1")


def test_public_policy_and_private_account():
    with TestClient(app) as client:
        for path in ("/privacy", "/delete-account"):
            assert "Delete your account" in client.get(path).text
        assert client.delete("/users/me").status_code == 401


def test_expensive_calls_are_limited_per_account():
    for _ in range(40):
        enforce_budget("quota-test")
    with pytest.raises(HTTPException) as limit:
        enforce_budget("quota-test")
    assert limit.value.status_code == 429
    enforce_budget("independent-user")


def test_default_recommendations_do_not_forward_provider_credentials(monkeypatch):
    from app.api import recommendations
    from app.core.auth import get_clients, get_current_user_record, get_supabase
    db = Mock()
    captured = []
    def stub(**kwargs):
        captured.append(kwargs["clients"].gemini_api_key)
        return "rules", []
    monkeypatch.setattr(recommendations, "recommend_outfits", stub)
    with TestClient(app) as client:
        try:
            app.dependency_overrides[get_current_user_record] = lambda: {"id": "a"}
            app.dependency_overrides[get_clients] = lambda: ServiceClients(gemini_api_key="fake")
            app.dependency_overrides[get_supabase] = lambda: db
            assert client.post("/recommendations", json={}).status_code == 200
            assert client.post("/recommendations", json={}, headers={"X-AI-Consent": "true"}).status_code == 200
            assert captured == [None, "fake"]
        finally:
            app.dependency_overrides.clear()


def test_cdn_scope(monkeypatch):
    from app.api import wardrobe
    from types import SimpleNamespace
    monkeypatch.setattr(wardrobe, "get_settings", lambda: SimpleNamespace(
        app_env="production", imagekit_url_endpoint="https://ik.imagekit.io/store"))
    user = {"firebase_uid": "owner"}
    item = SimpleNamespace(image_url="https://ik.imagekit.io/store/lookbook/owner/coat.png")
    wardrobe.validate_media_owner(item, user)
    for url in ["https://ik.imagekit.io/store/lookbook/other/coat.png",
                "https://example.com/store/lookbook/owner/coat.png",
                "https://ik.imagekit.io/store/lookbook/owner/%2e%2e/other/coat.png"]:
        item.image_url = url
        with pytest.raises(HTTPException):
            wardrobe.validate_media_owner(item, user)


def test_retry_preserves_wardrobe_identity():
    from app.api.wardrobe import create_wardrobe_batch, create_wardrobe_item
    from app.schemas.models import WardrobeBatchCreate, WardrobeItemCreate
    from uuid import uuid4
    db = Mock()
    user = {"id": str(uuid4())}
    client_id = uuid4()
    item = WardrobeItemCreate(name="Coat", category="OUTERWEAR", colour="BLACK", client_id=str(client_id))
    table = db.table.return_value
    lookup = table.select.return_value.eq.return_value
    lookup.in_.return_value.execute.side_effect = lambda: Mock(data=table.upsert.call_args.args[0])
    batch = create_wardrobe_batch(WardrobeBatchCreate(items=[item]), user, db)
    lookup.eq.return_value.limit.return_value.execute.return_value.data = batch
    create_wardrobe_item(item, client_id, user, db)
    assert table.upsert.call_args.args[0]["id"] == batch[0]["id"]
    assert table.upsert.call_args.kwargs["ignore_duplicates"] is True
