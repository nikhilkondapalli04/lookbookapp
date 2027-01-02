from datetime import date, datetime
from enum import Enum

from pydantic import BaseModel, Field, field_validator


class Category(str, Enum):
    TOPS = "TOPS"
    BOTTOMS = "BOTTOMS"
    OUTERWEAR = "OUTERWEAR"
    DRESSES = "DRESSES"
    SHOES = "SHOES"
    ACCESSORIES = "ACCESSORIES"
    UNKNOWN = "UNKNOWN"


class ColourFamily(str, Enum):
    WHITE = "WHITE"
    BLACK = "BLACK"
    BEIGE = "BEIGE"
    GREY = "GREY"
    NAVY = "NAVY"
    GREEN = "GREEN"
    BLUE = "BLUE"
    BROWN = "BROWN"
    RED = "RED"
    PINK = "PINK"
    YELLOW = "YELLOW"
    MULTI = "MULTI"
    UNKNOWN = "UNKNOWN"


class Pattern(str, Enum):
    SOLID = "SOLID"
    STRIPED = "STRIPED"
    CHECKED = "CHECKED"
    FLORAL = "FLORAL"
    GRAPHIC = "GRAPHIC"
    DENIM = "DENIM"
    UNKNOWN = "UNKNOWN"


class Formality(str, Enum):
    CASUAL = "CASUAL"
    SMART_CASUAL = "SMART_CASUAL"
    FORMAL = "FORMAL"


class Vibe(str, Enum):
    MINIMALIST = "MINIMALIST"
    SMART = "SMART"
    STREETWEAR = "STREETWEAR"
    COZY = "COZY"


class Occasion(str, Enum):
    WORK = "WORK"
    CASUAL = "CASUAL"
    WEEKEND = "WEEKEND"
    FORMAL = "FORMAL"
    EVENING = "EVENING"


class WeatherCondition(str, Enum):
    WARM = "WARM"
    MILD = "MILD"
    COOL = "COOL"
    COLD = "COLD"
    RAINY = "RAINY"


class PalettePreference(str, Enum):
    ANY = "ANY"
    NEUTRALS = "NEUTRALS"
    EARTH_TONES = "EARTH_TONES"
    MONOCHROME = "MONOCHROME"
    BOLD_ACCENT = "BOLD_ACCENT"


class LayeringPreference(str, Enum):
    LIGHT = "LIGHT"
    BALANCED = "BALANCED"
    LAYERED = "LAYERED"


class UserSyncRequest(BaseModel):
    name: str = Field(min_length=1, max_length=120)
    height_cm: int = Field(default=170, ge=100, le=250)
    weight_kg: float = Field(default=65.0, ge=25.0, le=300.0)
    face_color_label: str = ""
    face_color_hex: str = ""
    style: str = "Minimalist & Neutral"


class UserUpdateRequest(BaseModel):
    name: str | None = Field(default=None, min_length=2, max_length=120)
    height_cm: int | None = Field(default=None, ge=100, le=250)
    weight_kg: float | None = Field(default=None, ge=25.0, le=300.0)
    face_color_label: str | None = None
    face_color_hex: str | None = None
    style: str | None = None


class UserProfileResponse(BaseModel):
    id: str
    firebase_uid: str
    email: str
    name: str
    height_cm: int
    weight_kg: float
    face_color_label: str
    face_color_hex: str
    style: str
    created_at: datetime | None = None


class WardrobeMediaInput(BaseModel):
    image_url: str | None = None

    @field_validator("image_url")
    @classmethod
    def reject_preview_url(cls, value: str | None) -> str | None:
        if value and "/media/files/" in value:
            raise ValueError("Upload the image to permanent storage before saving a wardrobe item.")
        if value:
            from urllib.parse import urlsplit
            url = urlsplit(value)
            if url.scheme != "https" or not url.hostname or url.username or url.password:
                raise ValueError("Only HTTPS media links are accepted.")
        return value


class WardrobeItemCreate(WardrobeMediaInput):
    client_id: str | None = Field(None, pattern="^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")
    name: str = Field(min_length=1, max_length=120)
    brand: str = ""
    size: str = ""
    category: Category
    colour: ColourFamily
    pattern: Pattern = Pattern.SOLID
    formality: Formality = Formality.CASUAL
    vibes: list[Vibe] = Field(default_factory=list)
    imagekit_file_id: str | None = None


class WardrobeItemUpdate(WardrobeMediaInput):
    name: str | None = Field(default=None, min_length=1, max_length=120)
    brand: str | None = None
    size: str | None = None
    category: Category | None = None
    colour: ColourFamily | None = None
    pattern: Pattern | None = None
    formality: Formality | None = None
    vibes: list[Vibe] | None = None
    imagekit_file_id: str | None = None


class WardrobeItemResponse(BaseModel):
    id: str
    user_id: str
    name: str
    brand: str
    size: str
    category: Category
    colour: ColourFamily
    pattern: Pattern
    formality: Formality
    vibes: list[Vibe]
    image_url: str | None = None
    imagekit_file_id: str | None = None
    created_at: datetime | None = None


class WornLogCreate(BaseModel):
    outfit_id: str = Field(min_length=1)
    item_ids: list[str] = Field(min_length=1, max_length=20)
    occasion: Occasion
    worn_date: date | None = None


class WornLogResponse(BaseModel):
    id: str
    user_id: str
    outfit_id: str
    item_ids: list[str]
    occasion: Occasion
    worn_date: date
    created_at: datetime | None = None


class ScoreBreakdownSchema(BaseModel):
    completeness: int = Field(ge=0, le=40)
    colour: int = Field(ge=0, le=20)
    formality: int = Field(ge=0, le=25)
    vibe: int = Field(ge=0, le=15)

    @property
    def total(self) -> int:
        return self.completeness + self.colour + self.formality + self.vibe


class ScoredOutfitResponse(BaseModel):
    id: str
    title: str
    items: list[WardrobeItemResponse]
    occasion: Occasion
    score: ScoreBreakdownSchema
    why_it_works: list[str]
    match_percent: int = Field(ge=0, le=100)


class NormalizedBBox(BaseModel):
    x1: float = Field(ge=0.0, le=1.0)
    y1: float = Field(ge=0.0, le=1.0)
    x2: float = Field(ge=0.0, le=1.0)
    y2: float = Field(ge=0.0, le=1.0)


class IsolatedGarmentItem(BaseModel):
    temp_id: str
    suggested_name: str
    category: Category
    colour: ColourFamily
    pattern: Pattern
    formality: Formality
    vibes: list[Vibe] = Field(default_factory=list)
    confidence: float = Field(ge=0.0, le=1.0)
    bbox: NormalizedBBox
    isolated_image_url: str
    imagekit_file_id: str | None = None
    local_file_id: str | None = None
    isolated_png_base64: str | None = None
    has_alpha: bool = True


class PhotoIsolationResponse(BaseModel):
    is_wearable: bool
    is_multi_item: bool
    reason: str
    items: list[IsolatedGarmentItem] = Field(default_factory=list)


class WardrobeBatchCreate(BaseModel):
    items: list[WardrobeItemCreate] = Field(min_length=1, max_length=20)


class WardrobeByCategoryResponse(BaseModel):
    total_count: int
    categories: dict[str, list[WardrobeItemResponse]]
