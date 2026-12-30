from __future__ import annotations

import math
from typing import Tuple

import numpy as np
from PIL import Image

from app.schemas.models import ColourFamily, Pattern

LITE_INPUT_SIZE = 32
FEATURE_DIM = 128


def _rgb_array_to_hsv(rgb: np.ndarray) -> Tuple[np.ndarray, np.ndarray, np.ndarray]:
    """Convert normalized RGB array [H, W, 3] in [0, 1] to (H in [0, 360), S in [0, 1], V in [0, 1])."""
    r = rgb[..., 0]
    g = rgb[..., 1]
    b = rgb[..., 2]

    cmax = np.maximum(np.maximum(r, g), b)
    cmin = np.minimum(np.minimum(r, g), b)
    diff = cmax - cmin

    h = np.zeros_like(cmax, dtype=np.float32)
    nonzero = diff > 1e-8

    mask_r = nonzero & (cmax == r)
    mask_g = nonzero & (cmax == g) & ~mask_r
    mask_b = nonzero & ~mask_r & ~mask_g

    h[mask_r] = 60.0 * (((g[mask_r] - b[mask_r]) / diff[mask_r]) % 6.0)
    h[mask_g] = 60.0 * (((b[mask_g] - r[mask_g]) / diff[mask_g]) + 2.0)
    h[mask_b] = 60.0 * (((r[mask_b] - g[mask_b]) / diff[mask_b]) + 4.0)
    h = np.mod(h, 360.0)
    # Guard floating-point edge where h == 360.0
    h = np.where(h >= 360.0, 0.0, h)

    s = np.where(cmax > 1e-8, diff / np.maximum(cmax, 1e-8), 0.0)
    v = cmax
    return h.astype(np.float32), s.astype(np.float32), v.astype(np.float32)


def extract_lite_features_from_rgb_array(rgb_uint8: np.ndarray) -> np.ndarray:
    """
    Extract the frozen 128-dim feature vector from a 32x32 RGB uint8 array (shape [32, 32, 3]).
    Matches SPEC.md Section 4 Cross-Milestone Interface Freeze byte-for-byte.
    """
    if rgb_uint8.shape != (LITE_INPUT_SIZE, LITE_INPUT_SIZE, 3):
        raise ValueError(f"Expected (32, 32, 3) RGB array, got {rgb_uint8.shape}")

    rgb = rgb_uint8.astype(np.float32) / 255.0
    lum = (0.299 * rgb[..., 0] + 0.587 * rgb[..., 1] + 0.114 * rgb[..., 2]).astype(np.float32)
    h, s, v = _rgb_array_to_hsv(rgb)

    # Finite-difference edge magnitude:
    # E[y,x] = 0.5 * (|L[y,x] - L[y, min(x+1, 31)]| + |L[y,x] - L[min(y+1, 31), x]|)
    dx = np.zeros_like(lum)
    dy = np.zeros_like(lum)
    dx[:, :-1] = np.abs(lum[:, :-1] - lum[:, 1:])
    dy[:-1, :] = np.abs(lum[:-1, :] - lum[1:, :])
    edge = (0.5 * (dx + dy)).astype(np.float32)

    feat = np.zeros((FEATURE_DIM,), dtype=np.float32)

    # 1. [0..47]: 4x4 grid (8x8 cells, row-major gy*4 + gx) mean (R, G, B)
    # 2. [48..63]: 4x4 grid mean E
    # 3. [64..95]: 4x4 grid mean (S, V)
    for gy in range(4):
        y0, y1 = gy * 8, (gy + 1) * 8
        for gx in range(4):
            x0, x1 = gx * 8, (gx + 1) * 8
            cell_idx = gy * 4 + gx
            cell_rgb = rgb[y0:y1, x0:x1, :].mean(axis=(0, 1))
            feat[cell_idx * 3 : cell_idx * 3 + 3] = cell_rgb
            feat[48 + cell_idx] = float(edge[y0:y1, x0:x1].mean())
            feat[64 + cell_idx * 2] = float(s[y0:y1, x0:x1].mean())
            feat[64 + cell_idx * 2 + 1] = float(v[y0:y1, x0:x1].mean())

    n_px = float(LITE_INPUT_SIZE * LITE_INPUT_SIZE)  # 1024.0

    # 4. [96..107]: Global 12-bin H histogram (min(11, floor(H / 30))) / 1024.0
    h_bins = np.clip(np.floor(h / 30.0).astype(np.int32), 0, 11).ravel()
    feat[96:108] = np.bincount(h_bins, minlength=12).astype(np.float32) / n_px

    # 5. [108..111]: Global 4-bin S histogram (min(3, floor(S * 4))) / 1024.0
    s_bins = np.clip(np.floor(s * 4.0).astype(np.int32), 0, 3).ravel()
    feat[108:112] = np.bincount(s_bins, minlength=4).astype(np.float32) / n_px

    # 6. [112..115]: Global 4-bin V histogram (min(3, floor(V * 4))) / 1024.0
    v_bins = np.clip(np.floor(v * 4.0).astype(np.int32), 0, 3).ravel()
    feat[112:116] = np.bincount(v_bins, minlength=4).astype(np.float32) / n_px

    # 7. [116..119]: Global 4-bin E histogram (E < 0.05, < 0.15, < 0.30, >= 0.30) / 1024.0
    e_flat = edge.ravel()
    feat[116] = float(np.sum(e_flat < 0.05)) / n_px
    feat[117] = float(np.sum((e_flat >= 0.05) & (e_flat < 0.15))) / n_px
    feat[118] = float(np.sum((e_flat >= 0.15) & (e_flat < 0.30))) / n_px
    feat[119] = float(np.sum(e_flat >= 0.30)) / n_px

    # 8. [120..127]: Center 16x16 (x,y in 8..23, 256 px) vs Border (outer 768 px) means:
    # center_R, center_G, center_B, border_R, border_G, border_B, center_E, border_E
    center_mask = np.zeros((LITE_INPUT_SIZE, LITE_INPUT_SIZE), dtype=bool)
    center_mask[8:24, 8:24] = True
    border_mask = ~center_mask

    center_rgb = rgb[center_mask].mean(axis=0)
    border_rgb = rgb[border_mask].mean(axis=0)
    feat[120:123] = center_rgb
    feat[123:126] = border_rgb
    feat[126] = float(edge[center_mask].mean())
    feat[127] = float(edge[border_mask].mean())

    return feat


