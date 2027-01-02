from __future__ import annotations

import hashlib
import logging
import re
import tempfile
import time
import uuid
from pathlib import Path

from app.core.config import get_settings

logger = logging.getLogger("lookbook.media_storage")

BACKEND_ROOT = Path(__file__).resolve().parents[2]
PREVIEW_TTL_SECONDS = 24 * 60 * 60
PREVIEW_NAME = re.compile(r"iso_(?:[0-9a-f]{64}_)?(?:[0-9a-f]{12}|[0-9a-f]{32})\.png")
_last_sweep: dict[Path, float] = {}


def _expired(path: Path, now: float) -> bool:
    return bool(PREVIEW_NAME.fullmatch(path.name)) and now - path.lstat().st_mtime >= PREVIEW_TTL_SECONDS


def _sweep_previews(directory: Path) -> None:
    now = time.time()
    if now - _last_sweep.get(directory, 0) < 600:
        return
    _last_sweep[directory] = now
    try:
        for path in directory.glob("iso_*.png"):
            try:
                if not path.is_symlink() and _expired(path, now):
                    path.unlink(missing_ok=True)
            except OSError:
                logger.warning("Could not remove expired preview %s", path.name)
    except OSError:
        logger.warning("Cannot scan preview directory")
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


def owner_prefix(uid: str) -> str:
    return "iso_" + hashlib.sha256(uid.encode()).hexdigest() + "_"


def purge_previews(uid: str) -> None:
    for path in get_media_storage_dir().glob(owner_prefix(uid) + "*.png"):
        if PREVIEW_NAME.fullmatch(path.name) and not path.is_symlink():
            path.unlink(missing_ok=True)


def save_png(png_bytes: bytes, prefix: str = "iso", *, uid: str | None = None) -> str:
    """Persist PNG bytes under a safe generated filename and return the file_id."""
    safe_prefix = re.sub(r"[^a-zA-Z0-9_-]", "", prefix) or "iso"
    stem = owner_prefix(uid) if uid else safe_prefix + "_"
    file_id = f"{stem}{uuid.uuid4().hex}.png"
    target_dir = get_media_storage_dir()
    _sweep_previews(target_dir)
    (target_dir / file_id).write_bytes(png_bytes)
    return file_id


def load_png(file_id: str) -> bytes | None:
    """Load PNG bytes by validated file_id, or return None if invalid/missing."""
    if not is_valid_media_file_id(file_id):
        return None
    target_dir = get_media_storage_dir()
    candidate = target_dir / file_id
    try:
        if candidate.is_symlink():
            return None
        if _expired(candidate, time.time()):
            candidate.unlink(missing_ok=True)
            return None
    except OSError:
        return None
    candidate = candidate.resolve()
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
