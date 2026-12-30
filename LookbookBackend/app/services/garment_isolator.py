from __future__ import annotations

import base64
import io
import json
import logging
import re
from dataclasses import dataclass
from typing import Any

import httpx
import numpy as np
from PIL import Image, ImageFilter
try:
    from scipy import ndimage
except ImportError:
    from collections import deque

    class _NumpyNdimageFallback:
        """Lightweight NumPy + Pillow drop-in for scipy.ndimage on serverless runtimes."""

        @staticmethod
        def uniform_filter(arr: np.ndarray, size: int = 3) -> np.ndarray:
            pad = size // 2
            padded = np.pad(arr.astype(np.float32), pad, mode="edge")
            out = np.zeros_like(arr, dtype=np.float32)
            for dy in range(size):
                for dx in range(size):
                    out += padded[dy : dy + arr.shape[0], dx : dx + arr.shape[1]]
            return out / float(size * size)

        @staticmethod
        def sobel(arr: np.ndarray, axis: int = 0) -> np.ndarray:
            p = np.pad(arr.astype(np.float32), 1, mode="edge")
            h, w = arr.shape
            if axis == 1:
                return (
                    (p[0:h, 2:w+2] + 2.0 * p[1:h+1, 2:w+2] + p[2:h+2, 2:w+2])
                    - (p[0:h, 0:w] + 2.0 * p[1:h+1, 0:w] + p[2:h+2, 0:w])
                )
            return (
                (p[2:h+2, 0:w] + 2.0 * p[2:h+2, 1:w+1] + p[2:h+2, 2:w+2])
                - (p[0:h, 0:w] + 2.0 * p[0:h, 1:w+1] + p[0:h, 2:w+2])
            )

        @staticmethod
        def binary_dilation(mask: np.ndarray, structure: np.ndarray | None = None, iterations: int = 1) -> np.ndarray:
            cur = mask.astype(bool)
            r = (structure.shape[0] // 2) if structure is not None else 1
            for _ in range(max(1, iterations)):
                p = np.pad(cur, r, mode="constant", constant_values=False)
                out = np.zeros_like(cur, dtype=bool)
                h, w = cur.shape
                for dy in range(2 * r + 1):
                    for dx in range(2 * r + 1):
                        out |= p[dy : dy + h, dx : dx + w]
                cur = out
            return cur

        @staticmethod
        def binary_erosion(mask: np.ndarray, structure: np.ndarray | None = None, iterations: int = 1) -> np.ndarray:
            cur = mask.astype(bool)
            r = (structure.shape[0] // 2) if structure is not None else 1
            for _ in range(max(1, iterations)):
                p = np.pad(cur, r, mode="constant", constant_values=False)
                out = np.ones_like(cur, dtype=bool)
                h, w = cur.shape
                for dy in range(2 * r + 1):
                    for dx in range(2 * r + 1):
                        out &= p[dy : dy + h, dx : dx + w]
                cur = out
            return cur

        @classmethod
        def binary_closing(cls, mask: np.ndarray, structure: np.ndarray | None = None, iterations: int = 1) -> np.ndarray:
            dil = cls.binary_dilation(mask, structure=structure, iterations=iterations)
            return cls.binary_erosion(dil, structure=structure, iterations=iterations)

        @classmethod
        def binary_opening(cls, mask: np.ndarray, structure: np.ndarray | None = None, iterations: int = 1) -> np.ndarray:
            ero = cls.binary_erosion(mask, structure=structure, iterations=iterations)
            return cls.binary_dilation(ero, structure=structure, iterations=iterations)

        @staticmethod
        def binary_fill_holes(mask: np.ndarray) -> np.ndarray:
            h, w = mask.shape
            bg = ~mask.astype(bool)
            visited = np.zeros((h, w), dtype=bool)
            q: deque[tuple[int, int]] = deque()
            for x in range(w):
                if bg[0, x]:
                    visited[0, x] = True
                    q.append((0, x))
                if bg[h - 1, x] and not visited[h - 1, x]:
                    visited[h - 1, x] = True
                    q.append((h - 1, x))
            for y in range(h):
                if bg[y, 0] and not visited[y, 0]:
                    visited[y, 0] = True
                    q.append((y, 0))
                if bg[y, w - 1] and not visited[y, w - 1]:
                    visited[y, w - 1] = True
                    q.append((y, w - 1))
            while q:
                cy, cx = q.popleft()
                for dy, dx in ((-1, 0), (1, 0), (0, -1), (0, 1)):
                    ny, nx = cy + dy, cx + dx
                    if 0 <= ny < h and 0 <= nx < w and bg[ny, nx] and not visited[ny, nx]:
                        visited[ny, nx] = True
                        q.append((ny, nx))
            return ~visited

        @staticmethod
        def label(mask: np.ndarray) -> tuple[np.ndarray, int]:
            h, w = mask.shape
            m = mask.astype(bool)
            labels = np.zeros((h, w), dtype=np.int32)
            cur_id = 0
            for y in range(h):
                for x in range(w):
                    if m[y, x] and labels[y, x] == 0:
                        cur_id += 1
                        labels[y, x] = cur_id
                        q = deque([(y, x)])
                        while q:
                            cy, cx = q.popleft()
                            for dy, dx in ((-1, 0), (1, 0), (0, -1), (0, 1)):
                                ny, nx = cy + dy, cx + dx
                                if 0 <= ny < h and 0 <= nx < w and m[ny, nx] and labels[ny, nx] == 0:
                                    labels[ny, nx] = cur_id
                                    q.append((ny, nx))
            return labels, cur_id

        @staticmethod
        def gaussian_filter(arr: np.ndarray, sigma: float = 1.0) -> np.ndarray:
            pil = Image.fromarray(np.clip(arr, 0, 255).astype(np.uint8))
            blurred = pil.filter(ImageFilter.GaussianBlur(radius=sigma))
            return np.asarray(blurred, dtype=np.float32)

    ndimage = _NumpyNdimageFallback()  # type: ignore[assignment]

from app.ml.features import analyze_colour_and_pattern
from app.schemas.models import (
    Category,
    ColourFamily,
    Formality,
    NormalizedBBox,
    Pattern,
    Vibe,
)
from app.services.garment_classifier import GarmentClassificationResult, GarmentClassifierService

logger = logging.getLogger("lookbook.garment_isolator")

ACCESSORY_SUBTYPE_NAMES = {
    "watch": "Watch",
    "sunglasses": "Sunglasses",
    "handbag": "Handbag",
    "belt": "Belt",
    "accessory": "Accessory",
}

MAX_BASE64_DIM = 512


@dataclass
class IsolatedGarmentDraft:
    temp_id: str
    suggested_name: str
    category: Category
    colour: ColourFamily
    pattern: Pattern
    formality: Formality
    vibes: list[Vibe]
    confidence: float
    bbox: NormalizedBBox
    rgba_image: Image.Image
    png_bytes: bytes
    isolated_png_base64: str
    has_alpha: bool = True


@dataclass
class IsolationPipelineResult:
    is_wearable: bool
    is_multi_item: bool
    reason: str
    items: list[IsolatedGarmentDraft]


@dataclass(frozen=True)
class AccessoryDetectionResult:
    is_accessory: bool
    subtype: str
    confidence: float
    reason: str


def _is_blank_or_noise_frame(rgb_img: Image.Image) -> tuple[bool, str]:
    """
    Fast pre-gate rejecting blank, uniform wall, flat skin-tone, or pure random noise frames.
    Matches the strict wearable-gating contract.
    """
    small = np.asarray(rgb_img.convert("RGB").resize((128, 128), Image.Resampling.BILINEAR), dtype=np.float32) / 255.0
    lum = 0.299 * small[..., 0] + 0.587 * small[..., 1] + 0.114 * small[..., 2]
    lum_std = float(np.std(lum))

    dx = np.abs(lum[:, :-1] - lum[:, 1:])
    dy = np.abs(lum[:-1, :] - lum[1:, :])
    mean_edge = float(0.5 * (dx.mean() + dy.mean()))

    if lum_std < 0.022 and mean_edge < 0.014:
        return True, "Rejected blank or uniform surface image."

    # Pure high-frequency random noise: almost all variance is pixel-to-pixel noise
    smooth = ndimage.uniform_filter(lum, size=3)
    hf_std = float(np.std(lum - smooth))
    hf_ratio = hf_std / max(lum_std, 1e-6)
    if mean_edge > 0.15 and hf_ratio > 0.84:
        return True, "Rejected random noise frame without coherent garment structure."

    return False, ""


def _estimate_border_bg_colors(arr: np.ndarray, border_frac: float = 0.05) -> tuple[np.ndarray, np.ndarray]:
    """
    Sample outer border pixels and cluster into up to 2 dominant background RGB centers.
    Returns (centers [K, 3], border_mask [H, W]).
    """
    h, w, _ = arr.shape
    bw = max(2, int(round(min(h, w) * border_frac)))
    border_mask = np.zeros((h, w), dtype=bool)
    border_mask[:bw, :] = True
    border_mask[-bw:, :] = True
    border_mask[:, :bw] = True
    border_mask[:, -bw:] = True

    border_px = arr[border_mask]
    c0 = border_px.mean(axis=0)
    dists = np.linalg.norm(border_px - c0[None, :], axis=1)
    if float(dists.std()) <= 11.0 or len(border_px) < 16:
        return c0.reshape(1, 3), border_mask

    # Original 2-mean clustering along highest-variance RGB channel
    split_ch = int(np.argmax(border_px.var(axis=0)))
    med = float(np.median(border_px[:, split_ch]))
    g1 = border_px[border_px[:, split_ch] <= med]
    g2 = border_px[border_px[:, split_ch] > med]
    if len(g1) == 0 or len(g2) == 0:
        return c0.reshape(1, 3), border_mask

    centers = np.stack([g1.mean(axis=0), g2.mean(axis=0)], axis=0)
    for _ in range(6):
        d = np.linalg.norm(border_px[:, None, :] - centers[None, :, :], axis=2)
        assign = np.argmin(d, axis=1)
        new_centers = []
        for k in range(2):
            pts = border_px[assign == k]
            new_centers.append(pts.mean(axis=0) if len(pts) > 0 else centers[k])
        centers = np.stack(new_centers, axis=0)

    if float(np.linalg.norm(centers[0] - centers[1])) < 14.0:
        return centers.mean(axis=0, keepdims=True), border_mask
    return centers, border_mask


def _compute_bg_distance_and_edges(arr: np.ndarray, centers: np.ndarray) -> tuple[np.ndarray, np.ndarray]:
    """Compute per-pixel RGB distance to nearest background center and Sobel edge magnitude."""
    dists = np.linalg.norm(arr[:, :, None, :] - centers[None, None, :, :], axis=3)
    bg_dist = np.min(dists, axis=2)

    lum = 0.299 * arr[..., 0] + 0.587 * arr[..., 1] + 0.114 * arr[..., 2]
    gx = ndimage.sobel(lum, axis=1) / 4.0
    gy = ndimage.sobel(lum, axis=0) / 4.0
    edges = np.hypot(gx, gy)
    return bg_dist, edges


def _otsu_threshold(values: np.ndarray, bins: int = 64) -> float:
    vmin = float(values.min())
    vmax = float(values.max())
    if vmax - vmin < 1e-6:
        return vmin
    hist, bin_edges = np.histogram(values.ravel(), bins=bins, range=(vmin, vmax))
    hist = hist.astype(np.float64)
    total = hist.sum()
    if total <= 0:
        return 0.5 * (vmin + vmax)
    bin_centers = 0.5 * (bin_edges[:-1] + bin_edges[1:])
    weight1 = np.cumsum(hist)
    weight2 = total - weight1
    mean1 = np.cumsum(hist * bin_centers) / np.maximum(weight1, 1e-9)
    mean2 = (np.cumsum((hist * bin_centers)[::-1]) / np.maximum(weight2[::-1], 1e-9))[::-1]
    between = weight1[:-1] * weight2[1:] * (mean1[:-1] - mean2[1:]) ** 2
    idx = int(np.argmax(between))
    return float(bin_centers[idx])


def remove_background_rgba(crop_img: Image.Image) -> tuple[Image.Image, bytes]:
    """
    Original RGBA background removal with edge-barrier protection and
    minimum foreground-retention fallback.
    """
    rgb = crop_img.convert("RGB")
    h_orig, w_orig = rgb.height, rgb.width
    work = rgb
    if max(h_orig, w_orig) > 640:
        scale = 640.0 / max(h_orig, w_orig)
        work = rgb.resize(
            (max(16, int(round(w_orig * scale))), max(16, int(round(h_orig * scale)))),
            Image.Resampling.LANCZOS,
        )

    arr = np.asarray(work, dtype=np.float32)
    h, w, _ = arr.shape
    centers, border_mask = _estimate_border_bg_colors(arr, border_frac=0.05)
    bg_dist, edges = _compute_bg_distance_and_edges(arr, centers)

    border_d = bg_dist[border_mask]
    border_e = edges[border_mask]
    bg_noise = float(np.percentile(border_d, 90))
    bg_thresh = max(18.0, min(42.0, bg_noise * 1.45 + 14.0))
    bg_thresh_loose = max(bg_thresh + 10.0, min(58.0, bg_noise * 1.85 + 24.0))
    edge_thresh = max(10.0, float(np.percentile(border_e, 90)) * 1.3 + 8.0)
    edge_barrier_thresh = max(14.0, float(np.percentile(edges, 75)) * 0.9 + 7.0)

    # Edge-barrier protection prevents flood-fill leaking across faint white-on-white seams
    edge_barrier = ndimage.binary_dilation(edges > edge_barrier_thresh, iterations=2)
    walkable = (bg_dist < bg_thresh_loose) & (~edge_barrier)

    outer_ring = np.zeros((h, w), dtype=bool)
    outer_ring[0, :] = True
    outer_ring[-1, :] = True
    outer_ring[:, 0] = True
    outer_ring[:, -1] = True
    seeds = outer_ring & (bg_dist < bg_thresh) & (edges < edge_thresh) & walkable

    labeled, _ = ndimage.label(walkable)
    seed_labels = np.unique(labeled[seeds])
    seed_labels = seed_labels[seed_labels > 0]

    bg_mask = np.isin(labeled, seed_labels)
    fg_mask = ~bg_mask
    fg_mask = ndimage.binary_fill_holes(fg_mask)
    if int(fg_mask.sum()) > 50:
        opened = ndimage.binary_opening(fg_mask, iterations=1)
        if int(opened.sum()) >= int(0.4 * fg_mask.sum()):
            fg_mask = opened

    # Minimum foreground-retention fallback (guards white-on-white / low-contrast garments)
    fg_ratio = float(fg_mask.mean())
    cy0, cy1 = int(0.35 * h), int(0.65 * h)
    cx0, cx1 = int(0.35 * w), int(0.65 * w)
    center_cov = float(fg_mask[cy0:cy1, cx0:cx1].mean()) if cy1 > cy0 and cx1 > cx0 else fg_ratio
    if fg_ratio < 0.15 or center_cov < 0.22:
        yy, xx = np.mgrid[0:h, 0:w]
        ny = (yy - 0.5 * (h - 1)) / max(0.34 * h, 1.0)
        nx = (xx - 0.5 * (w - 1)) / max(0.34 * w, 1.0)
        center_prior = np.exp(-0.5 * (nx * nx + ny * ny)).astype(np.float32)

        d_norm = np.clip(bg_dist / max(float(np.percentile(bg_dist, 98)), 1.0), 0.0, 1.0)
        e_norm = np.clip(edges / max(float(np.percentile(edges, 98)), 1.0), 0.0, 1.0)
        saliency = 0.62 * d_norm + 0.28 * center_prior + 0.20 * e_norm
        thr = _otsu_threshold(saliency)
        fallback_fg = saliency >= thr
        fallback_fg = ndimage.binary_closing(fallback_fg, iterations=2)
        fallback_fg = ndimage.binary_fill_holes(fallback_fg)

        fb_ratio = float(fallback_fg.mean())
        if fb_ratio < 0.18:
            fallback_fg = saliency >= float(np.percentile(saliency, 72))
            fallback_fg = ndimage.binary_closing(fallback_fg, iterations=2)
            fallback_fg = ndimage.binary_fill_holes(fallback_fg)
        elif fb_ratio > 0.88:
            fallback_fg = saliency >= float(np.percentile(saliency, 30))
            fallback_fg = ndimage.binary_fill_holes(fallback_fg)

        # Keep true uniform border corners clean
        fallback_fg &= ~(outer_ring & (bg_dist < max(14.0, bg_thresh * 0.75)))
        if float(fallback_fg.mean()) >= 0.12:
            fg_mask = fallback_fg

    # Feather alpha channel cleanly (sigma=1.2px) and zero background corners
    alpha = ndimage.gaussian_filter(fg_mask.astype(np.float32) * 255.0, sigma=1.2)
    alpha = np.where(alpha < 12.0, 0.0, np.clip(alpha, 0.0, 255.0))
    alpha[outer_ring & (~fg_mask)] = 0.0

    rgba_arr = np.zeros((h, w, 4), dtype=np.uint8)
    rgba_arr[..., :3] = np.clip(arr, 0, 255).astype(np.uint8)
    rgba_arr[..., 3] = np.round(alpha).astype(np.uint8)

    # Trim transparent margins and add clean 4% transparent padding
    ys, xs = np.where(rgba_arr[..., 3] > 20)
    if len(ys) > 0 and len(xs) > 0:
        y0, y1 = int(ys.min()), int(ys.max()) + 1
        x0, x1 = int(xs.min()), int(xs.max()) + 1
        cropped = rgba_arr[y0:y1, x0:x1]
        ch, cw = cropped.shape[:2]
        pad_y = max(2, int(round(ch * 0.04)))
        pad_x = max(2, int(round(cw * 0.04)))
        padded = np.zeros((ch + 2 * pad_y, cw + 2 * pad_x, 4), dtype=np.uint8)
        padded[pad_y : pad_y + ch, pad_x : pad_x + cw] = cropped
        rgba_img = Image.fromarray(padded, mode="RGBA")
    else:
        rgba_img = Image.fromarray(rgba_arr, mode="RGBA")

    buf = io.BytesIO()
    rgba_img.save(buf, format="PNG", optimize=True)
    return rgba_img, buf.getvalue()


def _encode_compact_png_base64(rgba_img: Image.Image) -> str:
    """Encode a compact RGBA PNG base64 string (bounded max dimension for payload efficiency)."""
    out_img = rgba_img
    if max(out_img.width, out_img.height) > MAX_BASE64_DIM:
        scale = MAX_BASE64_DIM / max(out_img.width, out_img.height)
        out_img = out_img.resize(
            (max(16, int(round(out_img.width * scale))), max(16, int(round(out_img.height * scale)))),
            Image.Resampling.LANCZOS,
        )
    buf = io.BytesIO()
    out_img.save(buf, format="PNG", optimize=True)
    return base64.b64encode(buf.getvalue()).decode("ascii")


def _extract_foreground_stats(rgb_img: Image.Image) -> dict[str, Any]:
    """Extract clean studio/crop foreground geometry & border clutter stats preserving aspect ratio."""
    src = rgb_img.convert("RGB")
    scale = 96.0 / max(src.width, src.height, 1)
    nw = max(24, int(round(src.width * scale)))
    nh = max(24, int(round(src.height * scale)))
    small = src.resize((nw, nh), Image.Resampling.BILINEAR)
    arr = np.asarray(small, dtype=np.float32)
    h, w, _ = arr.shape
    centers, border_mask = _estimate_border_bg_colors(arr, border_frac=0.08)
    bg_dist, edges = _compute_bg_distance_and_edges(arr, centers)

    border_d = bg_dist[border_mask]
    border_e = edges[border_mask]
    clean_border_fraction = float(np.mean(border_d < 24.0))
    border_edge_mean = float(np.mean(border_e)) / 255.0

    corners = [bg_dist[1, 1], bg_dist[1, w - 2], bg_dist[h - 2, 1], bg_dist[h - 2, w - 2]]
    clean_corners = sum(1 for c in corners if c < 26.0)

    fg_thresh = max(24.0, float(np.percentile(border_d, 85)) * 1.4 + 12.0)
    fg = (bg_dist > fg_thresh) | (edges > max(22.0, float(np.percentile(border_e, 90)) * 1.5 + 14.0))
    fg = ndimage.binary_closing(fg, iterations=1)
    fg = ndimage.binary_fill_holes(fg)
    fg = ndimage.binary_opening(fg, iterations=1)

    labeled, num_comp = ndimage.label(fg)
    if num_comp == 0:
        return {
            "has_fg": False,
            "border_fg_contrast": 0.0,
            "fg_coverage": 0.0,
            "clean_border_fraction": clean_border_fraction,
            "border_edge_mean": border_edge_mean,
            "clean_corners": clean_corners,
        }

    counts = np.bincount(labeled.ravel())
    counts[0] = 0
    main_label = int(np.argmax(counts))
    main_mask = labeled == main_label
    main_area_frac = float(counts[main_label]) / max(int(fg.sum()), 1)

    ys, xs = np.where(main_mask)
    y0, y1 = int(ys.min()), int(ys.max()) + 1
    x0, x1 = int(xs.min()), int(xs.max()) + 1
    bw = x1 - x0
    bh = y1 - y0
    box_mask = main_mask[y0:y1, x0:x1]

    sym_x = 1.0 - float(np.mean(np.abs(box_mask.astype(np.float32) - np.fliplr(box_mask).astype(np.float32))))
    sym_y = 1.0 - float(np.mean(np.abs(box_mask.astype(np.float32) - np.flipud(box_mask).astype(np.float32))))
    fill_ratio = float(box_mask.mean())
    fg_coverage = float(fg.mean())
    fg_border_fraction = float(fg[border_mask].mean())
    border_fg_contrast = float(np.median(bg_dist[main_mask]))

    return {
        "has_fg": True,
        "border_fg_contrast": border_fg_contrast,
        "fg_coverage": fg_coverage,
        "clean_border_fraction": clean_border_fraction,
        "border_edge_mean": border_edge_mean,
        "clean_corners": clean_corners,
        "fg_border_fraction": fg_border_fraction,
        "main_area_frac": main_area_frac,
        "aspect": bw / max(bh, 1),
        "bw_frac": bw / w,
        "bh_frac": bh / h,
        "fill_ratio": fill_ratio,
        "sym_x": sym_x,
        "sym_y": sym_y,
        "box_mask": box_mask,
        "arr": arr,
        "main_mask": main_mask,
        "bbox_px": (x0, y0, x1, y1),
    }


def classify_accessory_crop(rgb_img: Image.Image) -> AccessoryDetectionResult:
    """
    Original studio/crop accessory detector for watches, sunglasses, handbags, and belts.
    Enforces clean studio/isolated-crop border & structural symmetry checks so cluttered
    natural-scene negatives (clock, cup, table, lamp, telephone) are strictly rejected.
    """
    is_bad, bad_reason = _is_blank_or_noise_frame(rgb_img)
    if is_bad:
        return AccessoryDetectionResult(False, "none", 0.0, bad_reason)

    stats = _extract_foreground_stats(rgb_img)
    if not stats.get("has_fg"):
        return AccessoryDetectionResult(False, "none", 0.0, "No foreground accessory contour detected.")

    contrast = stats["border_fg_contrast"]
    coverage = stats["fg_coverage"]
    clean_border = stats["clean_border_fraction"]
    border_edge = stats["border_edge_mean"]
    fg_border = stats["fg_border_fraction"]
    clean_corners = stats["clean_corners"]
    main_area_frac = stats["main_area_frac"]

    # Studio/isolated-crop cleanliness gates (reject natural-scene CIFAR clutter)
    if contrast < 24.0:
        return AccessoryDetectionResult(False, "none", 0.0, "Insufficient foreground-to-background contrast.")
    if not (0.06 <= coverage <= 0.78):
        return AccessoryDetectionResult(False, "none", 0.0, "Foreground coverage outside accessory bounds.")
    if clean_border < 0.72 or border_edge > 0.036 or clean_corners < 3:
        return AccessoryDetectionResult(False, "none", 0.0, "Background border is cluttered or non-studio.")
    if fg_border > 0.25 or main_area_frac < 0.62:
        return AccessoryDetectionResult(False, "none", 0.0, "Foreground is not cleanly self-contained.")

    aspect = stats["aspect"]
    bw_frac = stats["bw_frac"]
    bh_frac = stats["bh_frac"]
    fill_ratio = stats["fill_ratio"]
    sym_x = stats["sym_x"]
    sym_y = stats["sym_y"]
    box_mask: np.ndarray = stats["box_mask"]
    bh, bw = box_mask.shape

    # 1. Watch: elongated vertical strap + wider central dial + bilateral symmetry
    if 0.20 <= aspect <= 0.78 and bh_frac >= 0.42 and sym_x >= 0.72 and 0.30 <= fill_ratio <= 0.86:
        row_widths = box_mask.sum(axis=1).astype(np.float32)
        q1 = max(1, bh // 4)
        q3 = min(bh - 1, (3 * bh) // 4)
        top_w = float(np.median(row_widths[:q1])) if q1 > 0 else 0.0
        mid_w = float(np.max(row_widths[q1:q3])) if q3 > q1 else 0.0
        bot_w = float(np.median(row_widths[q3:])) if bh > q3 else 0.0
        if mid_w > 0 and top_w <= 0.72 * mid_w and bot_w <= 0.72 * mid_w and sym_y >= 0.62:
            conf = min(0.92, 0.68 + 0.22 * sym_x)
            return AccessoryDetectionResult(True, "watch", round(conf, 3), "Detected strap-and-dial watch silhouette.")

    # 2. Sunglasses / Eyewear: wide horizontal frame with twin-lens bridge dip (front or 3/4 view)
    if 1.65 <= aspect <= 4.0 and bw_frac >= 0.40 and 0.25 <= fill_ratio <= 0.84:
        col_heights = box_mask.sum(axis=0).astype(np.float32)
        c_left = float(np.mean(col_heights[int(0.15 * bw) : int(0.42 * bw)])) if bw >= 8 else 0.0
        c_mid = float(np.min(col_heights[int(0.42 * bw) : int(0.58 * bw)])) if bw >= 8 else 0.0
        c_right = float(np.mean(col_heights[int(0.58 * bw) : int(0.85 * bw)])) if bw >= 8 else 0.0
        has_center_dip = c_mid < 0.90 * max(c_left, c_right)

        # Also support 3/4-angle eyewear where bridge valley sits in [0.35..0.75] between two lens peaks
        has_twin_peak_dip = False
        if bw >= 16:
            peak1_idx = int(0.25 * bw) + int(np.argmax(col_heights[int(0.25 * bw) : int(0.65 * bw)]))
            peak2_idx = int(0.60 * bw) + int(np.argmax(col_heights[int(0.60 * bw) : int(0.92 * bw)]))
            if peak2_idx - peak1_idx >= max(3, int(0.12 * bw)):
                valley = float(np.min(col_heights[peak1_idx : peak2_idx + 1]))
                p1_h = float(col_heights[peak1_idx])
                p2_h = float(col_heights[peak2_idx])
                if valley <= 0.72 * min(p1_h, p2_h):
                    has_twin_peak_dip = True

        is_ultra_clean_studio = clean_border >= 0.92 and border_edge <= 0.015 and clean_corners == 4 and fg_border <= 0.06
        if (sym_x >= 0.72 and (has_center_dip or (aspect >= 2.0 and sym_x >= 0.78))) or (
            is_ultra_clean_studio and sym_x >= 0.58 and (has_center_dip or has_twin_peak_dip)
        ):
            conf = min(0.90, 0.68 + 0.20 * sym_x)
            return AccessoryDetectionResult(True, "sunglasses", round(conf, 3), "Detected eyewear frame silhouette.")

    # 3. Handbag / Tote: symmetric body with upper arch handle cutout
    if 0.62 <= aspect <= 1.55 and sym_x >= 0.74 and bh_frac >= 0.35 and 0.42 <= fill_ratio <= 0.88:
        top_band = box_mask[: max(2, int(0.32 * bh)), int(0.28 * bw) : max(int(0.72 * bw), int(0.28 * bw) + 1)]
        low_band = box_mask[int(0.42 * bh) :, int(0.12 * bw) : max(int(0.88 * bw), int(0.12 * bw) + 1)]
        top_center_empty = 1.0 - float(top_band.mean()) if top_band.size > 0 else 0.0
        low_solid = float(low_band.mean()) if low_band.size > 0 else 0.0
        if top_center_empty >= 0.28 and low_solid >= 0.75:
            conf = min(0.88, 0.64 + 0.22 * sym_x)
            return AccessoryDetectionResult(True, "handbag", round(conf, 3), "Detected handbag handle-and-body silhouette.")

    # 4. Belt: very wide horizontal strap or coiled symmetric ring with high-contrast buckle
    if aspect >= 2.3 and bw_frac >= 0.48 and sym_x >= 0.68 and fill_ratio >= 0.50:
        return AccessoryDetectionResult(True, "belt", 0.76, "Detected horizontal belt strap silhouette.")

    return AccessoryDetectionResult(False, "none", 0.0, "Object does not match known accessory silhouette.")


def _infer_formality_and_vibes(
    category: Category,
    colour: ColourFamily,
    pattern: Pattern,
    subtype: str = "",
) -> tuple[Formality, list[Vibe]]:
    neutral_cols = {ColourFamily.WHITE, ColourFamily.BLACK, ColourFamily.BEIGE, ColourFamily.GREY, ColourFamily.NAVY}

    if category == Category.OUTERWEAR and colour in neutral_cols and pattern in {Pattern.SOLID, Pattern.CHECKED}:
        formality = Formality.SMART_CASUAL
    elif category == Category.DRESSES and pattern in {Pattern.SOLID, Pattern.FLORAL}:
        formality = Formality.SMART_CASUAL
    elif category == Category.BOTTOMS and pattern == Pattern.DENIM:
        formality = Formality.CASUAL
    elif category == Category.BOTTOMS and colour in neutral_cols and pattern == Pattern.SOLID:
        formality = Formality.SMART_CASUAL
    elif category == Category.SHOES and colour in {ColourFamily.BLACK, ColourFamily.BROWN} and pattern == Pattern.SOLID:
        formality = Formality.SMART_CASUAL
    elif category == Category.ACCESSORIES:
        formality = Formality.SMART_CASUAL if subtype in {"watch", "handbag"} else Formality.CASUAL
    elif category == Category.TOPS and colour in {ColourFamily.WHITE, ColourFamily.NAVY, ColourFamily.BLACK} and pattern == Pattern.SOLID:
        formality = Formality.SMART_CASUAL
    else:
        formality = Formality.CASUAL

    vibes: list[Vibe] = []
    if colour in neutral_cols and pattern == Pattern.SOLID:
        vibes.append(Vibe.MINIMALIST)
    if formality in {Formality.SMART_CASUAL, Formality.FORMAL}:
        vibes.append(Vibe.SMART)
    if pattern in {Pattern.DENIM, Pattern.GRAPHIC}:
        vibes.append(Vibe.STREETWEAR)
    if colour in {ColourFamily.BEIGE, ColourFamily.BROWN} or (category == Category.OUTERWEAR and pattern != Pattern.DENIM):
        if Vibe.COZY not in vibes:
            vibes.append(Vibe.COZY)
    if not vibes:
        vibes.append(Vibe.MINIMALIST)
    return formality, vibes[:2]


def _default_suggested_name(
    category: Category,
    colour: ColourFamily,
    pattern: Pattern,
    formality: Formality,
    subtype: str = "",
) -> str:
    col_str = colour.value.title() if colour != ColourFamily.UNKNOWN else ""
    if category == Category.ACCESSORIES:
        noun = ACCESSORY_SUBTYPE_NAMES.get(subtype, "Accessory")
    elif category == Category.TOPS:
        noun = "Shirt" if pattern in {Pattern.SOLID, Pattern.STRIPED, Pattern.CHECKED} else "Top"
    elif category == Category.OUTERWEAR:
        noun = "Blazer" if formality in {Formality.SMART_CASUAL, Formality.FORMAL} else "Jacket"
    elif category == Category.BOTTOMS:
        noun = "Jeans" if pattern == Pattern.DENIM else "Trousers"
    elif category == Category.DRESSES:
        noun = "Dress"
    elif category == Category.SHOES:
        noun = "Dress Shoes" if formality in {Formality.SMART_CASUAL, Formality.FORMAL} else "Sneakers"
    else:
        noun = "Garment"

    pat_str = ""
    if pattern not in {Pattern.SOLID, Pattern.UNKNOWN, Pattern.DENIM}:
        pat_str = f"{pattern.value.title()} "
    parts = [p for p in (col_str, pat_str.strip(), noun) if p]
    return " ".join(parts)


def _compute_iou(a: NormalizedBBox, b: NormalizedBBox) -> float:
    ix1 = max(a.x1, b.x1)
    iy1 = max(a.y1, b.y1)
    ix2 = min(a.x2, b.x2)
    iy2 = min(a.y2, b.y2)
    iw = max(0.0, ix2 - ix1)
    ih = max(0.0, iy2 - iy1)
    inter = iw * ih
    if inter <= 0.0:
        return 0.0
    area_a = max(0.0, (a.x2 - a.x1) * (a.y2 - a.y1))
    area_b = max(0.0, (b.x2 - b.x1) * (b.y2 - b.y1))
    union = area_a + area_b - inter
    return inter / max(union, 1e-9)


def _nms_same_category(items: list[dict[str, Any]], iou_thresh: float = 0.55) -> list[dict[str, Any]]:
    ordered = sorted(items, key=lambda x: x["confidence"], reverse=True)
    kept: list[dict[str, Any]] = []
    for cand in ordered:
        duplicate = False
        for prev in kept:
            if prev["category"] == cand["category"] and _compute_iou(prev["bbox"], cand["bbox"]) > iou_thresh:
                duplicate = True
                break
        if not duplicate:
            kept.append(cand)
    return kept


def _pad_and_clamp_bbox(x1: float, y1: float, x2: float, y2: float, pad_frac: float = 0.04) -> NormalizedBBox:
    bw = x2 - x1
    bh = y2 - y1
    px = bw * pad_frac
    py = bh * pad_frac
    return NormalizedBBox(
        x1=round(max(0.0, x1 - px), 4),
        y1=round(max(0.0, y1 - py), 4),
        x2=round(min(1.0, x2 + px), 4),
        y2=round(min(1.0, y2 + py), 4),
    )


def _crop_from_normalized_bbox(rgb_img: Image.Image, bbox: NormalizedBBox) -> Image.Image:
    w, h = rgb_img.width, rgb_img.height
    x1 = max(0, min(w - 1, int(round(bbox.x1 * w))))
    y1 = max(0, min(h - 1, int(round(bbox.y1 * h))))
    x2 = max(x1 + 2, min(w, int(round(bbox.x2 * w))))
    y2 = max(y1 + 2, min(h, int(round(bbox.y2 * h))))
    return rgb_img.crop((x1, y1, x2, y2))


def _has_foreground_saliency(crop_img: Image.Image) -> bool:
    """Verify a proposed crop contains a genuine non-flat foreground object."""
    is_bad, _ = _is_blank_or_noise_frame(crop_img)
    if is_bad:
        return False
    arr = np.asarray(crop_img.convert("RGB").resize((64, 64), Image.Resampling.BILINEAR), dtype=np.float32)
    centers, border_mask = _estimate_border_bg_colors(arr, border_frac=0.08)
    bg_dist, edges = _compute_bg_distance_and_edges(arr, centers)
    fg = (bg_dist > 20.0) | (edges > 18.0)
    fg_cov = float(fg.mean())
    return 0.05 <= fg_cov <= 0.96 and float(np.percentile(bg_dist, 90)) >= 20.0


def _validate_gemini_bbox(raw_box: Any) -> NormalizedBBox | None:
    if not isinstance(raw_box, (list, tuple)) or len(raw_box) != 4:
        return None
    vals: list[float] = []
    for v in raw_box:
        if isinstance(v, bool) or not isinstance(v, (int, float)):
            try:
                if isinstance(v, str):
                    vals.append(float(v))
                else:
                    return None
            except (TypeError, ValueError):
                return None
        else:
            vals.append(float(v))

    if any(not np.isfinite(v) for v in vals):
        return None

    # Support either 0..1 or 0..1000 normalized [ymin, xmin, ymax, xmax]
    max_val = max(abs(v) for v in vals)
    scale = 1.0 if max_val <= 1.05 else 1000.0
    ymin, xmin, ymax, xmax = [v / scale for v in vals]

    y1, y2 = min(ymin, ymax), max(ymin, ymax)
    x1, x2 = min(xmin, xmax), max(xmin, xmax)
    x1 = max(0.0, min(1.0, x1))
    x2 = max(0.0, min(1.0, x2))
    y1 = max(0.0, min(1.0, y1))
    y2 = max(0.0, min(1.0, y2))

    if (x2 - x1) < 0.03 or (y2 - y1) < 0.03:
        return None
    return _pad_and_clamp_bbox(x1, y1, x2, y2, pad_frac=0.04)


def _enum_or(enum_cls: Any, val: Any, default: Any) -> Any:
    try:
        return enum_cls(str(val).strip().upper())
    except Exception:
        return default


def _propose_items_with_gemini(
    raw_bytes: bytes,
    mime_type: str,
    api_key: str,
    model: str,
    interactions_url: str,
) -> list[dict[str, Any]]:
    b64 = base64.b64encode(raw_bytes).decode("ascii")
    prompt = (
        "Detect every distinct wearable clothing item, footwear, or fashion accessory (watch, bag, sunglasses, belt) "
        "in this photo. If the image is blank, flat wall, random noise, food, furniture, or non-wearable objects, "
        "return {\"items\": []}.\n"
        "IMPORTANT: Set each bbox [ymin, xmin, ymax, xmax] (0..1000) TIGHTLY around ONLY the garment or accessory itself. "
        "Never include surrounding laptops, keyboards, monitor bezels, tables, walls, floors, or hangers inside the bbox.\n"
        "Return strict JSON only:\n"
        "{\"items\": [{\"label\": str, "
        "\"category\": \"TOPS|OUTERWEAR|BOTTOMS|DRESSES|SHOES|ACCESSORIES\", "
        "\"bbox\": [int, int, int, int], "
        "\"colour\": \"WHITE|BLACK|BEIGE|GREY|NAVY|GREEN|BLUE|BROWN|RED|PINK|YELLOW|MULTI|UNKNOWN\", "
        "\"pattern\": \"SOLID|STRIPED|CHECKED|FLORAL|GRAPHIC|DENIM|UNKNOWN\", "
        "\"formality\": \"CASUAL|SMART_CASUAL|FORMAL\", "
        "\"vibes\": [\"MINIMALIST|SMART|STREETWEAR|COZY\"], "
        "\"confidence\": float(0..1)}]}"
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
    if not raw_text:
        return []

    cleaned = re.sub(r"^```(?:json)?\s*", "", raw_text.strip(), flags=re.IGNORECASE)
    cleaned = re.sub(r"\s*```$", "", cleaned).strip()
    parsed = json.loads(cleaned)
    raw_items = parsed if isinstance(parsed, list) else parsed.get("items", [])
    if not isinstance(raw_items, list):
        return []

    proposals: list[dict[str, Any]] = []
    for entry in raw_items:
        if not isinstance(entry, dict):
            continue
        bbox = _validate_gemini_bbox(entry.get("bbox"))
        if bbox is None:
            continue
        cat = _enum_or(Category, entry.get("category"), Category.UNKNOWN)
        if cat == Category.UNKNOWN:
            continue
        vibes_raw = entry.get("vibes") or []
        vibes = [_enum_or(Vibe, v, None) for v in vibes_raw]
        vibes = [v for v in vibes if v is not None]
        proposals.append(
            {
                "label": str(entry.get("label") or "").strip(),
                "category": cat,
                "bbox": bbox,
                "colour": _enum_or(ColourFamily, entry.get("colour"), ColourFamily.UNKNOWN),
                "pattern": _enum_or(Pattern, entry.get("pattern"), Pattern.UNKNOWN),
                "formality": _enum_or(Formality, entry.get("formality"), Formality.CASUAL),
                "vibes": vibes,
                "confidence": max(0.0, min(1.0, float(entry.get("confidence", 0.85)))),
            }
        )
    return _nms_same_category(proposals, iou_thresh=0.55)


def _color_hist_compat(arr: np.ndarray, mask_a: np.ndarray, mask_b: np.ndarray) -> float:
    """Return L1 distance (0..2) between normalized 3D RGB coarse color histograms of two masks."""
    px_a = arr[mask_a]
    px_b = arr[mask_b]
    if len(px_a) == 0 or len(px_b) == 0:
        return 2.0
    bins_a = np.floor(np.clip(px_a, 0, 255) / 64.0).astype(np.int32)
    bins_b = np.floor(np.clip(px_b, 0, 255) / 64.0).astype(np.int32)
    idx_a = bins_a[:, 0] * 16 + bins_a[:, 1] * 4 + bins_a[:, 2]
    idx_b = bins_b[:, 0] * 16 + bins_b[:, 1] * 4 + bins_b[:, 2]
    ha = np.bincount(idx_a, minlength=64).astype(np.float32)
    hb = np.bincount(idx_b, minlength=64).astype(np.float32)
    ha /= max(ha.sum(), 1.0)
    hb /= max(hb.sum(), 1.0)
    return float(np.sum(np.abs(ha - hb)))


def _merge_paired_shoe_components(
    components: list[dict[str, Any]],
    arr: np.ndarray,
    img_w: int,
    img_h: int,
    classifier: GarmentClassifierService,
    rgb_img: Image.Image,
) -> list[dict[str, Any]]:
    """
    Proximity-based paired-shoe merging:
    If two lower-tier / shoe-like components sit on the same horizontal band
    (|cy1 - cy2| <= 0.12*H and horizontal gap <= 0.18*W) with compatible color histograms,
    merge their bounding boxes into one SHOES pair before cropping.
    """
    if len(components) < 2:
        return components

    for comp in components:
        x1, y1, x2, y2 = comp["bbox_px"]
        crop_bbox = _pad_and_clamp_bbox(x1 / img_w, y1 / img_h, x2 / img_w, y2 / img_h, pad_frac=0.05)
        crop = _crop_from_normalized_bbox(rgb_img, crop_bbox)
        res = classifier.predict_image(crop)
        comp["probe_res"] = res
        comp["is_shoe_cand"] = (
            (res.is_wearable and res.category == Category.SHOES)
            or (comp["cy"] >= 0.55 * img_h and comp["area_frac"] <= 0.18)
        )

    merged_flags = [False] * len(components)
    result: list[dict[str, Any]] = []

    for i in range(len(components)):
        if merged_flags[i]:
            continue
        ci = components[i]
        paired_idx = -1
        if ci["is_shoe_cand"]:
            for j in range(i + 1, len(components)):
                if merged_flags[j]:
                    continue
                cj = components[j]
                if not cj["is_shoe_cand"]:
                    continue
                dy = abs(ci["cy"] - cj["cy"])
                gap_x = max(0.0, max(ci["bbox_px"][0], cj["bbox_px"][0]) - min(ci["bbox_px"][2], cj["bbox_px"][2]))
                if dy <= 0.12 * img_h and gap_x <= 0.18 * img_w:
                    h_dist = _color_hist_compat(arr, ci["mask"], cj["mask"])
                    if h_dist <= 0.75:
                        paired_idx = j
                        break

        if paired_idx >= 0:
            cj = components[paired_idx]
            merged_flags[i] = True
            merged_flags[paired_idx] = True
            x1 = min(ci["bbox_px"][0], cj["bbox_px"][0])
            y1 = min(ci["bbox_px"][1], cj["bbox_px"][1])
            x2 = max(ci["bbox_px"][2], cj["bbox_px"][2])
            y2 = max(ci["bbox_px"][3], cj["bbox_px"][3])
            result.append(
                {
                    "bbox_px": (x1, y1, x2, y2),
                    "mask": ci["mask"] | cj["mask"],
                    "cy": 0.5 * (ci["cy"] + cj["cy"]),
                    "area_frac": ci["area_frac"] + cj["area_frac"],
                    "forced_shoe": True,
                }
            )
        else:
            merged_flags[i] = True
            result.append(ci)

    return result


def _row_profile_discontinuity(arr: np.ndarray, mask: np.ndarray, y0: int, y1: int, x0: int, x1: int) -> np.ndarray:
    """Compute row-wise RGB/luminance profile across foreground pixels in [y0:y1, x0:x1]."""
    bh = max(1, y1 - y0)
    row_means = np.zeros((bh, 3), dtype=np.float32)
    last = np.array([128.0, 128.0, 128.0], dtype=np.float32)
    for idx, r in enumerate(range(y0, y1)):
        m = mask[r, x0:x1]
        if np.any(m):
            last = arr[r, x0:x1][m].mean(axis=0)
        row_means[idx] = last
    return row_means


def _split_full_outfit_silhouette(
    rgb_img: Image.Image,
    arr: np.ndarray,
    fg_mask: np.ndarray,
    bbox_px: tuple[int, int, int, int],
    work_w: int,
    work_h: int,
    classifier: GarmentClassifierService,
) -> list[dict[str, Any]]:
    """
    Case B: Single connected tall full-outfit silhouette seam splitting.
    """
    x0, y0, x1, y1 = bbox_px
    bh = y1 - y0
    full_bbox = _pad_and_clamp_bbox(x0 / work_w, y0 / work_h, x1 / work_w, y1 / work_h, pad_frac=0.04)
    full_crop = _crop_from_normalized_bbox(rgb_img, full_bbox)
    full_res = classifier.predict_image(full_crop)

    row_means = _row_profile_discontinuity(arr, fg_mask, y0, y1, x0, x1)
    # Check upper-vs-lower color discontinuity around waist
    u_a, u_b = int(0.18 * bh), int(0.38 * bh)
    l_a, l_b = int(0.54 * bh), int(0.76 * bh)
    upper_col = row_means[u_a:u_b].mean(axis=0) if u_b > u_a else row_means[0]
    lower_col = row_means[l_a:l_b].mean(axis=0) if l_b > l_a else row_means[-1]
    waist_col_diff = float(np.linalg.norm(upper_col - lower_col))

    # Single-garment silhouette guard: if the full crop is already classified with high
    # category confidence (>= 0.85), preserve it as a single item rather than chopping
    # trousers, jackets, or dresses into artificial halves.
    if full_res.is_wearable and full_res.category_confidence >= 0.85:
        return [
            {
                "bbox": full_bbox,
                "category": full_res.category,
                "colour": full_res.colour,
                "pattern": full_res.pattern,
                "confidence": full_res.confidence,
                "subtype": "",
            }
        ]

    # Locate ankle seam (y ~ 0.78..0.93)
    ank_lo, ank_hi = max(1, int(0.78 * bh)), min(bh - 2, int(0.93 * bh))
    if ank_hi > ank_lo:
        window = max(2, int(0.05 * bh))
        best_ank = int(0.85 * bh)
        best_ank_score = -1.0
        for r in range(ank_lo, ank_hi):
            above = row_means[max(0, r - window) : r].mean(axis=0)
            below = row_means[r : min(bh, r + window)].mean(axis=0)
            sc = float(np.linalg.norm(above - below))
            if sc > best_ank_score:
                best_ank_score = sc
                best_ank = r
    else:
        best_ank = int(0.85 * bh)

    # If clearly a single dress with low waist discontinuity, preserve as DRESSES (+ optional SHOES)
    if full_res.is_wearable and full_res.category == Category.DRESSES and full_res.category_confidence >= 0.72 and waist_col_diff < 28.0:
        dress_y2 = (y0 + best_ank) / work_h
        candidates = [
            {
                "bbox": _pad_and_clamp_bbox(x0 / work_w, y0 / work_h, x1 / work_w, dress_y2, pad_frac=0.04),
                "category": Category.DRESSES,
                "colour": full_res.colour,
                "pattern": full_res.pattern,
                "confidence": full_res.confidence,
                "subtype": "",
            }
        ]
        shoe_bbox = _pad_and_clamp_bbox(x0 / work_w, (y0 + best_ank - 0.03 * bh) / work_h, x1 / work_w, y1 / work_h, pad_frac=0.04)
        shoe_crop = _crop_from_normalized_bbox(rgb_img, shoe_bbox)
        shoe_res = classifier.predict_image(shoe_crop)
        if shoe_res.is_wearable and shoe_res.category == Category.SHOES:
            candidates.append(
                {
                    "bbox": shoe_bbox,
                    "category": Category.SHOES,
                    "colour": shoe_res.colour,
                    "pattern": shoe_res.pattern,
                    "confidence": shoe_res.confidence,
                    "subtype": "",
                }
            )
        return candidates

    # Otherwise find waist seam (y ~ 0.36..0.58)
    w_lo, w_hi = max(2, int(0.36 * bh)), min(bh - 2, int(0.58 * bh))
    best_waist = int(0.46 * bh)
    if w_hi > w_lo:
        window = max(3, int(0.08 * bh))
        best_w_score = -1.0
        for r in range(w_lo, w_hi):
            above = row_means[max(0, r - window) : r].mean(axis=0)
            below = row_means[r : min(bh, r + window)].mean(axis=0)
            sc = float(np.linalg.norm(above - below))
            if sc > best_w_score:
                best_w_score = sc
                best_waist = r

    upper_bbox = _pad_and_clamp_bbox(x0 / work_w, y0 / work_h, x1 / work_w, (y0 + best_waist + 0.03 * bh) / work_h, pad_frac=0.04)
    lower_bbox = _pad_and_clamp_bbox(x0 / work_w, (y0 + best_waist - 0.02 * bh) / work_h, x1 / work_w, (y0 + best_ank + 0.02 * bh) / work_h, pad_frac=0.04)
    shoe_bbox = _pad_and_clamp_bbox(x0 / work_w, (y0 + best_ank - 0.03 * bh) / work_h, x1 / work_w, y1 / work_h, pad_frac=0.04)

    upper_crop = _crop_from_normalized_bbox(rgb_img, upper_bbox)
    lower_crop = _crop_from_normalized_bbox(rgb_img, lower_bbox)
    shoe_crop = _crop_from_normalized_bbox(rgb_img, shoe_bbox)

    upper_res = classifier.predict_image(upper_crop)
    lower_res = classifier.predict_image(lower_crop)
    shoe_res = classifier.predict_image(shoe_crop)

    candidates: list[dict[str, Any]] = []
    if upper_res.is_wearable:
        u_cat = upper_res.category if upper_res.category in {Category.TOPS, Category.OUTERWEAR, Category.DRESSES} else Category.TOPS
        candidates.append(
            {
                "bbox": upper_bbox,
                "category": u_cat,
                "colour": upper_res.colour,
                "pattern": upper_res.pattern,
                "confidence": upper_res.confidence,
                "subtype": "",
            }
        )
    if lower_res.is_wearable or (full_res.is_wearable and lower_res.wearable_prob >= 0.45):
        l_cat = Category.BOTTOMS if lower_res.category in {Category.BOTTOMS, Category.DRESSES, Category.UNKNOWN} else lower_res.category
        candidates.append(
            {
                "bbox": lower_bbox,
                "category": l_cat,
                "colour": lower_res.colour if lower_res.colour != ColourFamily.UNKNOWN else analyze_colour_and_pattern(lower_crop)[0],
                "pattern": lower_res.pattern if lower_res.pattern != Pattern.UNKNOWN else analyze_colour_and_pattern(lower_crop)[2],
                "confidence": round(max(lower_res.wearable_prob, full_res.wearable_prob * 0.85), 4),
                "subtype": "",
            }
        )
    if shoe_res.is_wearable and shoe_res.category == Category.SHOES:
        candidates.append(
            {
                "bbox": shoe_bbox,
                "category": Category.SHOES,
                "colour": shoe_res.colour,
                "pattern": shoe_res.pattern,
                "confidence": shoe_res.confidence,
                "subtype": "",
            }
        )

    candidates = _nms_same_category(candidates, iou_thresh=0.55)
    if len(candidates) >= 2:
        return candidates

    if full_res.is_wearable:
        return [
            {
                "bbox": full_bbox,
                "category": full_res.category,
                "colour": full_res.colour,
                "pattern": full_res.pattern,
                "confidence": full_res.confidence,
                "subtype": "",
            }
        ]
    return []


def _pad_crop_with_bg_margin(crop_img: Image.Image, full_bg_color: np.ndarray, margin_frac: float = 0.18) -> Image.Image:
    """Restore studio margin around a tight component crop from a clean flat-lay."""
    rgb = crop_img.convert("RGB")
    pad_w = max(8, int(round(rgb.width * margin_frac)))
    pad_h = max(8, int(round(rgb.height * margin_frac)))
    bg_tuple = tuple(int(round(float(c))) for c in np.clip(full_bg_color, 0, 255))
    canvas = Image.new("RGB", (rgb.width + 2 * pad_w, rgb.height + 2 * pad_h), bg_tuple)
    canvas.paste(rgb, (pad_w, pad_h))
    return canvas


def _propose_items_local_cv(
    rgb_img: Image.Image,
    classifier: GarmentClassifierService,
) -> list[dict[str, Any]]:
    """
    Path 2: Original Local CV Multi-Item Decomposition (flat-lay components with paired-shoe merging,
    single connected full-outfit silhouette seam splitting, or single-item crop).
    """
    full_res = classifier.predict_image(rgb_img)

    # Work at bounded resolution for deterministic speed
    work = rgb_img.convert("RGB")
    if max(work.width, work.height) > 320:
        scale = 320.0 / max(work.width, work.height)
        work = work.resize(
            (max(32, int(round(work.width * scale))), max(32, int(round(work.height * scale)))),
            Image.Resampling.BILINEAR,
        )

    arr = np.asarray(work, dtype=np.float32)
    wh, ww, _ = arr.shape
    centers, border_mask = _estimate_border_bg_colors(arr, border_frac=0.06)
    bg_dist, edges = _compute_bg_distance_and_edges(arr, centers)

    border_d = bg_dist[border_mask]
    border_e = edges[border_mask]
    fg_dist_thresh = max(20.0, float(np.percentile(border_d, 88)) * 1.45 + 12.0)
    fg_edge_thresh = max(16.0, float(np.percentile(border_e, 90)) * 1.4 + 12.0)

    fg_mask = (bg_dist > fg_dist_thresh) | (edges > fg_edge_thresh)
    fg_mask = ndimage.binary_closing(fg_mask, structure=np.ones((5, 5), dtype=bool))
    fg_mask = ndimage.binary_fill_holes(fg_mask)
    fg_mask = ndimage.binary_opening(fg_mask, iterations=1)

    labeled, num_comp = ndimage.label(fg_mask)
    min_area = max(int(0.012 * ww * wh), min(784, int(0.025 * ww * wh)))
    components: list[dict[str, Any]] = []

    for lbl in range(1, num_comp + 1):
        comp_mask = labeled == lbl
        area = int(comp_mask.sum())
        if area < min_area:
            continue
        ys, xs = np.where(comp_mask)
        x1, y1, x2, y2 = int(xs.min()), int(ys.min()), int(xs.max()) + 1, int(ys.max()) + 1
        if (x2 - x1) < 12 or (y2 - y1) < 12:
            continue
        components.append(
            {
                "bbox_px": (x1, y1, x2, y2),
                "mask": comp_mask,
                "cy": float(ys.mean()),
                "area_frac": area / float(ww * wh),
            }
        )

    # Check if whole image is a single studio accessory (prevents splitting watch dial & strap)
    full_acc_res = classify_accessory_crop(rgb_img)
    full_clean_border = float(np.mean(border_d < 24.0))

    # Case A: Multiple separated flat-lay components
    if len(components) >= 2 and not full_acc_res.is_accessory:
        merged_comps = _merge_paired_shoe_components(components, arr, ww, wh, classifier, rgb_img)
        proposals: list[dict[str, Any]] = []
        for comp in merged_comps:
            x1, y1, x2, y2 = comp["bbox_px"]
            bbox = _pad_and_clamp_bbox(x1 / ww, y1 / wh, x2 / ww, y2 / wh, pad_frac=0.05)
            crop = _crop_from_normalized_bbox(rgb_img, bbox)
            is_bad_crop, _ = _is_blank_or_noise_frame(crop)
            if is_bad_crop:
                continue

            crop_res = comp.get("probe_res") if not comp.get("forced_shoe") else classifier.predict_image(crop)
            if crop_res is None:
                crop_res = classifier.predict_image(crop)
            probe_acc_img = (
                _pad_crop_with_bg_margin(crop, centers[0], margin_frac=0.18)
                if full_clean_border >= 0.55
                else crop
            )
            acc_res = classify_accessory_crop(probe_acc_img)

            if comp.get("forced_shoe"):
                if crop_res.is_wearable:
                    proposals.append(
                        {
                            "bbox": bbox,
                            "category": Category.SHOES if crop_res.category == Category.SHOES else crop_res.category,
                            "colour": crop_res.colour,
                            "pattern": crop_res.pattern,
                            "confidence": crop_res.confidence,
                            "subtype": "",
                        }
                    )
                continue

            # Prefer ACCESSORY when structural detector triggers strongly or local classifier rejects compact item
            if acc_res.is_accessory and (
                not crop_res.is_wearable
                or comp["area_frac"] < 0.14
                or acc_res.confidence > crop_res.wearable_prob + 0.08
            ):
                col, _, pat, _ = analyze_colour_and_pattern(crop)
                proposals.append(
                    {
                        "bbox": bbox,
                        "category": Category.ACCESSORIES,
                        "colour": col,
                        "pattern": pat,
                        "confidence": acc_res.confidence,
                        "subtype": acc_res.subtype,
                    }
                )
            elif crop_res.is_wearable:
                proposals.append(
                    {
                        "bbox": bbox,
                        "category": crop_res.category,
                        "colour": crop_res.colour,
                        "pattern": crop_res.pattern,
                        "confidence": crop_res.confidence,
                        "subtype": "",
                    }
                )

        proposals = _nms_same_category(proposals, iou_thresh=0.55)
        if (
            len(proposals) >= 2
            and full_res.is_wearable
            and full_res.category_confidence >= 0.92
            and full_clean_border >= 0.70
            and len({p["category"] for p in proposals}) == 1
            and proposals[0]["category"] == full_res.category
        ):
            return [
                {
                    "bbox": NormalizedBBox(x1=0.0, y1=0.0, x2=1.0, y2=1.0),
                    "category": full_res.category,
                    "colour": full_res.colour,
                    "pattern": full_res.pattern,
                    "confidence": full_res.confidence,
                    "subtype": "",
                }
            ]
        if proposals:
            return proposals

    # Case B: Single tall connected full-outfit silhouette (skip when whole frame is a studio accessory)
    if len(components) == 1 and not full_acc_res.is_accessory:
        x1, y1, x2, y2 = components[0]["bbox_px"]
        comp_w = x2 - x1
        comp_h = y2 - y1
        if comp_h / max(comp_w, 1) >= 1.35 and (comp_h / wh) >= 0.55:
            split_items = _split_full_outfit_silhouette(
                rgb_img=rgb_img,
                arr=arr,
                fg_mask=components[0]["mask"],
                bbox_px=(x1, y1, x2, y2),
                work_w=ww,
                work_h=wh,
                classifier=classifier,
            )
            if split_items:
                return split_items

    # Case C: Single item (use single foreground bbox if tight and clean, else full frame)
    single_bbox = NormalizedBBox(x1=0.0, y1=0.0, x2=1.0, y2=1.0)
    if len(components) == 1:
        x1, y1, x2, y2 = components[0]["bbox_px"]
        if (x2 - x1) * (y2 - y1) < 0.88 * ww * wh:
            single_bbox = _pad_and_clamp_bbox(x1 / ww, y1 / wh, x2 / ww, y2 / wh, pad_frac=0.05)

    single_crop = _crop_from_normalized_bbox(rgb_img, single_bbox)
    crop_res = classifier.predict_image(single_crop) if single_bbox != NormalizedBBox(x1=0.0, y1=0.0, x2=1.0, y2=1.0) else full_res
    acc_res = classify_accessory_crop(rgb_img)

    # Safe rescue for studio accessories when 5-class clothing classifier returns non-wearable,
    # has low/moderate category confidence (< 0.82), or misclassifies clean studio eyewear.
    if acc_res.is_accessory and (
        not full_res.is_wearable
        or full_res.category_confidence < 0.82
        or acc_res.subtype == "sunglasses"
    ):
        col, _, pat, _ = analyze_colour_and_pattern(single_crop)
        return [
            {
                "bbox": single_bbox,
                "category": Category.ACCESSORIES,
                "colour": col,
                "pattern": pat,
                "confidence": acc_res.confidence,
                "subtype": acc_res.subtype,
            }
        ]

    if crop_res.is_wearable:
        return [
            {
                "bbox": single_bbox,
                "category": crop_res.category,
                "colour": crop_res.colour,
                "pattern": crop_res.pattern,
                "confidence": crop_res.confidence,
                "subtype": "",
            }
        ]

    if full_res.is_wearable:
        return [
            {
                "bbox": NormalizedBBox(x1=0.0, y1=0.0, x2=1.0, y2=1.0),
                "category": full_res.category,
                "colour": full_res.colour,
                "pattern": full_res.pattern,
                "confidence": full_res.confidence,
                "subtype": "",
            }
        ]

    return []


def isolate_and_classify(
    rgb_img: Image.Image,
    classifier: GarmentClassifierService,
    raw_bytes: bytes | None = None,
    mime_type: str = "image/jpeg",
    gemini_api_key: str | None = None,
    gemini_model: str = "gemini-2.5-flash",
    gemini_interactions_url: str = "https://generativelanguage.googleapis.com/v1beta/interactions",
) -> IsolationPipelineResult:
    """
    Detect, isolate, remove background into RGBA PNGs, and classify 1 or more garments/accessories.
    Never allows blank/noise/non-clothing images to pass.
    """
    is_bad, bad_reason = _is_blank_or_noise_frame(rgb_img)
    if is_bad:
        return IsolationPipelineResult(
            is_wearable=False,
            is_multi_item=False,
            reason=bad_reason,
            items=[],
        )

    full_res = classifier.predict_image(rgb_img)
    proposals: list[dict[str, Any]] = []

    if gemini_api_key and raw_bytes:
        try:
            gem_props = _propose_items_with_gemini(
                raw_bytes=raw_bytes,
                mime_type=mime_type,
                api_key=gemini_api_key,
                model=gemini_model,
                interactions_url=gemini_interactions_url,
            )
            verified: list[dict[str, Any]] = []
            for prop in gem_props:
                crop = _crop_from_normalized_bbox(rgb_img, prop["bbox"])
                if not _has_foreground_saliency(crop):
                    continue
                if prop["category"] == Category.ACCESSORIES:
                    acc_check = classify_accessory_crop(crop)
                    if acc_check.is_accessory or full_res.is_wearable:
                        verified.append(
                            {
                                **prop,
                                "subtype": acc_check.subtype if acc_check.is_accessory else "accessory",
                            }
                        )
                else:
                    crop_res = classifier.predict_image(crop)
                    # Trust high-confidence Gemini Vision detections on real-world floor/rack
                    # backgrounds even if the studio-trained local crop classifier is uncertain.
                    if prop["confidence"] >= 0.55 or crop_res.is_wearable or (full_res.is_wearable and crop_res.wearable_prob >= 0.35):
                        verified.append(
                            {
                                **prop,
                                "colour": prop["colour"] if prop["colour"] != ColourFamily.UNKNOWN else crop_res.colour,
                                "pattern": prop["pattern"] if prop["pattern"] != Pattern.UNKNOWN else crop_res.pattern,
                                "confidence": round(max(prop["confidence"], 0.5 * prop["confidence"] + 0.5 * max(crop_res.wearable_prob, 0.5)), 4),
                                "subtype": "",
                            }
                        )
            proposals = _nms_same_category(verified, iou_thresh=0.55)
        except Exception as exc:
            logger.warning("Gemini multi-item proposal failed, falling back to local CV: %s", exc)
            proposals = []

    if not proposals:
        proposals = _propose_items_local_cv(rgb_img, classifier)

    if not proposals:
        return IsolationPipelineResult(
            is_wearable=False,
            is_multi_item=False,
            reason=full_res.reason or "No wearable garment or accessory detected.",
            items=[],
        )

    drafts: list[IsolatedGarmentDraft] = []
    for idx, prop in enumerate(proposals, start=1):
        bbox: NormalizedBBox = prop["bbox"]
        crop = _crop_from_normalized_bbox(rgb_img, bbox)
        rgba_img, png_bytes = remove_background_rgba(crop)
        b64_png = _encode_compact_png_base64(rgba_img)

        cat: Category = prop["category"]
        col: ColourFamily = prop["colour"]
        pat: Pattern = prop["pattern"]
        if col == ColourFamily.UNKNOWN or pat == Pattern.UNKNOWN:
            c2, _, p2, _ = analyze_colour_and_pattern(crop)
            if col == ColourFamily.UNKNOWN:
                col = c2
            if pat == Pattern.UNKNOWN:
                pat = p2

        subtype = prop.get("subtype", "")
        default_formality, default_vibes = _infer_formality_and_vibes(cat, col, pat, subtype=subtype)
        formality = prop.get("formality") or default_formality
        vibes = prop.get("vibes") or default_vibes
        suggested_name = prop.get("label") or _default_suggested_name(cat, col, pat, formality, subtype=subtype)

        drafts.append(
            IsolatedGarmentDraft(
                temp_id=f"iso-{idx}",
                suggested_name=suggested_name[:120],
                category=cat,
                colour=col,
                pattern=pat,
                formality=formality,
                vibes=vibes,
                confidence=round(float(prop.get("confidence", 0.8)), 4),
                bbox=bbox,
                rgba_image=rgba_img,
                png_bytes=png_bytes,
                isolated_png_base64=b64_png,
                has_alpha=True,
            )
        )

    cats_summary = ", ".join(sorted({d.category.value.lower() for d in drafts}))
    return IsolationPipelineResult(
        is_wearable=True,
        is_multi_item=len(drafts) > 1,
        reason=f"Detected {len(drafts)} wearable item(s) across {cats_summary}.",
        items=drafts,
    )
