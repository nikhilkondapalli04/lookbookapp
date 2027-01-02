from collections import OrderedDict
from threading import Lock
from time import monotonic
import re
from dataclasses import dataclass

from fastapi import Depends, HTTPException, Request, status
from fastapi.security import HTTPAuthorizationCredentials, HTTPBearer
from firebase_admin import auth as fb_auth
from supabase import Client as SupabaseClient

from app.core.clients import ServiceClients, init_clients
from app.core.config import get_settings

bearer_scheme = HTTPBearer(auto_error=False)


@dataclass
class FirebaseIdentity:
    uid: str
    email: str
    name: str | None = None
    auth_time: int = 0


def get_clients(request: Request) -> ServiceClients:
    clients: ServiceClients | None = getattr(request.app.state, "clients", None)
    if clients is None:
        clients = init_clients(get_settings())
        request.app.state.clients = clients
    return clients


def get_supabase(clients: ServiceClients = Depends(get_clients)) -> SupabaseClient:
    if clients.supabase is None:
        raise HTTPException(
            status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
            detail="Supabase is not configured. Check SUPABASE_URL and SUPABASE_SERVICE_ROLE_KEY.",
        )
    return clients.supabase


def verify_firebase_token(
    request: Request,
    credentials: HTTPAuthorizationCredentials | None = Depends(bearer_scheme),
    clients: ServiceClients = Depends(get_clients),
) -> FirebaseIdentity:
    if credentials is None or not credentials.credentials:
        raise HTTPException(
            status_code=status.HTTP_401_UNAUTHORIZED,
            detail="Missing Authorization Bearer token.",
            headers={"WWW-Authenticate": "Bearer"},
        )
    if not clients.firebase_ready:
        raise HTTPException(
            status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
            detail="Firebase Admin SDK is not configured. Set FIREBASE_CREDENTIALS_PATH in .env.",
        )

    try:
        decoded = fb_auth.verify_id_token(credentials.credentials, check_revoked=True)
    except Exception:
        raise HTTPException(
            status_code=status.HTTP_401_UNAUTHORIZED,
            detail="Invalid or expired Firebase ID token.",
            headers={"WWW-Authenticate": "Bearer"},
        )

    uid = decoded.get("uid", "")
    if not re.fullmatch(r"[A-Za-z0-9_-]{1,128}", uid):
        raise HTTPException(401, "Unsupported account identifier.")
    if request.method == "POST" and request.url.path.startswith(("/media/", "/recommendations")):
        enforce_budget(uid)
    email = (decoded.get("email") or "").strip().lower()
    if not email:
        raise HTTPException(
            status_code=status.HTTP_401_UNAUTHORIZED,
            detail="Firebase token does not contain an email address.",
        )

    return FirebaseIdentity(
        uid=decoded["uid"],
        auth_time=int(decoded.get("auth_time", 0)),
        email=email,
        name=decoded.get("name"),
    )


def get_current_user_record(
    identity: FirebaseIdentity = Depends(verify_firebase_token),
    supabase: SupabaseClient = Depends(get_supabase),
) -> dict:
    res = (
        supabase.table("users")
        .select("*")
        .eq("firebase_uid", identity.uid)
        .limit(1)
        .execute()
    )
    if not res.data:
        raise HTTPException(
            status_code=status.HTTP_404_NOT_FOUND,
            detail="User profile not found. Call POST /users/sync first.",
        )
    return res.data[0]


# Per-process burst limit. Configure a shared edge quota for multiple instances.
_windows: OrderedDict[str, tuple[float, int]] = OrderedDict()
_lock = Lock()


def enforce_budget(uid: str) -> None:
    now = monotonic()
    with _lock:
        start, count = _windows.get(uid, (now, 0))
        if now - start >= 60:
            start, count = now, 0
        if count >= 40:
            raise HTTPException(429, "Please retry later.", headers={"Retry-After": "60"})
        _windows[uid] = (start, count + 1)
        _windows.move_to_end(uid)
        if len(_windows) > 10000:
            _windows.popitem(last=False)
