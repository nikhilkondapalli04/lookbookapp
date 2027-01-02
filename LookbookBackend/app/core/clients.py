from __future__ import annotations

import json
import logging
from dataclasses import dataclass, field
from pathlib import Path
from typing import TYPE_CHECKING, Any

import firebase_admin
from firebase_admin import credentials as fb_credentials
from imagekitio import ImageKit
from supabase import Client as SupabaseClient
from supabase import create_client

from app.core.config import Settings

if TYPE_CHECKING:
    from anthropic import Anthropic
    from openai import OpenAI

logger = logging.getLogger("lookbook.clients")


@dataclass
class ServiceClients:
    """Holds initialized external SDK clients and their readiness status."""

    firebase_ready: bool = False
    supabase: SupabaseClient | None = None
    imagekit: ImageKit | None = None
    openai: OpenAI | None = None
    anthropic: Anthropic | None = None
    gemini_api_key: str | None = None
    status: dict[str, str] = field(default_factory=dict)


def _init_firebase(cred_path: str, cred_json: str = "") -> bool:
    if firebase_admin._apps:
        return True
    if cred_json.strip():
        try:
            info = json.loads(cred_json)
            firebase_admin.initialize_app(fb_credentials.Certificate(info))
            return True
        except Exception as exc:
            logger.warning("Failed to parse FIREBASE_CREDENTIALS_JSON: %s", type(exc).__name__)
            return False
    if not cred_path:
        return False
    path = Path(cred_path)
    if not path.is_file():
        logger.warning("Firebase credentials file not found at %s", cred_path)
        return False
    firebase_admin.initialize_app(fb_credentials.Certificate(str(path)))
    return True


def _init_supabase(url: str, key: str) -> SupabaseClient | None:
    if not url or not key:
        return None
    return create_client(url, key)


def _init_imagekit(public_key: str, private_key: str, url_endpoint: str) -> ImageKit | None:
    if not public_key or not private_key or not url_endpoint:
        return None
    return ImageKit(
        private_key=private_key,
        public_key=public_key,
        url_endpoint=url_endpoint,
    )


def init_clients(settings: Settings) -> ServiceClients:
    """Initialize Firebase, Supabase, ImageKit, and AI clients from settings."""
    clients = ServiceClients()

    clients.firebase_ready = _init_firebase(
        settings.firebase_credentials_path,
        settings.firebase_credentials_json,
    )
    clients.status["firebase"] = "ready" if clients.firebase_ready else "not_configured"

    try:
        clients.supabase = _init_supabase(settings.supabase_url, settings.supabase_service_role_key)
        clients.status["supabase"] = "ready" if clients.supabase else "not_configured"
    except Exception as exc:
        logger.warning("Supabase init failed: %s", type(exc).__name__)
        clients.status["supabase"] = "error"

    try:
        clients.imagekit = _init_imagekit(
            settings.imagekit_public_key,
            settings.imagekit_private_key,
            settings.imagekit_url_endpoint,
        )
        clients.status["imagekit"] = "ready" if clients.imagekit else "not_configured"
    except Exception as exc:
        logger.warning("ImageKit init failed: %s", type(exc).__name__)
        clients.status["imagekit"] = "error"

    if settings.openai_api_key:
        from openai import OpenAI

        kwargs = {"api_key": settings.openai_api_key}
        if settings.openai_base_url:
            kwargs["base_url"] = settings.openai_base_url
        clients.openai = OpenAI(**kwargs)
    if settings.anthropic_api_key:
        from anthropic import Anthropic

        clients.anthropic = Anthropic(api_key=settings.anthropic_api_key)
    if settings.gemini_api_key:
        clients.gemini_api_key = settings.gemini_api_key

    ai_ready = (
        (settings.ai_provider == "openai" and clients.openai is not None)
        or (settings.ai_provider == "anthropic" and clients.anthropic is not None)
        or (settings.ai_provider == "gemini" and bool(clients.gemini_api_key))
    )
    clients.status["ai"] = f"{settings.ai_provider}:ready" if ai_ready else f"{settings.ai_provider}:not_configured"

    logger.info("Service clients status: %s", clients.status)
    return clients
