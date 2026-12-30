from __future__ import annotations

import logging
import re
import tempfile
import uuid
from pathlib import Path

from app.core.config import get_settings

logger = logging.getLogger("lookbook.media_storage")

BACKEND_ROOT = Path(__file__).resolve().parents[2]
SAFE_PNG_ID_RE = re.compile(r"^[a-zA-Z0-9_-]+\.png$")


def _is_dir_writable(target: Path) -> bool:
    try:
        target.mkdir(parents=True, exist_ok=True)
        probe = target / f".probe_{uuid.uuid4().hex}"
        probe.write_bytes(b"ok")
        probe.unlink(missing_ok=True)
        return True
    except OSError:
        return False


def get_media_storage_dir() -> Path:
    """Resolve the processed media directory, falling back to tempfile.gettempdir() if read-only."""
    settings = get_settings()
    configured = Path(settings.media_storage_dir)
    if not configured.is_absolute():
        configured = BACKEND_ROOT / configured

    if _is_dir_writable(configured):
        return configured

    fallback = Path(tempfile.gettempdir()) / "lookbook_media"
    fallback.mkdir(parents=True, exist_ok=True)
    logger.info(
        "Configured media_storage_dir %s is not writable; using fallback %s",
        configured,
        fallback,
    )
    return fallback


def is_valid_media_file_id(file_id: str) -> bool:
    return bool(file_id and SAFE_PNG_ID_RE.fullmatch(file_id))


def save_png(png_bytes: bytes, prefix: str = "iso") -> str:
    """Persist PNG bytes under a safe generated filename and return the file_id."""
    safe_prefix = re.sub(r"[^a-zA-Z0-9_-]", "", prefix) or "iso"
    file_id = f"{safe_prefix}_{uuid.uuid4().hex[:12]}.png"
    target_dir = get_media_storage_dir()
    (target_dir / file_id).write_bytes(png_bytes)
    return file_id


def load_png(file_id: str) -> bytes | None:
    """Load PNG bytes by validated file_id, or return None if invalid/missing."""
    if not is_valid_media_file_id(file_id):
        return None
    target_dir = get_media_storage_dir()
    candidate = (target_dir / file_id).resolve()
    try:
        candidate.relative_to(target_dir.resolve())
    except ValueError:
        return None
    if not candidate.is_file():
        return None
    try:
        return candidate.read_bytes()
    except OSError:
        return None
