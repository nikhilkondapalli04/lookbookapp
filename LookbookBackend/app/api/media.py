import base64
import io
import json
import logging
import re

import httpx
import numpy as np
from fastapi import APIRouter, Depends, Header, File, HTTPException, Query, Request, Response, UploadFile, status
from imagekitio import ImageKit
from imagekitio.models.UploadFileRequestOptions import UploadFileRequestOptions
from PIL import Image, ImageOps, UnidentifiedImageError
from pydantic import BaseModel

from app.api.wardrobe import _raise_on_wardrobe_db_error
from app.core.auth import FirebaseIdentity, get_clients, verify_firebase_token
from app.core.clients import ServiceClients
from app.core.config import get_settings
from app.ml.features import analyze_colour_and_pattern
from app.schemas.models import (
    Category,
    ColourFamily,
    IsolatedGarmentItem,
    Pattern,
    PhotoIsolationResponse,
)
from app.services.garment_classifier import (
    GarmentClassificationResult,
    GarmentClassifierService,
    get_garment_classifier,
)
from app.services.garment_isolator import (
    _is_blank_or_noise_frame,
    classify_accessory_crop,
    isolate_and_classify,
)
from app.services.media_storage import owner_prefix, is_valid_media_file_id, load_png, save_png

logger = logging.getLogger("lookbook.media")

router = APIRouter(prefix="/media", tags=["media"])

MAX_UPLOAD_BYTES = 10 * 1024 * 1024  # 10 MB


def get_imagekit(clients: ServiceClients = Depends(get_clients)) -> ImageKit:
    if clients.imagekit is None:
        raise HTTPException(
            status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
            detail="ImageKit is not configured. Set IMAGEKIT_* keys in .env.",
        )
    return clients.imagekit


def _resolve_optional_imagekit(
    request: Request,
    clients: ServiceClients = Depends(get_clients),
) -> ImageKit | None:
    override = request.app.dependency_overrides.get(get_imagekit)
    if override is not None:
        return override()
    return clients.imagekit


def _prepare_classification_image(rgb_img: Image.Image, has_transparent_border: bool) -> Image.Image:
    """Add studio white padding around tightly-cropped isolated RGBA cutouts before classification."""
    if not has_transparent_border:
        return rgb_img
    pad_x = max(8, int(round(rgb_img.width * 0.12)))
    pad_y = max(8, int(round(rgb_img.height * 0.12)))
    canvas = Image.new("RGB", (rgb_img.width + 2 * pad_x, rgb_img.height + 2 * pad_y), (255, 255, 255))
    canvas.paste(rgb_img, (pad_x, pad_y))
    return canvas


def _read_and_validate_image_upload_with_alpha(
    file: UploadFile,
) -> tuple[bytes, Image.Image, bool]:
    if not file.content_type or not file.content_type.startswith("image/"):
        raise HTTPException(
            status_code=status.HTTP_400_BAD_REQUEST,
            detail="Only image uploads are supported.",
        )

    raw = file.file.read(MAX_UPLOAD_BYTES + 1)
    if not raw:
        raise HTTPException(
            status_code=status.HTTP_400_BAD_REQUEST,
            detail="Uploaded file is empty.",
        )

    if len(raw) > MAX_UPLOAD_BYTES:
        raise HTTPException(
            status_code=status.HTTP_413_CONTENT_TOO_LARGE,
            detail="Uploaded image exceeds the 10 MB size limit.",
        )

    try:
        with Image.open(io.BytesIO(raw)) as opened:
            if opened.width * opened.height > 16_000_000:
                raise HTTPException(413, "Select an image of 16 megapixels or less.")
            transposed = ImageOps.exif_transpose(opened)
            transposed.load()
            has_alpha_channel = (
                transposed.mode in ("RGBA", "LA", "PA")
                or "transparency" in transposed.info
            )
            has_transparent_border = False
            if has_alpha_channel:
                rgba = transposed.convert("RGBA")
                alpha_arr = np.asarray(rgba.getchannel("A"), dtype=np.uint8)
                has_transparent_border = bool(
                    np.mean(alpha_arr < 32) >= 0.04 and np.any(alpha_arr > 200)
                )
                white_bg = Image.new("RGBA", rgba.size, (255, 255, 255, 255))
                rgb_img = Image.alpha_composite(white_bg, rgba).convert("RGB")
            else:
                rgb_img = transposed.convert("RGB")
    except (UnidentifiedImageError, OSError, Image.DecompressionBombError, ValueError) as exc:
        raise HTTPException(
            status_code=status.HTTP_400_BAD_REQUEST,
            detail="Invalid or corrupt image file.",
        ) from exc

    # Do not forward location metadata or trailing bytes to storage or AI providers.
    clean = io.BytesIO()
    transposed.info.clear()
    if has_alpha_channel:
        rgba.info.clear()
        rgba.save(clean, format="PNG")
    else:
        rgb_img.info.clear()
        rgb_img.save(clean, format="JPEG", quality=94)
    return clean.getvalue(), rgb_img, has_transparent_border


