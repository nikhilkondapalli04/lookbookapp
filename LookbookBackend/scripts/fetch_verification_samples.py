from __future__ import annotations

import argparse
import io
import json
import sys
from pathlib import Path
from typing import Any
from urllib.parse import quote

import httpx
from PIL import Image, ImageOps

BACKEND_ROOT = Path(__file__).resolve().parents[1]
OUT_DIR = BACKEND_ROOT / "data" / "samples" / "verification"
SINGLE_DIR = OUT_DIR / "single_items"
MULTI_DIR = OUT_DIR / "multi_item"
MANIFEST_PATH = OUT_DIR / "manifest.json"
SPLIT_MANIFEST_PATH = BACKEND_ROOT / "data" / "datasets" / "split_manifest.json"

HF_BASE = "https://datasets-server.huggingface.co"

# Curated queries on ashraq/fashion-product-images-small across all 6 small categories.
SINGLE_CATEGORY_SPECS: list[tuple[str, list[tuple[str, int, int]]]] = [
    ("TOPS", [("Shirts", 2, 120), ("Tshirts", 1, 140)]),
    ("OUTERWEAR", [("Blazers", 2, 0), ("Jackets", 1, 40)]),
    ("BOTTOMS", [("Trousers", 2, 30), ("Jeans", 1, 50)]),
    ("DRESSES", [("Dresses", 3, 25)]),
    ("SHOES", [("Formal Shoes", 2, 20), ("Casual Shoes", 1, 40)]),
    ("ACCESSORIES", [("Watches", 3, 10), ("Sunglasses", 1, 15), ("Handbags", 1, 15)]),
]

# Fashionpedia ClassLabel index -> Lookbook small category mapping
FASHIONPEDIA_TO_LOOKBOOK: dict[str, str] = {
    "shirt, blouse": "TOPS",
    "top, t-shirt, sweatshirt": "TOPS",
    "sweater": "TOPS",
    "cardigan": "OUTERWEAR",
    "jacket": "OUTERWEAR",
    "coat": "OUTERWEAR",
    "vest": "OUTERWEAR",
    "cape": "OUTERWEAR",
    "pants": "BOTTOMS",
    "shorts": "BOTTOMS",
    "skirt": "BOTTOMS",
    "dress": "DRESSES",
    "jumpsuit": "DRESSES",
    "shoe": "SHOES",
    "watch": "ACCESSORIES",
    "glasses": "ACCESSORIES",
    "bag, wallet": "ACCESSORIES",
    "belt": "ACCESSORIES",
    "hat": "ACCESSORIES",
    "scarf": "ACCESSORIES",
}


def _download_image(client: httpx.Client, url: str) -> Image.Image:
    resp = client.get(url, follow_redirects=True)
    resp.raise_for_status()
    with Image.open(io.BytesIO(resp.content)) as im:
        transposed = ImageOps.exif_transpose(im)
        transposed.load()
        return transposed.convert("RGB")


def _fetch_hf_filter_rows(
    client: httpx.Client,
    dataset: str,
    where: str,
    offset: int,
    length: int,
) -> list[dict[str, Any]]:
    encoded_where = quote(where, safe="")
    url = (
        f"{HF_BASE}/filter?dataset={quote(dataset, safe='')}"
        f"&config=default&split=train&where={encoded_where}"
        f"&offset={offset}&length={length}"
    )
    last_exc: Exception | None = None
    for _ in range(3):
        try:
            resp = client.get(url)
            resp.raise_for_status()
            return resp.json().get("rows") or []
        except Exception as exc:
            last_exc = exc
    raise RuntimeError(f"Failed HF query {where}: {last_exc}")


def _load_known_train_ids() -> set[str]:
    if not SPLIT_MANIFEST_PATH.is_file():
        return set()
    try:
        payload = json.loads(SPLIT_MANIFEST_PATH.read_text(encoding="utf-8"))
        return {
            str(r["id"]).removeprefix("hf_")
            for r in payload.get("records", [])
            if r.get("source") == "hf_fashion" and r.get("split") == "train"
        }
    except Exception:
        return set()


