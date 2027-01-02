from functools import lru_cache
from typing import Literal

from pydantic_settings import BaseSettings, SettingsConfigDict


class Settings(BaseSettings):
    """Runtime configuration loaded from environment variables or .env."""

    model_config = SettingsConfigDict(
        env_file=".env",
        env_file_encoding="utf-8",
        extra="ignore",
    )

    support_email: str = "nikhilkondapalli31@gmail.com"
    app_env: str = "development"

    # Firebase Admin (file path locally, or raw JSON string in Vercel env vars)
    firebase_credentials_path: str = ""
    firebase_credentials_json: str = ""

    # Supabase
    supabase_url: str = ""
    supabase_service_role_key: str = ""

    # ImageKit
    imagekit_public_key: str = ""
    imagekit_private_key: str = ""
    imagekit_url_endpoint: str = ""

    # AI Recommendations (OpenAI / Anthropic / Gemini)
    ai_provider: Literal["openai", "anthropic", "gemini"] = "openai"
    openai_api_key: str = ""
    openai_model: str = "gpt-4o-mini"
    openai_base_url: str = ""
    anthropic_api_key: str = ""
    anthropic_model: str = "claude-3-5-sonnet-latest"
    gemini_api_key: str = ""
    gemini_model: str = "gemini-2.5-flash"
    gemini_interactions_url: str = "https://generativelanguage.googleapis.com/v1beta/interactions"

    # Local Garment Classifier
    classifier_model_path: str = "app/ml/artifacts/garment_classifier.pt"
    classifier_meta_path: str = "app/ml/artifacts/garment_classifier_meta.json"
    classifier_threshold_override: float | None = None

    # Processed Flat-Lay Media Storage
    media_storage_dir: str = "data/processed_media"


@lru_cache
def get_settings() -> Settings:
    return Settings()
