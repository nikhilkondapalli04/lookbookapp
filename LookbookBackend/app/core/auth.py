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
        decoded = fb_auth.verify_id_token(credentials.credentials)
    except Exception:
        raise HTTPException(
            status_code=status.HTTP_401_UNAUTHORIZED,
            detail="Invalid or expired Firebase ID token.",
            headers={"WWW-Authenticate": "Bearer"},
        )

    email = (decoded.get("email") or "").strip().lower()
    if not email:
        raise HTTPException(
            status_code=status.HTTP_401_UNAUTHORIZED,
            detail="Firebase token does not contain an email address.",
        )

    return FirebaseIdentity(
        uid=decoded["uid"],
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
