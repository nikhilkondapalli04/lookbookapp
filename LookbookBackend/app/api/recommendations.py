from fastapi import APIRouter, Depends, Header
from pydantic import BaseModel, Field
from supabase import Client as SupabaseClient

from app.core.auth import get_clients, get_current_user_record, get_supabase
from app.core.clients import ServiceClients
from app.core.config import get_settings
from app.schemas.models import (
    LayeringPreference,
    Occasion,
    PalettePreference,
    ScoredOutfitResponse,
    Vibe,
    WeatherCondition,
)
from app.services.ai_recommender import recommend_outfits

router = APIRouter(prefix="/recommendations", tags=["recommendations"])


class RecommendationRequest(BaseModel):
    occasion: Occasion = Occasion.WORK
    vibe: Vibe | None = None
    max_results: int = Field(default=5, ge=1, le=10)
    weather: WeatherCondition | None = None
    preferred_palette: PalettePreference | None = None
    layering: LayeringPreference | None = None
    include_accessories: bool = True
    style_notes: str = Field(default="", max_length=240)


class RecommendationResponse(BaseModel):
    source: str
    outfits: list[ScoredOutfitResponse]


@router.post("", response_model=RecommendationResponse)
def get_recommendations(
    payload: RecommendationRequest,
    ai_consent: bool = Header(False, alias="X-AI-Consent"),
    user: dict = Depends(get_current_user_record),
    supabase: SupabaseClient = Depends(get_supabase),
    clients: ServiceClients = Depends(get_clients),
):
    """Generate ranked outfits for the user's wardrobe via AI (with rule fallback)."""
    wardrobe_res = (
        supabase.table("wardrobe_items")
        .select("*")
        .eq("user_id", user["id"])
        .execute()
    )
    history_res = (
        supabase.table("worn_logs")
        .select("*")
        .eq("user_id", user["id"])
        .order("worn_date", desc=True)
        .limit(10)
        .execute()
    )

    source, outfits = recommend_outfits(
        user=user,
        wardrobe=wardrobe_res.data or [],
        worn_history=history_res.data or [],
        occasion=payload.occasion,
        vibe=payload.vibe,
        max_results=payload.max_results,
        clients=clients if ai_consent else ServiceClients(),
        settings=get_settings(),
        weather=payload.weather,
        preferred_palette=payload.preferred_palette,
        layering=payload.layering,
        include_accessories=payload.include_accessories,
        style_notes=payload.style_notes,
    )
    return RecommendationResponse(source=source, outfits=outfits)
