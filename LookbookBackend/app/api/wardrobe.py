from fastapi import APIRouter, Depends, HTTPException, Query, status
from supabase import Client as SupabaseClient

from app.core.auth import get_clients, get_current_user_record, get_supabase
from app.core.clients import ServiceClients
from app.schemas.models import (
    Category,
    WardrobeBatchCreate,
    WardrobeByCategoryResponse,
    WardrobeItemCreate,
    WardrobeItemResponse,
    WardrobeItemUpdate,
)

router = APIRouter(prefix="/wardrobe", tags=["wardrobe"])

SMALL_CATEGORIES_ORDER = (
    Category.TOPS.value,
    Category.OUTERWEAR.value,
    Category.BOTTOMS.value,
    Category.DRESSES.value,
    Category.SHOES.value,
    Category.ACCESSORIES.value,
)


def _raise_on_wardrobe_db_error(exc: Exception) -> None:
    msg = str(exc)
    if "23514" in msg or "wardrobe_items_category_check" in msg:
        raise HTTPException(
            status_code=status.HTTP_500_INTERNAL_SERVER_ERROR,
            detail=(
                "Database schema is missing ACCESSORIES category support (check constraint 23514). "
                "Apply sql/002_accessories_and_flatlay.sql to Supabase."
            ),
        ) from exc
    raise exc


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


@router.get("/by-category", response_model=WardrobeByCategoryResponse)
def list_wardrobe_by_category(
    user: dict = Depends(get_current_user_record),
    supabase: SupabaseClient = Depends(get_supabase),
):
    """List authenticated user's wardrobe items grouped by small garment category."""
    res = (
        supabase.table("wardrobe_items")
        .select("*")
        .eq("user_id", user["id"])
        .order("created_at", desc=True)
        .execute()
    )
    rows = res.data or []
    grouped: dict[str, list[dict]] = {cat: [] for cat in SMALL_CATEGORIES_ORDER}
    for row in rows:
        cat = str(row.get("category") or Category.UNKNOWN.value).upper()
        if cat not in grouped:
            grouped[cat] = []
        grouped[cat].append(row)
    return WardrobeByCategoryResponse(total_count=len(rows), categories=grouped)


@router.post("", response_model=WardrobeItemResponse, status_code=status.HTTP_201_CREATED)
def create_wardrobe_item(
    payload: WardrobeItemCreate,
    user: dict = Depends(get_current_user_record),
    supabase: SupabaseClient = Depends(get_supabase),
):
    """Create a new wardrobe item for the authenticated user."""
    if payload.category == Category.UNKNOWN:
        raise HTTPException(
            status_code=status.HTTP_422_UNPROCESSABLE_CONTENT,
            detail="Cannot save item with UNKNOWN category.",
        )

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
    try:
        res = supabase.table("wardrobe_items").insert(row).execute()
    except Exception as exc:
        _raise_on_wardrobe_db_error(exc)
    if not res.data:
        raise HTTPException(
            status_code=status.HTTP_500_INTERNAL_SERVER_ERROR,
            detail="Failed to save wardrobe item.",
        )
    return res.data[0]


@router.post("/batch", response_model=list[WardrobeItemResponse], status_code=status.HTTP_201_CREATED)
def create_wardrobe_batch(
    payload: WardrobeBatchCreate,
    user: dict = Depends(get_current_user_record),
    supabase: SupabaseClient = Depends(get_supabase),
):
    """Create 1..20 wardrobe items in one batch for the authenticated user."""
    for idx, item in enumerate(payload.items):
        if item.category == Category.UNKNOWN:
            raise HTTPException(
                status_code=status.HTTP_422_UNPROCESSABLE_CONTENT,
                detail=f"Cannot save item at index {idx} with UNKNOWN category.",
            )

    created: list[dict] = []
    for item in payload.items:
        row = {
            "user_id": user["id"],
            "name": item.name.strip(),
            "brand": item.brand.strip(),
            "size": item.size.strip(),
            "category": item.category.value,
            "colour": item.colour.value,
            "pattern": item.pattern.value,
            "formality": item.formality.value,
            "vibes": [v.value for v in item.vibes],
            "image_url": item.image_url,
            "imagekit_file_id": item.imagekit_file_id,
        }
        try:
            res = supabase.table("wardrobe_items").insert(row).execute()
        except Exception as exc:
            _raise_on_wardrobe_db_error(exc)
        if not res.data:
            raise HTTPException(
                status_code=status.HTTP_500_INTERNAL_SERVER_ERROR,
                detail="Failed to save wardrobe batch item.",
            )
        created.append(res.data[0])
    return created


@router.patch("/{item_id}", response_model=WardrobeItemResponse)
def update_wardrobe_item(
    item_id: str,
    payload: WardrobeItemUpdate,
    user: dict = Depends(get_current_user_record),
    supabase: SupabaseClient = Depends(get_supabase),
):
    """Update a wardrobe item owned by the authenticated user."""
    if payload.category == Category.UNKNOWN:
        raise HTTPException(
            status_code=status.HTTP_422_UNPROCESSABLE_CONTENT,
            detail="Cannot update item to UNKNOWN category.",
        )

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

    try:
        res = (
            supabase.table("wardrobe_items")
            .update(updates)
            .eq("id", item_id)
            .eq("user_id", user["id"])
            .execute()
        )
    except Exception as exc:
        _raise_on_wardrobe_db_error(exc)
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
