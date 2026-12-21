from fastapi import APIRouter, Depends, HTTPException, Query, status
from supabase import Client as SupabaseClient

from app.core.auth import get_clients, get_current_user_record, get_supabase
from app.core.clients import ServiceClients
from app.schemas.models import (
    Category,
    WardrobeItemCreate,
    WardrobeItemResponse,
    WardrobeItemUpdate,
)

router = APIRouter(prefix="/wardrobe", tags=["wardrobe"])


@router.get("", response_model=list[WardrobeItemResponse])
def list_wardrobe(
    category: Category | None = Query(default=None),
    user: dict = Depends(get_current_user_record),
    supabase: SupabaseClient = Depends(get_supabase),
):
    """List wardrobe items owned by the authenticated user."""
    query = supabase.table("wardrobe_items").select("*").eq("user_id", user["id"])
    if category is not None:
        query = query.eq("category", category.value)
    res = query.order("created_at", desc=True).execute()
    return res.data or []


@router.post("", response_model=WardrobeItemResponse, status_code=status.HTTP_201_CREATED)
def create_wardrobe_item(
    payload: WardrobeItemCreate,
    user: dict = Depends(get_current_user_record),
    supabase: SupabaseClient = Depends(get_supabase),
):
    """Create a new wardrobe item for the authenticated user."""
    row = {
        "user_id": user["id"],
        "name": payload.name.strip(),
        "brand": payload.brand.strip(),
        "size": payload.size.strip(),
        "category": payload.category.value,
        "colour": payload.colour.value,
        "pattern": payload.pattern.value,
        "formality": payload.formality.value,
        "vibes": [v.value for v in payload.vibes],
        "image_url": payload.image_url,
        "imagekit_file_id": payload.imagekit_file_id,
    }
    res = supabase.table("wardrobe_items").insert(row).execute()
    if not res.data:
        raise HTTPException(
            status_code=status.HTTP_500_INTERNAL_SERVER_ERROR,
            detail="Failed to save wardrobe item.",
        )
    return res.data[0]


@router.patch("/{item_id}", response_model=WardrobeItemResponse)
def update_wardrobe_item(
    item_id: str,
    payload: WardrobeItemUpdate,
    user: dict = Depends(get_current_user_record),
    supabase: SupabaseClient = Depends(get_supabase),
):
    """Update a wardrobe item owned by the authenticated user."""
    updates = {}
    raw = payload.model_dump(exclude_none=True)
    for k, v in raw.items():
        if k in {"category", "colour", "pattern", "formality"}:
            updates[k] = v.value
        elif k == "vibes":
            updates[k] = [item.value for item in v]
        elif isinstance(v, str):
            updates[k] = v.strip()
        else:
            updates[k] = v

    if not updates:
        res = (
            supabase.table("wardrobe_items")
            .select("*")
            .eq("id", item_id)
            .eq("user_id", user["id"])
            .limit(1)
            .execute()
        )
        if not res.data:
            raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Item not found.")
        return res.data[0]

    res = (
        supabase.table("wardrobe_items")
        .update(updates)
        .eq("id", item_id)
        .eq("user_id", user["id"])
        .execute()
    )
    if not res.data:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Item not found.")
    return res.data[0]


@router.delete("/{item_id}", status_code=status.HTTP_204_NO_CONTENT)
def delete_wardrobe_item(
    item_id: str,
    user: dict = Depends(get_current_user_record),
    supabase: SupabaseClient = Depends(get_supabase),
    clients: ServiceClients = Depends(get_clients),
):
    """Delete a wardrobe item and clean up its ImageKit file if present."""
    existing = (
        supabase.table("wardrobe_items")
        .select("*")
        .eq("id", item_id)
        .eq("user_id", user["id"])
        .limit(1)
        .execute()
    )
    if not existing.data:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Item not found.")

    file_id = existing.data[0].get("imagekit_file_id")
    supabase.table("wardrobe_items").delete().eq("id", item_id).eq("user_id", user["id"]).execute()

    if file_id and clients.imagekit is not None:
        try:
            clients.imagekit.delete_file(file_id=file_id)
        except Exception:
            # DB row is already deleted; do not fail the request on CDN cleanup error.
            pass
