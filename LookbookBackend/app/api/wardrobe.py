from urllib.parse import urlsplit, unquote
from app.core.config import get_settings
from uuid import UUID, uuid5
from fastapi import Header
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


def validate_media_owner(item, user: dict) -> None:
    """Only persist links in this account's configured CDN folder."""
    settings = get_settings()
    if not item.image_url and not item.imagekit_file_id:
        return
    endpoint = urlsplit(settings.imagekit_url_endpoint)
    url = urlsplit(item.image_url or "")
    uid = user.get("firebase_uid")
    path = unquote(url.path)
    prefix = endpoint.path.rstrip("/") + f"/lookbook/{uid}/"
    if (not uid or not endpoint.hostname or url.scheme != "https" or
            url.netloc.lower() != endpoint.netloc.lower() or not path.startswith(prefix)
            or ".." in path.split("/") or "%" in path or chr(92) in path):
        raise HTTPException(422, "Use a photo uploaded to your own wardrobe.")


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
    offset: int = Query(0, ge=0),
    limit: int | None = Query(None, ge=1, le=100),
    category: Category | None = Query(default=None),
    user: dict = Depends(get_current_user_record),
    supabase: SupabaseClient = Depends(get_supabase),
):
    """List wardrobe items owned by the authenticated user."""
    query = supabase.table("wardrobe_items").select("*").eq("user_id", user["id"])
    if category is not None:
        query = query.eq("category", category.value)
    query = query.order("created_at", desc=True)
    if limit is not None:
        query = query.order("id").range(offset, offset + limit - 1)
    res = query.execute()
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
    upload_id: UUID | None = Header(None, alias="X-Upload-ID"),
    user: dict = Depends(get_current_user_record),
    supabase: SupabaseClient = Depends(get_supabase),
):
    """Create a new wardrobe item for the authenticated user."""
    validate_media_owner(payload, user)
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
        table = supabase.table("wardrobe_items")
        if upload_id is None:
            res = table.insert(row).execute()
        else:
            row["id"] = str(uuid5(UUID(str(user["id"])), str(upload_id)))
            table.upsert(row, on_conflict="id", ignore_duplicates=True).execute()
            res = (supabase.table("wardrobe_items").select("*").eq("id", row["id"])
                   .eq("user_id", user["id"]).limit(1).execute())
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
        validate_media_owner(item, user)
        if item.category == Category.UNKNOWN:
            raise HTTPException(
                status_code=status.HTTP_422_UNPROCESSABLE_CONTENT,
                detail=f"Cannot save item at index {idx} with UNKNOWN category.",
            )

    rows: list[dict] = []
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
        if item.client_id:
            row["id"] = str(uuid5(UUID(str(user["id"])), item.client_id))
        rows.append(row)
    ids = [row["id"] for row in rows if "id" in row]
    if ids and (len(ids) != len(rows) or len(set(ids)) != len(ids)):
        raise HTTPException(422, "Provide distinct upload IDs for all items or none.")

    # A single PostgREST request runs the whole insert in one transaction.
    try:
        if ids:
            supabase.table("wardrobe_items").upsert(rows, on_conflict="id", ignore_duplicates=True).execute()
            found = (supabase.table("wardrobe_items").select("*").eq("user_id", user["id"])
                     .in_("id", ids).execute())
            by_id = {str(row["id"]): row for row in found.data}
            return [by_id[key] for key in ids]
        res = supabase.table("wardrobe_items").insert(rows).execute()
    except Exception as exc:
        _raise_on_wardrobe_db_error(exc)
    if not res.data or len(res.data) != len(rows):
        raise HTTPException(status_code=500, detail="Incomplete wardrobe batch response.")
    return res.data


@router.patch("/{item_id}", response_model=WardrobeItemResponse)
def update_wardrobe_item(
    item_id: str,
    payload: WardrobeItemUpdate,
    user: dict = Depends(get_current_user_record),
    supabase: SupabaseClient = Depends(get_supabase),
):
    """Update a wardrobe item owned by the authenticated user."""
    validate_media_owner(payload, user)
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
            # The stored ID came from the client. Verify its actual CDN folder.
            uid = user.get("firebase_uid")
            if not uid or "/" in uid or uid in {".", ".."}:
                return
            details = clients.imagekit.get_file_details(file_id=file_id)
            path = details.file_path
            if details.file_id == file_id and path.startswith(f"/lookbook/{uid}/") and ".." not in path.split("/"):
                clients.imagekit.delete_file(file_id=file_id)
        except Exception:
            # DB row is already deleted; do not fail the request on CDN cleanup error.
            pass