def _read_and_validate_image_upload(file: UploadFile) -> tuple[bytes, Image.Image]:
    raw, rgb_img, _ = _read_and_validate_image_upload_with_alpha(file)
    return raw, rgb_img


@router.post("/upload")
def upload_image(
    file: UploadFile = File(...),
    identity: FirebaseIdentity = Depends(verify_firebase_token),
    imagekit: ImageKit | None = Depends(_resolve_optional_imagekit),
    classifier: GarmentClassifierService = Depends(get_garment_classifier),
):
    """Validate image & wearable garment/accessory status, then upload to ImageKit under the user's folder."""
    raw, rgb_img, has_transparent_border = _read_and_validate_image_upload_with_alpha(file)
    is_bad, _ = _is_blank_or_noise_frame(rgb_img)
    cls_img = _prepare_classification_image(rgb_img, has_transparent_border)
    analysis = classifier.predict_image(cls_img)
    if not analysis.is_wearable:
        acc_ok = (not is_bad) and classify_accessory_crop(cls_img).is_accessory
        if not acc_ok:
            raise HTTPException(
                status_code=status.HTTP_422_UNPROCESSABLE_CONTENT,
                detail=f"Rejected non-clothing image: {analysis.reason}",
            )

    if imagekit is None:
        raise HTTPException(
            status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
            detail="ImageKit is not configured. Set IMAGEKIT_* keys in .env.",
        )

    encoded = base64.b64encode(raw).decode("ascii")
    options = UploadFileRequestOptions(
        folder=f"/lookbook/{identity.uid}",
        use_unique_file_name=True,
    )
    result = imagekit.upload_file(
        file=encoded,
        file_name="garment.png" if raw.startswith(b"\x89PNG") else "garment.jpg",
        options=options,
    )
    return {
        "image_url": result.url,
        "imagekit_file_id": result.file_id,
    }


class GarmentAnalysisResponse(BaseModel):
    is_wearable: bool
    reason: str
    category: Category = Category.UNKNOWN
    colour: ColourFamily = ColourFamily.UNKNOWN
    pattern: Pattern = Pattern.UNKNOWN
    confidence: float = 0.0


