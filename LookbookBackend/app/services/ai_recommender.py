import json
import logging
import re

import httpx

from app.core.clients import ServiceClients
from app.core.config import Settings
from app.schemas.models import (
    LayeringPreference,
    Occasion,
    PalettePreference,
    ScoreBreakdownSchema,
    ScoredOutfitResponse,
    Vibe,
    WardrobeItemResponse,
    WeatherCondition,
)

logger = logging.getLogger("lookbook.ai_recommender")

NEUTRALS = {"WHITE", "BLACK", "BEIGE", "GREY", "NAVY"}
EARTH_TONES = {"BROWN", "BEIGE", "GREEN"}
MONOCHROME_COLORS = {"BLACK", "WHITE", "GREY"}
BOLD_ACCENTS = {"RED", "YELLOW", "PINK", "BLUE", "GREEN"}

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
BREATHABLE_KEYWORDS = {"linen", "cotton", "tee", "t-shirt", "polo", "sleeveless", "shorts", "sandal", "summer"}


def _pick_best_accessory(
    base_items: list[dict],
    accessories: list[dict],
    occasion: Occasion,
    vibe: Vibe | None,
) -> dict | None:
    if not accessories:
        return None
    base_colours = {i.get("colour") for i in base_items if i.get("colour") != "UNKNOWN"}
    avg_formality = sum(FORMALITY_LEVEL.get(i.get("formality", "CASUAL"), 1) for i in base_items) / max(len(base_items), 1)
    target_formality = 0.5 * avg_formality + 0.5 * OCCASION_TARGET[occasion.value]

    best_acc = None
    best_score = -1e9
    for acc in accessories:
        col = acc.get("colour", "UNKNOWN")
        sc = 0.0
        if col in base_colours:
            sc += 4.0
        elif col in NEUTRALS or col in {"BROWN", "GREY"}:
            sc += 3.0
        elif any(frozenset({col, c}) in HARMONY_PAIRS for c in base_colours):
            sc += 2.5
        acc_f = FORMALITY_LEVEL.get(acc.get("formality", "CASUAL"), 1)
        sc -= abs(acc_f - target_formality)
        if vibe is not None and vibe.value in (acc.get("vibes") or []):
            sc += 1.5
        if sc > best_score:
            best_score = sc
            best_acc = acc
    return best_acc


