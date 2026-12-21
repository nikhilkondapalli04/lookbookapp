import json
import logging

import httpx

from app.core.clients import ServiceClients
from app.core.config import Settings
from app.schemas.models import (
    Occasion,
    ScoreBreakdownSchema,
    ScoredOutfitResponse,
    Vibe,
    WardrobeItemResponse,
)

logger = logging.getLogger("lookbook.ai_recommender")

NEUTRALS = {"WHITE", "BLACK", "BEIGE", "GREY", "NAVY"}

HARMONY_PAIRS = {
    frozenset({"GREEN", "BEIGE"}), frozenset({"GREEN", "WHITE"}), frozenset({"GREEN", "BROWN"}),
    frozenset({"BLUE", "BEIGE"}), frozenset({"BLUE", "WHITE"}), frozenset({"BLUE", "GREY"}),
    frozenset({"BROWN", "BEIGE"}), frozenset({"BROWN", "WHITE"}),
    frozenset({"RED", "BLACK"}), frozenset({"RED", "WHITE"}),
    frozenset({"NAVY", "BEIGE"}), frozenset({"NAVY", "WHITE"}), frozenset({"NAVY", "GREY"}),
    frozenset({"PINK", "GREY"}), frozenset({"PINK", "WHITE"}),
    frozenset({"YELLOW", "BLUE"}), frozenset({"YELLOW", "GREY"}),
}

FORMALITY_LEVEL = {"CASUAL": 1, "SMART_CASUAL": 3, "FORMAL": 5}
OCCASION_TARGET = {"WORK": 4, "CASUAL": 2, "WEEKEND": 2, "FORMAL": 5, "EVENING": 4}


def _score_outfit(
    items: list[dict],
    occasion: Occasion,
    vibe: Vibe | None,
    has_outer: bool,
    has_shoe: bool,
    base_reason: str,
) -> tuple[ScoreBreakdownSchema, list[str]]:
    why = [base_reason]

    completeness = 30
    if has_outer:
        completeness += 5
        why.append("Added outerwear layer (+5 completeness).")
    if has_shoe:
        completeness += 5
        why.append("Paired with footwear (+5 completeness).")
    completeness = min(completeness, 40)

    colours = {item["colour"] for item in items if item.get("colour") != "UNKNOWN"}
    if not colours or len(colours) == 1:
        colour_score = 18
        why.append("Cohesive monochromatic palette.")
    elif colours.issubset(NEUTRALS):
        colour_score = 20
        why.append("All-neutral palette for effortless balance.")
    elif colours & NEUTRALS:
        colour_score = 16
        why.append("Neutral anchor balances statement colour.")
    elif any(frozenset({a, b}) in HARMONY_PAIRS for a in colours for b in colours if a != b):
        colour_score = 17
        why.append("Complementary colour harmony.")
    else:
        colour_score = 10
        why.append("Eclectic colour mix.")

    avg_formality = sum(FORMALITY_LEVEL.get(i.get("formality", "CASUAL"), 1) for i in items) / len(items)
    target = OCCASION_TARGET[occasion.value]
    formality_score = max(4, round(25 - 6 * abs(avg_formality - target)))
    why.append(f"Formality aligns with {occasion.value.title()} target ({target}/5).")

    if vibe is None:
        vibe_score = 10
    else:
        matches = sum(1 for i in items if vibe.value in (i.get("vibes") or []))
        vibe_score = min(15, matches * 5)
        if matches > 0:
            why.append(f"{matches} piece(s) match the {vibe.value.title()} vibe.")

    return (
        ScoreBreakdownSchema(
            completeness=completeness,
            colour=colour_score,
            formality=formality_score,
            vibe=vibe_score,
        ),
        why,
    )