def extract_lite_features(img: Image.Image) -> np.ndarray:
    """Resize any PIL image to 32x32 RGB and extract the frozen 128-dim feature vector."""
    rgb_img = img.convert("RGB").resize((LITE_INPUT_SIZE, LITE_INPUT_SIZE), Image.Resampling.BILINEAR)
    arr = np.asarray(rgb_img, dtype=np.uint8)
    return extract_lite_features_from_rgb_array(arr)


def _rgb_to_hsv_scalar(r: int, g: int, b: int) -> Tuple[float, float, float]:
    rf, gf, bf = r / 255.0, g / 255.0, b / 255.0
    cmax = max(rf, gf, bf)
    cmin = min(rf, gf, bf)
    diff = cmax - cmin
    if diff == 0.0:
        h = 0.0
    elif cmax == rf:
        h = 60.0 * (((gf - bf) / diff) % 6.0)
    elif cmax == gf:
        h = 60.0 * (((bf - rf) / diff) + 2.0)
    else:
        h = 60.0 * (((rf - gf) / diff) + 4.0)
    if h < 0.0:
        h += 360.0
    s = 0.0 if cmax == 0.0 else diff / cmax
    return h, s, cmax


def _bucket_colour(r: int, g: int, b: int) -> Tuple[ColourFamily, float]:
    h, s, v = _rgb_to_hsv_scalar(r, g, b)
    conf = max(0.0, min(0.95, 0.55 + 0.45 * s))

    if v < 0.18:
        family = ColourFamily.BLACK
    elif s < 0.12 and v > 0.85:
        family = ColourFamily.WHITE
    elif s < 0.18 and v > 0.60:
        family = ColourFamily.GREY
    elif s < 0.35 and 30.0 <= h <= 60.0 and v > 0.60:
        family = ColourFamily.BEIGE
    elif 200.0 <= h <= 250.0 and v < 0.45:
        family = ColourFamily.NAVY
    elif 70.0 <= h <= 160.0:
        family = ColourFamily.GREEN
    elif 160.0 < h <= 200.0:
        family = ColourFamily.BLUE
    elif 15.0 <= h <= 40.0:
        family = ColourFamily.BROWN
    elif h < 15.0 or h > 340.0:
        family = ColourFamily.RED if s > 0.40 else ColourFamily.BROWN
    elif 300.0 <= h <= 340.0:
        family = ColourFamily.PINK
    elif 40.0 < h < 70.0:
        family = ColourFamily.YELLOW
    elif 200.0 <= h <= 260.0:
        family = ColourFamily.BLUE
    else:
        family = ColourFamily.MULTI

    chromatic = family in {
        ColourFamily.GREEN,
        ColourFamily.BLUE,
        ColourFamily.RED,
        ColourFamily.PINK,
        ColourFamily.YELLOW,
        ColourFamily.MULTI,
    }
    if abs(r - g) < 18 and abs(g - b) < 18 and chromatic:
        return ColourFamily.GREY, conf
    return family, conf