def _analyze_with_gemini(
    raw_bytes: bytes,
    mime_type: str,
    api_key: str,
    model: str,
    interactions_url: str,
) -> GarmentAnalysisResponse:
    b64 = base64.b64encode(raw_bytes).decode("ascii")
    prompt = (
        "Inspect this image carefully. Determine whether the main subject is a wearable "
        "clothing item, dress, outerwear, footwear, or fashion accessory such as a watch, bag, belt, or sunglasses "
        "(not a wall, floor, table, person's face only, electronics, food, or random non-clothing object).\n"
        "Return strict JSON only:\n"
        "{\"is_wearable\": bool, \"reason\": str, "
        "\"category\": \"TOPS|BOTTOMS|OUTERWEAR|DRESSES|SHOES|ACCESSORIES|UNKNOWN\", "
        "\"colour\": \"WHITE|BLACK|BEIGE|GREY|NAVY|GREEN|BLUE|BROWN|RED|PINK|YELLOW|MULTI|UNKNOWN\", "
        "\"pattern\": \"SOLID|STRIPED|CHECKED|FLORAL|GRAPHIC|DENIM|UNKNOWN\", "
        "\"confidence\": float(0..1)}"
    )
    resp = httpx.post(
        interactions_url,
        headers={
            "Content-Type": "application/json",
            "x-goog-api-key": api_key,
        },
        json={
            "model": model,
            "input": [
                {"type": "text", "text": prompt},
                {"type": "image", "data": b64, "mime_type": mime_type},
            ],
        },
        timeout=25.0,
    )
    resp.raise_for_status()
    data = resp.json()
    raw_text = ""
    for out in reversed(data.get("outputs") or []):
        if isinstance(out, dict) and isinstance(out.get("text"), str) and out["text"].strip():
            raw_text = out["text"].strip()
            break
    if not raw_text and isinstance(data.get("output"), str):
        raw_text = data["output"].strip()

    cleaned = re.sub(r"^```(?:json)?\s*", "", raw_text.strip(), flags=re.IGNORECASE)
    cleaned = re.sub(r"\s*```$", "", cleaned).strip()
    parsed = json.loads(cleaned)

    def _enum_or(enum_cls, val, default):
        try:
            return enum_cls(str(val).upper())
        except Exception:
            return default

    return GarmentAnalysisResponse(
        is_wearable=bool(parsed.get("is_wearable", False)),
        reason=str(parsed.get("reason") or "Analyzed image."),
        category=_enum_or(Category, parsed.get("category"), Category.UNKNOWN),
        colour=_enum_or(ColourFamily, parsed.get("colour"), ColourFamily.UNKNOWN),
        pattern=_enum_or(Pattern, parsed.get("pattern"), Pattern.UNKNOWN),
        confidence=max(0.0, min(1.0, float(parsed.get("confidence", 0.8)))),
    )


