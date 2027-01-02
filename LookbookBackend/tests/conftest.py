import pytest

from app.core.config import get_settings


@pytest.fixture(autouse=True)
def test_cdn(monkeypatch):
    """Never use a developer's private CDN endpoint for synthetic wardrobe fixtures."""
    monkeypatch.setenv("IMAGEKIT_URL_ENDPOINT", "https://ik.imagekit.io/demo")
    get_settings.cache_clear()
    yield
    get_settings.cache_clear()
