from fastapi import APIRouter, Depends, HTTPException, status
from supabase import Client as SupabaseClient

from app.core.auth import (
    FirebaseIdentity,
    get_current_user_record,
    get_supabase,
    verify_firebase_token,
)
from app.schemas.models import UserProfileResponse, UserSyncRequest, UserUpdateRequest

router = APIRouter(prefix="/users", tags=["users"])


@router.post("/sync", response_model=UserProfileResponse)
def sync_user(
    payload: UserSyncRequest,
    identity: FirebaseIdentity = Depends(verify_firebase_token),
    supabase: SupabaseClient = Depends(get_supabase),
):
    """Upsert the authenticated Firebase user's profile in Supabase."""
    row = {
        "firebase_uid": identity.uid,
        "email": identity.email,
        "name": payload.name.strip(),
        "height_cm": payload.height_cm,
        "weight_kg": payload.weight_kg,
        "face_color_label": payload.face_color_label,
        "face_color_hex": payload.face_color_hex,
        "style": payload.style,
    }
    res = (
        supabase.table("users")
        .upsert(row, on_conflict="firebase_uid")
        .execute()
    )
    if not res.data:
        raise HTTPException(
            status_code=status.HTTP_500_INTERNAL_SERVER_ERROR,
            detail="Failed to sync user profile.",
        )
    return res.data[0]


@router.get("/me", response_model=UserProfileResponse)
def get_me(user: dict = Depends(get_current_user_record)):
    """Return the authenticated user's profile."""
    return user


@router.patch("/me", response_model=UserProfileResponse)
def update_me(
    payload: UserUpdateRequest,
    user: dict = Depends(get_current_user_record),
    supabase: SupabaseClient = Depends(get_supabase),
):
    """Update profile fields for the authenticated user."""
    updates = payload.model_dump(exclude_none=True)
    if "name" in updates:
        updates["name"] = updates["name"].strip()
    if not updates:
        return user

    res = (
        supabase.table("users")
        .update(updates)
        .eq("id", user["id"])
        .execute()
    )
    if not res.data:
        raise HTTPException(
            status_code=status.HTTP_500_INTERNAL_SERVER_ERROR,
            detail="Failed to update user profile.",
        )
    return res.data[0]