@router.post("/analyze-garment", response_model=GarmentAnalysisResponse)
def analyze_garment(
    ai_consent: bool = Header(False, alias="X-AI-Consent"),
    file: UploadFile = File(...),
    _identity: FirebaseIdentity = Depends(verify_firebase_token),
    clients: ServiceClients = Depends(get_clients),
    classifier: GarmentClassifierService = Depends(get_garment_classifier),
):
    """Verify the uploaded image is a wearable item using the local trained classifier (with optional Gemini tag enrichment)."""
    raw, rgb_img, has_transparent_border = _read_and_validate_image_upload_with_alpha(file)
    is_bad, _ = _is_blank_or_noise_frame(rgb_img)
    cls_img = _prepare_classification_image(rgb_img, has_transparent_border)
    local_res = classifier.predict_image(cls_img)

    if (not is_bad) and (not local_res.is_wearable):
        acc_res = classify_accessory_crop(cls_img)
        if acc_res.is_accessory:
            acc_col, _, acc_pat, _ = analyze_colour_and_pattern(cls_img)
            local_res = GarmentClassificationResult(
                is_wearable=True,
                wearable_prob=acc_res.confidence,
                category=Category.ACCESSORIES,
                category_confidence=acc_res.confidence,
                colour=acc_col,
                pattern=acc_pat,
                confidence=acc_res.confidence,
                reason=acc_res.reason,
            )

    response = GarmentAnalysisResponse(
        is_wearable=local_res.is_wearable,
        reason=local_res.reason,
        category=local_res.category,
        colour=local_res.colour,
        pattern=local_res.pattern,
        confidence=local_res.confidence,
    )

    if not ai_consent or not clients.gemini_api_key:
        return response

    settings = get_settings()
    try:
        gemini_res = _analyze_with_gemini(
            raw_bytes=raw,
            mime_type="image/png" if raw.startswith(b"\x89PNG") else "image/jpeg",
            api_key=clients.gemini_api_key,
            model=settings.gemini_model,
            interactions_url=settings.gemini_interactions_url,
        )
    except Exception as exc:
        logger.warning("Optional Gemini enrichment failed, using local classifier result: %s", type(exc).__name__)
        return response

    # Never allow Gemini to override a local classifier rejection.
    if not local_res.is_wearable:
        reason = gemini_res.reason if not gemini_res.is_wearable and gemini_res.reason else local_res.reason
        return GarmentAnalysisResponse(
            is_wearable=False,
            reason=reason,
            category=Category.UNKNOWN,
            colour=ColourFamily.UNKNOWN,
            pattern=Pattern.UNKNOWN,
            confidence=local_res.confidence,
        )

    if not gemini_res.is_wearable:
        return GarmentAnalysisResponse(
            is_wearable=False,
            reason=gemini_res.reason or "Rejected non-clothing item.",
            category=Category.UNKNOWN,
            colour=ColourFamily.UNKNOWN,
            pattern=Pattern.UNKNOWN,
            confidence=gemini_res.confidence,
        )

    return GarmentAnalysisResponse(
        is_wearable=True,
        reason=gemini_res.reason or local_res.reason,
        category=gemini_res.category if gemini_res.category != Category.UNKNOWN else local_res.category,
        colour=gemini_res.colour if gemini_res.colour != ColourFamily.UNKNOWN else local_res.colour,
        pattern=gemini_res.pattern if gemini_res.pattern != Pattern.UNKNOWN else local_res.pattern,
        confidence=round(0.5 * local_res.confidence + 0.5 * gemini_res.confidence, 4),
    )