def fallback_recommend(
    wardrobe: list[dict],
    occasion: Occasion,
    vibe: Vibe | None = None,
    max_results: int = 5,
) -> list[ScoredOutfitResponse]:
    """Deterministic rule-based recommendation matching Android OutfitRecommender."""
    tops = [i for i in wardrobe if i.get("category") == "TOPS"]
    bottoms = [i for i in wardrobe if i.get("category") == "BOTTOMS"]
    dresses = [i for i in wardrobe if i.get("category") == "DRESSES"]
    outers = [i for i in wardrobe if i.get("category") == "OUTERWEAR"]
    shoes = [i for i in wardrobe if i.get("category") == "SHOES"]

    outer_opts = [None, *outers]
    shoe_opts = [None, *shoes]
    candidates: list[ScoredOutfitResponse] = []

    if tops and bottoms:
        for top in tops:
            for bottom in bottoms:
                for outer in outer_opts:
                    for shoe in shoe_opts:
                        items = [x for x in (top, bottom, outer, shoe) if x is not None]
                        score, why = _score_outfit(
                            items,
                            occasion,
                            vibe,
                            has_outer=outer is not None,
                            has_shoe=shoe is not None,
                            base_reason=f"Complete base: {top['name']} + {bottom['name']}.",
                        )
                        title = f"{top['name']} + {bottom['name']}"
                        if outer:
                            title += f" × {outer['name']}"
                        if shoe:
                            title += f" + {shoe['name']}"
                        outfit_id = (
                            f"rec-{top['id']}-{bottom['id']}-"
                            f"{outer['id'] if outer else 'base'}-"
                            f"{shoe['id'] if shoe else 'noshoe'}"
                        )
                        candidates.append(
                            ScoredOutfitResponse(
                                id=outfit_id,
                                title=title,
                                items=[WardrobeItemResponse(**x) for x in items],
                                occasion=occasion,
                                score=score,
                                why_it_works=why,
                                match_percent=min(100, max(0, score.total)),
                            )
                        )

    for dress in dresses:
        for outer in outer_opts:
            for shoe in shoe_opts:
                items = [x for x in (dress, outer, shoe) if x is not None]
                score, why = _score_outfit(
                    items,
                    occasion,
                    vibe,
                    has_outer=outer is not None,
                    has_shoe=shoe is not None,
                    base_reason=f"One-piece base: {dress['name']} — complete silhouette alone.",
                )
                title = dress["name"]
                if outer:
                    title += f" × {outer['name']}"
                if shoe:
                    title += f" + {shoe['name']}"
                outfit_id = (
                    f"rec-dress-{dress['id']}-"
                    f"{outer['id'] if outer else 'base'}-"
                    f"{shoe['id'] if shoe else 'noshoe'}"
                )
                candidates.append(
                    ScoredOutfitResponse(
                        id=outfit_id,
                        title=title,
                        items=[WardrobeItemResponse(**x) for x in items],
                        occasion=occasion,
                        score=score,
                        why_it_works=why,
                        match_percent=min(100, max(0, score.total)),
                    )
                )

    candidates.sort(key=lambda o: o.score.total, reverse=True)
    return candidates[:max_results]


def _build_prompt(
    user: dict,
    wardrobe: list[dict],
    worn_history: list[dict],
    occasion: Occasion,
    vibe: Vibe | None,
    max_results: int,
) -> str:
    compact_items = [
        {
            "id": i["id"],
            "name": i["name"],
            "category": i["category"],
            "colour": i["colour"],
            "pattern": i["pattern"],
            "formality": i["formality"],
            "vibes": i.get("vibes", []),
        }
        for i in wardrobe
    ]
    payload = {
        "user": {
            "style": user.get("style"),
            "face_color_label": user.get("face_color_label"),
            "height_cm": user.get("height_cm"),
            "weight_kg": user.get("weight_kg"),
        },
        "occasion": occasion.value,
        "vibe": vibe.value if vibe else None,
        "max_results": max_results,
        "recent_worn_item_ids": [h.get("item_ids", []) for h in worn_history[:5]],
        "wardrobe": compact_items,
    }
    return (
        "You are an AI fashion stylist. Build up to max_results outfits from the user's wardrobe.\n"
        "Each outfit must use ONLY valid item IDs from `wardrobe`, and must have either a TOPS+BOTTOMS pair "
        "or a DRESSES item, plus optional OUTERWEAR and SHOES. Avoid repeating outfits in recent_worn_item_ids.\n"
        "Return strict JSON: {\"outfits\": [{\"title\": str, \"item_ids\": [str], "
        "\"score\": {\"completeness\": int(0..40), \"colour\": int(0..20), "
        "\"formality\": int(0..25), \"vibe\": int(0..15)}, \"why_it_works\": [str]}]}.\n"
        f"Input:\n{json.dumps(payload)}"
    )


def _call_openai(clients: ServiceClients, settings: Settings, prompt: str) -> str:
    resp = clients.openai.chat.completions.create(
        model=settings.openai_model,
        response_format={"type": "json_object"},
        messages=[{"role": "user", "content": prompt}],
        temperature=0.4,
    )
    return resp.choices[0].message.content or "{}"