def _apply_tailoring(
    items: list[dict],
    score: ScoreBreakdownSchema,
    why: list[str],
    has_outer: bool,
    has_accessory: bool,
    weather: WeatherCondition | None,
    preferred_palette: PalettePreference | None,
    layering: LayeringPreference | None,
    style_notes: str,
) -> tuple[ScoreBreakdownSchema, list[str], float]:
    eff_weather = weather or WeatherCondition.MILD
    eff_palette = preferred_palette or PalettePreference.ANY
    eff_layering = layering or LayeringPreference.BALANCED
    notes_clean = (style_notes or "").strip().lower()

    has_non_default = (
        eff_weather != WeatherCondition.MILD
        or eff_palette != PalettePreference.ANY
        or eff_layering != LayeringPreference.BALANCED
        or bool(notes_clean)
    )
    if not has_non_default:
        return score, why, float(score.total)

    delta = 0.0
    formality_nudge = 0
    vibe_nudge = 0
    colours = {i.get("colour") for i in items if i.get("colour") not in {None, "UNKNOWN"}}
    item_text = " ".join(
        f"{i.get('name', '')} {i.get('category', '')} {i.get('colour', '')} {i.get('pattern', '')} {' '.join(i.get('vibes') or [])}"
        for i in items
    ).lower()

    # Weather tailoring
    if eff_weather in {WeatherCondition.COLD, WeatherCondition.RAINY}:
        if has_outer:
            delta += 6.0
            formality_nudge += 1
            why.append(f"Outerwear layer suits {eff_weather.value.lower()} weather.")
        else:
            delta -= 6.0
            formality_nudge -= 1
    elif eff_weather == WeatherCondition.COOL:
        if has_outer:
            delta += 3.5
            why.append("Light outer layer fits cool weather.")
        else:
            delta -= 2.0
    elif eff_weather == WeatherCondition.WARM:
        if has_outer:
            delta -= 6.0
            vibe_nudge -= 1
        else:
            delta += 3.0
            if any(kw in item_text for kw in BREATHABLE_KEYWORDS):
                delta += 1.5
            why.append("Unlayered breathable silhouette suited for warm weather.")

    # Palette tailoring
    if eff_palette == PalettePreference.NEUTRALS:
        if colours and colours.issubset(NEUTRALS):
            delta += 5.0
            vibe_nudge += 2
            why.append("Aligned with preferred Neutrals palette.")
        else:
            delta -= 2.5
    elif eff_palette == PalettePreference.EARTH_TONES:
        earth_hits = sum(1 for i in items if i.get("colour") in EARTH_TONES)
        if earth_hits > 0:
            delta += 4.0 + min(2.0, earth_hits)
            vibe_nudge += 2
            why.append("Earth-tone colours match your palette preference.")
        else:
            delta -= 2.5
    elif eff_palette == PalettePreference.MONOCHROME:
        if len(colours) <= 1 or colours.issubset(MONOCHROME_COLORS):
            delta += 5.0
            vibe_nudge += 2
            why.append("Monochrome tone alignment.")
        else:
            delta -= 2.5
    elif eff_palette == PalettePreference.BOLD_ACCENT:
        if colours & BOLD_ACCENTS:
            delta += 5.0
            vibe_nudge += 2
            why.append("Includes a bold accent colour piece.")
        else:
            delta -= 2.0

    # Layering tailoring
    if eff_layering == LayeringPreference.LIGHT:
        if has_outer:
            delta -= 5.0
        else:
            delta += 3.0
            why.append("Clean single-layer profile matches light layering.")
    elif eff_layering == LayeringPreference.LAYERED:
        if has_outer:
            delta += 5.0
            vibe_nudge += 1
            why.append("Multi-layer styling matches layered preference.")
        else:
            delta -= 4.0
        if has_accessory:
            delta += 2.0

    # Free-text style notes keyword matching
    if notes_clean:
        tokens = [t for t in re.findall(r"[a-z]{3,}", notes_clean) if t not in {"with", "and", "for", "the", "outfit", "style"}]
        matched_tokens: list[str] = []
        for tok in dict.fromkeys(tokens):
            if tok in item_text:
                matched_tokens.append(tok)
            elif tok in {"warm", "cozy"} and (has_outer or "sweater" in item_text or "knit" in item_text):
                matched_tokens.append(tok)
            elif tok in {"breathable", "light", "summer"} and not has_outer:
                matched_tokens.append(tok)
            elif tok in {"formal", "tailored", "office"} and any(i.get("formality") in {"SMART_CASUAL", "FORMAL"} for i in items):
                matched_tokens.append(tok)
        if matched_tokens:
            delta += min(9.0, len(matched_tokens) * 3.5)
            vibe_nudge += 1
            why.append(f"Matches style notes ({', '.join(matched_tokens[:3])}).")

    adjusted = ScoreBreakdownSchema(
        completeness=score.completeness,
        colour=score.colour,
        formality=max(4, min(25, score.formality + formality_nudge)),
        vibe=max(0, min(15, score.vibe + vibe_nudge)),
    )
    return adjusted, why, float(adjusted.total) + delta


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
    weather: WeatherCondition | None = None,
    preferred_palette: PalettePreference | None = None,
    layering: LayeringPreference | None = None,
    include_accessories: bool = True,
    style_notes: str = "",
) -> list[ScoredOutfitResponse]:
    """Deterministic rule-based recommendation matching Android OutfitRecommender."""
    tops = [i for i in wardrobe if i.get("category") == "TOPS"]
    bottoms = [i for i in wardrobe if i.get("category") == "BOTTOMS"]
    dresses = [i for i in wardrobe if i.get("category") == "DRESSES"]
    outers = [i for i in wardrobe if i.get("category") == "OUTERWEAR"]
    shoes = [i for i in wardrobe if i.get("category") == "SHOES"]
    accessories = [i for i in wardrobe if i.get("category") == "ACCESSORIES"] if include_accessories else []

    outer_opts = [None, *outers]
    shoe_opts = [None, *shoes]
    candidates: list[tuple[float, ScoredOutfitResponse]] = []

    if tops and bottoms:
        for top in tops:
            for bottom in bottoms:
                for outer in outer_opts:
                    for shoe in shoe_opts:
                        base_items = [x for x in (top, bottom, outer, shoe) if x is not None]
                        acc = _pick_best_accessory(base_items, accessories, occasion, vibe)
                        items = [*base_items, acc] if acc is not None else base_items
                        score, why = _score_outfit(
                            items,
                            occasion,
                            vibe,
                            has_outer=outer is not None,
                            has_shoe=shoe is not None,
                            base_reason=f"Complete base: {top['name']} + {bottom['name']}.",
                        )
                        if acc is not None:
                            why.append(f"Finished with {acc['name']}.")
                        score, why, rank_score = _apply_tailoring(
                            items=items,
                            score=score,
                            why=why,
                            has_outer=outer is not None,
                            has_accessory=acc is not None,
                            weather=weather,
                            preferred_palette=preferred_palette,
                            layering=layering,
                            style_notes=style_notes,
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
                        if acc is not None:
                            outfit_id += f"-{acc['id']}"
                        candidates.append(
                            (
                                rank_score,
                                ScoredOutfitResponse(
                                    id=outfit_id,
                                    title=title,
                                    items=[WardrobeItemResponse(**x) for x in items],
                                    occasion=occasion,
                                    score=score,
                                    why_it_works=why,
                                    match_percent=min(100, max(0, score.total)),
                                ),
                            )
                        )

    for dress in dresses:
        for outer in outer_opts:
            for shoe in shoe_opts:
                base_items = [x for x in (dress, outer, shoe) if x is not None]
                acc = _pick_best_accessory(base_items, accessories, occasion, vibe)
                items = [*base_items, acc] if acc is not None else base_items
                score, why = _score_outfit(
                    items,
                    occasion,
                    vibe,
                    has_outer=outer is not None,
                    has_shoe=shoe is not None,
                    base_reason=f"One-piece base: {dress['name']} — complete silhouette alone.",
                )
                if acc is not None:
                    why.append(f"Finished with {acc['name']}.")
                score, why, rank_score = _apply_tailoring(
                    items=items,
                    score=score,
                    why=why,
                    has_outer=outer is not None,
                    has_accessory=acc is not None,
                    weather=weather,
                    preferred_palette=preferred_palette,
                    layering=layering,
                    style_notes=style_notes,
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
                if acc is not None:
                    outfit_id += f"-{acc['id']}"
                candidates.append(
                    (
                        rank_score,
                        ScoredOutfitResponse(
                            id=outfit_id,
                            title=title,
                            items=[WardrobeItemResponse(**x) for x in items],
                            occasion=occasion,
                            score=score,
                            why_it_works=why,
                            match_percent=min(100, max(0, score.total)),
                        ),
                    )
                )

    candidates.sort(key=lambda pair: (pair[0], pair[1].score.total), reverse=True)
    return [pair[1] for pair in candidates[:max_results]]


def _build_prompt(
    user: dict,
    wardrobe: list[dict],
    worn_history: list[dict],
    occasion: Occasion,
    vibe: Vibe | None,
    max_results: int,
    weather: WeatherCondition | None = None,
    preferred_palette: PalettePreference | None = None,
    layering: LayeringPreference | None = None,
    include_accessories: bool = True,
    style_notes: str = "",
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
        "weather": (weather or WeatherCondition.MILD).value,
        "preferred_palette": (preferred_palette or PalettePreference.ANY).value,
        "layering": (layering or LayeringPreference.BALANCED).value,
        "include_accessories": include_accessories,
        "style_notes": (style_notes or "").strip(),
        "max_results": max_results,
        "recent_worn_item_ids": [h.get("item_ids", []) for h in worn_history[:5]],
        "wardrobe": compact_items,
    }
    return (
        "You are an AI fashion stylist. Build up to max_results outfits from the user's wardrobe.\n"
        "Each outfit must use ONLY valid item IDs from `wardrobe`, and must have either a TOPS+BOTTOMS pair "
        "or a DRESSES item, plus optional OUTERWEAR, SHOES, and (when include_accessories is true) ACCESSORIES.\n"
        "Tailor selections to `weather`, `preferred_palette`, `layering`, and `style_notes`, and avoid repeating "
        "outfits in recent_worn_item_ids.\n"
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
    cleaned = re.sub(r"^```(?:json)?\s*", "", raw_json.strip(), flags=re.IGNORECASE)
    cleaned = re.sub(r"\s*```$", "", cleaned).strip()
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
    weather: WeatherCondition | None = None,
    preferred_palette: PalettePreference | None = None,
    layering: LayeringPreference | None = None,
    include_accessories: bool = True,
    style_notes: str = "",
) -> tuple[str, list[ScoredOutfitResponse]]:
    """Recommend outfits via OpenAI/Anthropic/Gemini, falling back to deterministic rules."""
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
            prompt = _build_prompt(
                user=user,
                wardrobe=wardrobe,
                worn_history=worn_history,
                occasion=occasion,
                vibe=vibe,
                max_results=max_results,
                weather=weather,
                preferred_palette=preferred_palette,
                layering=layering,
                include_accessories=include_accessories,
                style_notes=style_notes,
            )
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

    return "rule_fallback", fallback_recommend(
        wardrobe=wardrobe,
        occasion=occasion,
        vibe=vibe,
        max_results=max_results,
        weather=weather,
        preferred_palette=preferred_palette,
        layering=layering,
        include_accessories=include_accessories,
        style_notes=style_notes,
    )
