from app.ml.features import (
    FEATURE_DIM,
    LITE_INPUT_SIZE,
    analyze_colour_and_pattern,
    extract_lite_features,
    extract_lite_features_from_rgb_array,
)

try:
    from app.ml.model import (
        WEARABLE_CATEGORIES,
        GarmentDualHeadNet,
        LiteWearableMLP,
    )
except ImportError:
    WEARABLE_CATEGORIES = ["DRESSES", "TOPS", "BOTTOMS", "OUTERWEAR", "SHOES"]
    GarmentDualHeadNet = None  # type: ignore[assignment,misc]
    LiteWearableMLP = None  # type: ignore[assignment,misc]

__all__ = [
    "FEATURE_DIM",
    "LITE_INPUT_SIZE",
    "WEARABLE_CATEGORIES",
    "GarmentDualHeadNet",
    "LiteWearableMLP",
    "analyze_colour_and_pattern",
    "extract_lite_features",
    "extract_lite_features_from_rgb_array",
]