def analyze_colour_and_pattern(img: Image.Image) -> Tuple[ColourFamily, float, Pattern, float]:
    """
    HSV center-foreground colour extraction and edge/hue pattern detection.
    """
    rgb_img = img.convert("RGB")

    # Center-foreground colour (ignoring outer studio/room background)
    small = np.asarray(rgb_img.resize((48, 48), Image.Resampling.BILINEAR), dtype=np.float32)
    center = small[12:36, 12:36, :]  # central 24x24 foreground patch
    border = np.concatenate(
        [small[:6, :, :].reshape(-1, 3), small[-6:, :, :].reshape(-1, 3)],
        axis=0,
    )
    bg_mean = border.mean(axis=0)
    dist = np.linalg.norm(center.reshape(-1, 3) - bg_mean[None, :], axis=1)
    # Prefer pixels distinct from border background when contrast exists
    fg_pixels = center.reshape(-1, 3)
    if float(dist.max()) > 25.0:
        fg_mask = dist > max(18.0, float(np.percentile(dist, 35)))
        if np.any(fg_mask):
            fg_pixels = fg_pixels[fg_mask]

    mean_rgb = fg_pixels.mean(axis=0)
    colour, colour_conf = _bucket_colour(
        int(round(float(mean_rgb[0]))),
        int(round(float(mean_rgb[1]))),
        int(round(float(mean_rgb[2]))),
    )

    # Multi-hue check on foreground
    fg_norm = fg_pixels / 255.0
    fg_h, fg_s, fg_v = _rgb_array_to_hsv(fg_norm.reshape(-1, 1, 3))
    sat_hues = fg_h.ravel()[fg_s.ravel() > 0.28]
    hue_bins_fg = np.unique(np.clip(np.floor(sat_hues / 30.0).astype(np.int32), 0, 11))
    if len(hue_bins_fg) >= 5 and float(np.mean(fg_s > 0.35)) > 0.45:
        colour = ColourFamily.MULTI
        colour_conf = 0.72

    # Pattern analysis over 48x48 center-weighted grid
    lum = 0.299 * small[..., 0] + 0.587 * small[..., 1] + 0.114 * small[..., 2]
    h_edges = float(np.mean(np.abs(lum[:, :-1] - lum[:, 1:]) > 26.0))
    v_edges = float(np.mean(np.abs(lum[:-1, :] - lum[1:, :]) > 26.0))

    norm_48 = small / 255.0
    h48, s48, v48 = _rgb_array_to_hsv(norm_48)
    center_h = float(np.mean(h48[12:36, 12:36]))
    avg_s = float(np.mean(s48[12:36, 12:36]))
    avg_v = float(np.mean(v48[12:36, 12:36]))
    hue_buckets = np.unique(np.clip(np.floor(h48 / 30.0).astype(np.int32), 0, 11))
    n_hues = len(hue_buckets)

    if h_edges > 0.12 and v_edges < 0.06:
        return colour, colour_conf, Pattern.STRIPED, 0.72
    if v_edges > 0.12 and h_edges < 0.06:
        return colour, colour_conf, Pattern.STRIPED, 0.72

    if 190.0 <= center_h <= 235.0 and 0.15 <= avg_s <= 0.62 and 0.22 <= avg_v <= 0.78 and (h_edges > 0.04 or v_edges > 0.04):
        return colour, colour_conf, Pattern.DENIM, 0.68

    if h_edges < 0.05 and v_edges < 0.05:
        conf = 0.85 if n_hues <= 3 else 0.65
        return colour, colour_conf, Pattern.SOLID, conf

    if h_edges > 0.12 and v_edges > 0.12:
        if n_hues <= 3:
            return colour, colour_conf, Pattern.CHECKED, 0.68
        green_ratio = float(np.mean((h48 >= 70.0) & (h48 <= 160.0) & (s48 > 0.2)))
        if green_ratio > 0.04:
            return colour, colour_conf, Pattern.FLORAL, 0.62
        return colour, colour_conf, Pattern.GRAPHIC, 0.62

    if h_edges > 0.08 or v_edges > 0.08:
        if n_hues >= 6:
            return colour, colour_conf, Pattern.GRAPHIC, 0.58
        return colour, colour_conf, Pattern.SOLID, 0.58

    return colour, colour_conf, Pattern.SOLID, 0.65