def fetch_single_items(client: httpx.Client, force: bool = False) -> list[dict[str, Any]]:
    train_ids = _load_known_train_ids()
    records: list[dict[str, Any]] = []
    seen_ids: set[str] = set()

    for category, queries in SINGLE_CATEGORY_SPECS:
        cat_dir = SINGLE_DIR / category
        cat_dir.mkdir(parents=True, exist_ok=True)

        for article_type, want_count, start_offset in queries:
            rows = _fetch_hf_filter_rows(
                client=client,
                dataset="ashraq/fashion-product-images-small",
                where=f'"articleType"=\'{article_type}\'',
                offset=start_offset,
                length=max(20, want_count * 6),
            )
            picked = 0
            for wrap in rows:
                if picked >= want_count:
                    break
                row = wrap.get("row") or {}
                item_id = str(row.get("id") or "")
                img_src = (row.get("image") or {}).get("src")
                if not item_id or not img_src or item_id in seen_ids or item_id in train_ids:
                    continue

                filename = f"hf_{article_type.lower().replace(' ', '_')}_{item_id}.jpg"
                out_path = cat_dir / filename
                try:
                    if out_path.is_file() and not force:
                        with Image.open(out_path) as existing:
                            w, h = existing.size
                    else:
                        img = _download_image(client, img_src)
                        w, h = img.size
                        img.save(out_path, format="JPEG", quality=95)
                except Exception as exc:
                    print(f"[warn] failed downloading {category}/{article_type} {item_id}: {exc}")
                    continue

                seen_ids.add(item_id)
                picked += 1
                records.append(
                    {
                        "id": f"single_{category.lower()}_{item_id}",
                        "sample_type": "single_item",
                        "dataset": "ashraq/fashion-product-images-small",
                        "dataset_item_id": item_id,
                        "article_type": article_type,
                        "product_name": str(row.get("productDisplayName") or article_type),
                        "expected_category": category,
                        "expected_categories": [category],
                        "rel_path": out_path.relative_to(BACKEND_ROOT).as_posix(),
                        "width": w,
                        "height": h,
                        "source_url": img_src,
                    }
                )
    return records


def fetch_fashionpedia_outfits(
    client: httpx.Client,
    target_count: int = 5,
    force: bool = False,
) -> list[dict[str, Any]]:
    MULTI_DIR.mkdir(parents=True, exist_ok=True)
    resp = client.get(
        f"{HF_BASE}/rows",
        params={
            "dataset": "detection-datasets/fashionpedia",
            "config": "default",
            "split": "val",
            "offset": 0,
            "length": 35,
        },
    )
    resp.raise_for_status()
    payload = resp.json()
    features = payload.get("features") or []
    cat_names: list[str] = []
    for feat in features:
        if feat.get("name") == "objects":
            cat_names = feat["type"]["category"]["feature"]["names"]
            break

    outfits: list[dict[str, Any]] = []
    have_dress_outfit = False

    for wrap in payload.get("rows") or []:
        if len(outfits) >= target_count:
            break
        row = wrap.get("row") or {}
        image_id = row.get("image_id")
        img_obj = row.get("image") or {}
        src = img_obj.get("src")
        w = int(row.get("width") or img_obj.get("width") or 0)
        h = int(row.get("height") or img_obj.get("height") or 0)
        if not src or not image_id:
            continue

        # Prefer vertical full-body portraits (h > w) with clear multi-garment sets
        if h <= w:
            continue

        raw_cats = [cat_names[idx] for idx in (row.get("objects") or {}).get("category", []) if idx < len(cat_names)]
        mapped = []
        for c in raw_cats:
            lb = FASHIONPEDIA_TO_LOOKBOOK.get(c)
            if lb and lb not in mapped:
                mapped.append(lb)

        core_garments = [c for c in mapped if c in {"TOPS", "OUTERWEAR", "BOTTOMS", "DRESSES", "SHOES"}]
        if len(core_garments) < 2:
            continue

        is_dress_look = "DRESSES" in mapped
        if is_dress_look and have_dress_outfit and len(outfits) < target_count - 1:
            continue

        out_path = MULTI_DIR / f"fashionpedia_{image_id}.jpg"
        try:
            if out_path.is_file() and not force:
                with Image.open(out_path) as existing:
                    real_w, real_h = existing.size
            else:
                img = _download_image(client, src)
                real_w, real_h = img.size
                img.save(out_path, format="JPEG", quality=92)
        except Exception as exc:
            print(f"[warn] failed downloading fashionpedia {image_id}: {exc}")
            continue

        if is_dress_look:
            have_dress_outfit = True

        outfits.append(
            {
                "id": f"outfit_fashionpedia_{image_id}",
                "sample_type": "multi_item_full_outfit",
                "dataset": "detection-datasets/fashionpedia",
                "dataset_item_id": str(image_id),
                "article_type": "Full Outfit",
                "product_name": f"Fashionpedia Outfit #{image_id} ({', '.join(mapped)})",
                "expected_category": None,
                "expected_categories": mapped,
                "rel_path": out_path.relative_to(BACKEND_ROOT).as_posix(),
                "width": real_w,
                "height": real_h,
                "source_url": src,
            }
        )
    return outfits


def _trim_white_margin(img: Image.Image, threshold: int = 244) -> Image.Image:
    rgb = img.convert("RGB")
    w, h = rgb.size
    px = rgb.load()
    min_x, min_y, max_x, max_y = w, h, -1, -1
    for y in range(h):
        for x in range(w):
            r, g, b = px[x, y]
            if r < threshold or g < threshold or b < threshold:
                if x < min_x:
                    min_x = x
                if x > max_x:
                    max_x = x
                if y < min_y:
                    min_y = y
                if y > max_y:
                    max_y = y
    if max_x <= min_x or max_y <= min_y:
        return rgb
    pad = 4
    return rgb.crop((max(0, min_x - pad), max(0, min_y - pad), min(w, max_x + pad), min(h, max_y + pad)))


