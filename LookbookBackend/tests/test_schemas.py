import pytest
from pydantic import ValidationError

from app.schemas.models import (
    Category,
    ColourFamily,
    Formality,
    Occasion,
    Pattern,
    ScoreBreakdownSchema,
    UserSyncRequest,
    Vibe,
    WardrobeItemCreate,
    WornLogCreate,
)


def test_user_sync_bounds():
    valid = UserSyncRequest(name="Ava", height_cm=165, weight_kg=60.0)
    assert valid.style == "Minimalist & Neutral"

    with pytest.raises(ValidationError):
        UserSyncRequest(name="Ava", height_cm=90, weight_kg=60.0)

    with pytest.raises(ValidationError):
        UserSyncRequest(name="Ava", height_cm=165, weight_kg=10.0)


def test_wardrobe_item_enum_validation():
    item = WardrobeItemCreate(
        name="Linen Shirt",
        category=Category.TOPS,
        colour=ColourFamily.WHITE,
        pattern=Pattern.SOLID,
        formality=Formality.SMART_CASUAL,
        vibes=[Vibe.MINIMALIST, Vibe.SMART],
    )
    assert item.category == Category.TOPS

    with pytest.raises(ValidationError):
        WardrobeItemCreate(name="Bad", category="HATS", colour=ColourFamily.WHITE)


def test_worn_log_and_score_breakdown():
    log = WornLogCreate(outfit_id="fit-1", item_ids=["a", "b"], occasion=Occasion.WORK)
    assert log.occasion == Occasion.WORK

    score = ScoreBreakdownSchema(completeness=35, colour=20, formality=25, vibe=15)
    assert score.total == 95

    with pytest.raises(ValidationError):
        ScoreBreakdownSchema(completeness=45, colour=20, formality=25, vibe=15)