@router.post("/isolate-and-classify", response_model=PhotoIsolationResponse)
def isolate_and_classify_photo(
    ai_consent: bool = Header(False, alias="X-AI-Consent"),
    file: UploadFile = File(...),
    auto_save: bool = Query(default=False),
    persist_cdn: bool = Query(default=False),
    identity: FirebaseIdentity = Depends(verify_firebase_token),
    clients: ServiceClients = Depends(get_clients),
    classifier: GarmentClassifierService = Depends(get_garment_classifier),
    imagekit: ImageKit | None = Depends(_resolve_optional_imagekit),
):
    """
    Detect and isolate 1 or more garments/accessories from a single-item or multi-item photo,
    remove backgrounds into RGBA PNGs, and classify them into small categories.
    """
    raw, rgb_img = _read_and_validate_image_upload(file)
    settings = get_settings()

    pipeline_res = isolate_and_classify(
        rgb_img=rgb_img,
        classifier=classifier,
        raw_bytes=raw,
        mime_type="image/png" if raw.startswith(b"\x89PNG") else "image/jpeg",
        gemini_api_key=clients.gemini_api_key if ai_consent else None,
        gemini_model=settings.gemini_model,
        gemini_interactions_url=settings.gemini_interactions_url,
    )

    if not pipeline_res.is_wearable or not pipeline_res.items:
        return PhotoIsolationResponse(
            is_wearable=False,
            is_multi_item=False,
            reason=pipeline_res.reason,
            items=[],
        )

    user_row: dict | None = None
    if auto_save:
        if clients.supabase is None:
            raise HTTPException(
                status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
                detail="Supabase is not configured. Check SUPABASE_URL and SUPABASE_SERVICE_ROLE_KEY.",
            )
        user_lookup = (
            clients.supabase.table("users")
            .select("*")
            .eq("firebase_uid", identity.uid)
            .limit(1)
            .execute()
        )
        if not user_lookup.data:
            raise HTTPException(
                status_code=status.HTTP_404_NOT_FOUND,
                detail="User profile not found. Call POST /users/sync first.",
            )
        user_row = user_lookup.data[0]

    response_items: list[IsolatedGarmentItem] = []
    rows = []
    for draft in pipeline_res.items:
        local_file_id = None
        ik_file_id: str | None = None

        if auto_save or persist_cdn:
            if imagekit is None:
                raise HTTPException(status_code=503, detail="ImageKit storage is unavailable.")
            try:
                encoded_png = base64.b64encode(draft.png_bytes).decode("ascii")
                options = UploadFileRequestOptions(
                    folder=f"/lookbook/{identity.uid}/isolated",
                    use_unique_file_name=True,
                )
                ik_res = imagekit.upload_file(
                    file=encoded_png,
                    file_name="isolated.png",
                    options=options,
                )
                if not ik_res.url or not ik_res.file_id:
                    raise ValueError("Incomplete ImageKit response")
                isolated_url = ik_res.url
                ik_file_id = ik_res.file_id
            except Exception as exc:
                # No DB insert has been attempted yet. Only remove files returned
                # directly by ImageKit for this request, never client-supplied IDs.
                for uploaded in response_items:
                    if uploaded.imagekit_file_id:
                        try:
                            imagekit.delete_file(file_id=uploaded.imagekit_file_id)
                        except Exception:
                            logger.warning("Could not clean up interrupted garment upload", exc_info=True)
                raise HTTPException(status_code=503, detail="Could not persist garment image.") from exc
        else:
            # Preview files are never saved as permanent wardrobe URLs.
            local_file_id = save_png(draft.png_bytes, uid=identity.uid)
            isolated_url = f"/media/files/{local_file_id}"

        if auto_save and user_row is not None and draft.category != Category.UNKNOWN:
            row = {
                "user_id": user_row["id"],
                "name": draft.suggested_name.strip() or "Isolated Garment",
                "brand": "",
                "size": "",
                "category": draft.category.value,
                "colour": draft.colour.value,
                "pattern": draft.pattern.value,
                "formality": draft.formality.value,
                "vibes": [v.value for v in draft.vibes],
                "image_url": isolated_url,
                "imagekit_file_id": ik_file_id,
            }
            rows.append(row)

        response_items.append(
            IsolatedGarmentItem(
                temp_id=draft.temp_id,
                suggested_name=draft.suggested_name,
                category=draft.category,
                colour=draft.colour,
                pattern=draft.pattern,
                formality=draft.formality,
                vibes=draft.vibes,
                confidence=draft.confidence,
                bbox=draft.bbox,
                isolated_image_url=isolated_url,
                imagekit_file_id=ik_file_id,
                local_file_id=local_file_id,
                isolated_png_base64=draft.isolated_png_base64,
                has_alpha=draft.has_alpha,
            )
        )

    if rows:
        try:
            clients.supabase.table("wardrobe_items").insert(rows).execute()
        except Exception as exc:
            _raise_on_wardrobe_db_error(exc)

    return PhotoIsolationResponse(
        is_wearable=True,
        is_multi_item=len(response_items) > 1,
        reason=pipeline_res.reason,
        items=response_items,
    )


@router.get("/files/{file_id}", name="get_processed_media_file")
def get_processed_media_file(file_id: str, identity: FirebaseIdentity = Depends(verify_firebase_token)):
    """Serve a locally stored background-removed RGBA PNG file."""
    if not file_id.startswith(owner_prefix(identity.uid)) or not is_valid_media_file_id(file_id):
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Processed media file not found.")
    png_bytes = load_png(file_id)
    if png_bytes is None:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Processed media file not found.")
    return Response(content=png_bytes, media_type="image/png", headers={"Cache-Control": "private, no-store"})