def _call_anthropic(clients: ServiceClients, settings: Settings, prompt: str) -> str:
    resp = clients.anthropic.messages.create(
        model=settings.anthropic_model,
        max_tokens=1200,
        messages=[{"role": "user", "content": prompt}],
    )
    return resp.content[0].text if resp.content else "{}"


def _call_gemini(clients: ServiceClients, settings: Settings, prompt: str) -> str:
    resp = httpx.post(
        settings.gemini_interactions_url,
        headers={
            "Content-Type": "application/json",
            "x-goog-api-key": clients.gemini_api_key or "",
        },
        json={
            "model": settings.gemini_model,
            "input": prompt,
        },
        timeout=25.0,
    )
    resp.raise_for_status()
    data = resp.json()
    outputs = data.get("outputs") or []
    for out in reversed(outputs):
        if isinstance(out, dict):
            text = out.get("text")
            if isinstance(text, str) and text.strip():
                return text
    if isinstance(data.get("output"), str):
        return data["output"]
    return "{}"


def _parse_ai_outfits(
    raw_json: str,
    wardrobe_by_id: dict[str, dict],
    occasion: Occasion,
    max_results: int,
) -> list[ScoredOutfitResponse]:
    cleaned = raw_json.strip()
    if cleaned.startswith("```"):
        cleaned = cleaned.strip("`").lstrip("json").strip()
    data = json.loads(cleaned)
    parsed: list[ScoredOutfitResponse] = []

    for idx, entry in enumerate(data.get("outfits", [])[:max_results]):
        item_ids = [i for i in entry.get("item_ids", []) if i in wardrobe_by_id]
        if not item_ids:
            continue
        items = [WardrobeItemResponse(**wardrobe_by_id[i]) for i in item_ids]
        raw_score = entry.get("score", {})
        score = ScoreBreakdownSchema(
            completeness=max(0, min(40, int(raw_score.get("completeness", 30)))),
            colour=max(0, min(20, int(raw_score.get("colour", 16)))),
            formality=max(0, min(25, int(raw_score.get("formality", 18)))),
            vibe=max(0, min(15, int(raw_score.get("vibe", 10)))),
        )
        why = [str(w) for w in entry.get("why_it_works", []) if str(w).strip()]
        if not why:
            why = ["Curated for your wardrobe and occasion."]
        parsed.append(
            ScoredOutfitResponse(
                id=f"ai-{occasion.value.lower()}-{idx + 1}-{'-'.join(item_ids[:2])}",
                title=str(entry.get("title") or " + ".join(i.name for i in items)),
                items=items,
                occasion=occasion,
                score=score,
                why_it_works=why,
                match_percent=min(100, max(0, score.total)),
            )
        )

    parsed.sort(key=lambda o: o.score.total, reverse=True)
    return parsed


def recommend_outfits(
    user: dict,
    wardrobe: list[dict],
    worn_history: list[dict],
    occasion: Occasion,
    vibe: Vibe | None,
    max_results: int,
    clients: ServiceClients,
    settings: Settings,
) -> tuple[str, list[ScoredOutfitResponse]]:
    """Recommend outfits via OpenAI/Anthropic, falling back to deterministic rules."""
    if not wardrobe:
        return "rule_fallback", []

    provider = settings.ai_provider
    ai_available = (
        (provider == "openai" and clients.openai is not None)
        or (provider == "anthropic" and clients.anthropic is not None)
        or (provider == "gemini" and bool(clients.gemini_api_key))
    )

    if ai_available:
        try:
            prompt = _build_prompt(user, wardrobe, worn_history, occasion, vibe, max_results)
            if provider == "openai":
                raw = _call_openai(clients, settings, prompt)
            elif provider == "anthropic":
                raw = _call_anthropic(clients, settings, prompt)
            else:
                raw = _call_gemini(clients, settings, prompt)
            wardrobe_by_id = {item["id"]: item for item in wardrobe}
            outfits = _parse_ai_outfits(raw, wardrobe_by_id, occasion, max_results)
            if outfits:
                return f"ai:{provider}", outfits
        except Exception as exc:
            logger.warning("AI recommendation failed (%s), using fallback: %s", provider, exc)

    return "rule_fallback", fallback_recommend(wardrobe, occasion, vibe, max_results)