def build_studio_flatlay_samples(
    single_records: list[dict[str, Any]],
    force: bool = False,
) -> list[dict[str, Any]]:
    """
    Assemble realistic studio flat-lay boards on a neutral #FFFFFF studio background using the
    materialized real single-garment product photos (Outerwear + Top + Watch + Bottoms + Shoes),
    matching the reference flat-lay arrangement for deterministic offline multi-item testing.
    """
    by_cat: dict[str, list[dict[str, Any]]] = {}
    for rec in single_records:
        by_cat.setdefault(rec["expected_category"], []).append(rec)

    def _pick(cat: str, idx: int = 0) -> dict[str, Any] | None:
        items = by_cat.get(cat) or []
        if not items:
            return None
        return items[idx % len(items)]

    configs = [
        {
            "id": "flatlay_studio_separates_01",
            "filename": "flatlay_studio_separates_01.jpg",
            "title": "Real Product Flat-Lay (Outerwear + Top + Watch + Bottoms + Shoes)",
            "slots": [
                ("OUTERWEAR", 0, (24, 24, 155, 195)),
                ("TOPS", 0, (200, 24, 150, 180)),
                ("ACCESSORIES", 0, (375, 130, 80, 105)),
                ("BOTTOMS", 0, (145, 225, 155, 225)),
                ("SHOES", 0, (155, 470, 155, 100)),
            ],
        },
        {
            "id": "flatlay_studio_capsule_02",
            "filename": "flatlay_studio_capsule_02.jpg",
            "title": "Real Product Flat-Lay Capsule (Top + Watch + Bottoms + Shoes)",
            "slots": [
                ("TOPS", 1, (75, 24, 175, 190)),
                ("ACCESSORIES", 1, (315, 95, 90, 115)),
                ("BOTTOMS", 1, (115, 230, 170, 225)),
                ("SHOES", 1, (130, 475, 165, 100)),
            ],
        },
    ]

    flatlays: list[dict[str, Any]] = []
    for cfg in configs:
        out_path = MULTI_DIR / cfg["filename"]
        expected_cats: list[str] = []
        source_ids: list[str] = []
        canvas = Image.new("RGB", (480, 600), (255, 255, 255))

        for cat, pick_idx, (x, y, box_w, box_h) in cfg["slots"]:
            rec = _pick(cat, pick_idx)
            if rec is None:
                continue
            expected_cats.append(cat)
            source_ids.append(rec["dataset_item_id"])
            item_path = BACKEND_ROOT / rec["rel_path"]
            with Image.open(item_path) as im:
                cropped = _trim_white_margin(im)
                scaled = ImageOps.contain(cropped, (box_w, box_h), Image.Resampling.LANCZOS)
                paste_x = x + (box_w - scaled.width) // 2
                paste_y = y + (box_h - scaled.height) // 2
                canvas.paste(scaled, (paste_x, paste_y))

        if force or not out_path.is_file():
            canvas.save(out_path, format="JPEG", quality=94)

        flatlays.append(
            {
                "id": cfg["id"],
                "sample_type": "multi_item_flatlay",
                "dataset": "ashraq/fashion-product-images-small (studio flat-lay arrangement)",
                "dataset_item_id": ",".join(source_ids),
                "article_type": "Flat-Lay Outfit",
                "product_name": cfg["title"],
                "expected_category": None,
                "expected_categories": expected_cats,
                "rel_path": out_path.relative_to(BACKEND_ROOT).as_posix(),
                "width": canvas.width,
                "height": canvas.height,
                "source_url": None,
            }
        )
    return flatlays


def main() -> int:
    parser = argparse.ArgumentParser(description="Materialize real online fashion verification samples.")
    parser.add_argument("--force", action="store_true", help="Re-download and overwrite existing files.")
    args = parser.parse_args()

    OUT_DIR.mkdir(parents=True, exist_ok=True)
    with httpx.Client(timeout=30.0) as client:
        singles = fetch_single_items(client, force=args.force)
        outfits = fetch_fashionpedia_outfits(client, target_count=5, force=args.force)

    flatlays = build_studio_flatlay_samples(singles, force=args.force)
    all_records = singles + outfits + flatlays

    manifest = {
        "version": 1,
        "datasets": [
            "ashraq/fashion-product-images-small",
            "detection-datasets/fashionpedia",
        ],
        "counts": {
            "total": len(all_records),
            "single_item": len(singles),
            "multi_item_full_outfit": len(outfits),
            "multi_item_flatlay": len(flatlays),
        },
        "samples": all_records,
    }
    MANIFEST_PATH.write_text(json.dumps(manifest, indent=2), encoding="utf-8")
    print(f"[ok] Wrote {len(all_records)} verification samples to {MANIFEST_PATH}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
