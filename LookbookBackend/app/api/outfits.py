from datetime import date

from fastapi import APIRouter, Depends, HTTPException, Query, status
from supabase import Client as SupabaseClient

from app.core.auth import get_current_user_record, get_supabase
from app.schemas.models import WornLogCreate, WornLogResponse

router = APIRouter(prefix="/outfits", tags=["outfits"])


@router.post("/log-worn", response_model=WornLogResponse, status_code=status.HTTP_201_CREATED)
def log_worn_outfit(
    payload: WornLogCreate,
    user: dict = Depends(get_current_user_record),
    supabase: SupabaseClient = Depends(get_supabase),
):
    """Record an outfit worn by the authenticated user."""
    ids = set(payload.item_ids)
    if not ids or len(ids) > 20:
        raise HTTPException(422, "Select between 1 and 20 wardrobe items.")
    owned = (supabase.table("wardrobe_items").select("id").eq("user_id", user["id"])
             .in_("id", list(ids)).execute())
    if {str(item["id"]) for item in owned.data or []} != ids:
        raise HTTPException(422, "One or more items are unavailable.")
    row = {
        "user_id": user["id"],
        "outfit_id": payload.outfit_id.strip(),
        "item_ids": payload.item_ids,
        "occasion": payload.occasion.value,
        "worn_date": (payload.worn_date or date.today()).isoformat(),
    }
    res = supabase.table("worn_logs").insert(row).execute()
    if not res.data:
        raise HTTPException(
            status_code=status.HTTP_500_INTERNAL_SERVER_ERROR,
            detail="Failed to save worn outfit log.",
        )
    return res.data[0]


@router.get("/history", response_model=list[WornLogResponse])
def get_worn_history(
    limit: int = Query(default=20, ge=1, le=100),
    user: dict = Depends(get_current_user_record),
    supabase: SupabaseClient = Depends(get_supabase),
):
    """Return recent worn-outfit logs for the authenticated user."""
    res = (
        supabase.table("worn_logs")
        .select("*")
        .eq("user_id", user["id"])
        .order("worn_date", desc=True)
        .limit(limit)
        .execute()
    )
    return res.data or []
