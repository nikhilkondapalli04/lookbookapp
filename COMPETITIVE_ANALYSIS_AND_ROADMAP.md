# Lookbook — Competitive Analysis, Startup UX Rationale & Production Roadmap

**Scope:** Verified codebase audit of `LookbookNative` (`c:\Users\Nikhil\Desktop\open code\LookbookNative`) and `LookbookBackend` (`c:\Users\Nikhil\Desktop\open code\LookbookBackend`) compared against market-leading digital wardrobe and lookbook applications.

---

## Executive Summary

Lookbook already establishes a strong **technical foundation** that several early-stage wardrobe apps lack:
- **Dual-tier garment verification & digitization:** A trained PyTorch `GarmentDualHeadNet` (`MobileNetV3-Small`) on the backend (`app/services/garment_classifier.py`, `POST /media/analyze-garment`, `POST /media/upload`) paired with an on-device distilled 128-feature `LiteWearableMLP` fallback (`ImageTagger.kt` + `garment_classifier_lite.json`) and EXIF-safe bounded image decoding (`ImageDecoder.kt`), blocking random non-clothing objects from entering the wardrobe.
- **Explainable outfit scoring:** Deterministic 100-point breakdown (`Completeness /40`, `Colour /20`, `Formality /25`, `Vibe /15`) with human-readable `"Why this works"` rationale across both Android (`OutfitRecommender.kt`) and FastAPI (`app/services/ai_recommender.py`, with optional OpenAI/Anthropic/Gemini LLM ranking).
- **Zero-friction launch & interactive home studio:** Immediate launch into the **Capsule Studio** (`Routes.WARDROBE` via `resolveStartDestination`), an interactive user-face `VirtualTryOnAvatar`, per-email shelf isolation (`WardrobeStore`), Firebase + Google Credential Manager auth, and an editable `ProfileScreen` with relocated bottom Sign Out.

However, a direct code audit reveals **key feature and production-readiness gaps** relative to Whering, Indyx, Stylebook, Cladwell, and Acloset—most notably: static mocked weather (`"68°F • Slightly Overcast"`), in-memory-only wardrobe persistence on Android, no background removal/cutout segmentation, `CollectionsScreen` functioning as an upload-review form rather than saved lookbooks, missing edit/delete UI for existing backend `PATCH/DELETE /wardrobe/{id}` endpoints, missing worn-history/calendar UI for `GET /outfits/history`, image rendering fallbacks on Discover/OutfitDetail, and release/serverless deployment hardening.

---

## 1. Competitive Matrix & Feature Comparison

| Capability Area | **Lookbook (Current Codebase)** | **Whering** | **Indyx** | **Stylebook** | **Cladwell** | **Acloset** |
|---|---|---|---|---|---|---|
| **Wardrobe Digitization & Background Removal** | Camera (`TakePicturePreview`) & Gallery (`GetContent`) via `ImageDecoder.kt` (EXIF-normalized, `maxDim = 1024`, `ARGB_8888`). Uploads raw full-frame JPEG to ImageKit (`POST /media/upload`). **No background removal / segmentation.** | One-tap automatic background removal + bulk import from web/retailers + canvas collage editor. | Automatic background removal + optional paid "Indyx Archivist" cataloging service. | Manual/auto background removal tool + eraser/touch-up + flat-lay canvas editor. | Catalog-template matching (pick generic stock items) + photo upload without cutout studio. | High-accuracy auto background removal + URL/screenshot importer. |
| **Garment Auto-Tagging & Non-Clothing Rejection** | **Strong:** Backend `GarmentDualHeadNet` (`MobileNetV3-Small`) gates non-clothing (`HTTP 422`) and classifies 5 wearable categories (`TOPS`, `BOTTOMS`, `OUTERWEAR`, `DRESSES`, `SHOES`); optional Gemini enrichment; on-device `LiteWearableMLP` (`classifyWearableLite`) + blank/skin sanity guards (`ImageTagger.kt`). Offline category falls back to aspect/denim heuristics (`suggestCategory`). | Auto-categorization + colour/season tagging; weak non-clothing rejection (accepts most photos). | Manual/semi-auto tagging focused on structured metadata (brand, price, size). | Manual-first tagging with rich custom fields (fabric, price, care, notes). | Minimal photo tagging (relies on capsule taxonomy). | Strong AI auto-tagging (category, colour, material, season, occasion) + bulk upload. |
| **Virtual Try-On & Fit / Avatar Personalization** | **Symbolic 2D Canvas Avatar:** `VirtualTryOnAvatar.kt` displays the user's persisted circular `faceBitmap` (256×256 local JPEG) or `faceColorHex` tone on a height/weight-proportioned silhouette (`heightCm`, `weightKg`), layering colour/pattern blocks (`TOPS`, `BOTTOMS`, `DRESSES`, `OUTERWEAR`, `SHOES`). **No photorealistic garment warping.** | 2D "Dress Me" flat-lay / Clueless-style carousel + cutout collage; no user-face body avatar. | Collage moodboards and stylist lookbooks; no body/face virtual try-on. | Flat-lay collage builder; no avatar or try-on. | Paper-doll / minimalist visual cards; no user-face try-on. | Outfit collage + AI styling; limited avatar personalization. |
| **Outfit Recommendation, Weather & Occasion Planning** | **Explainable Engine:** `OutfitRecommender.kt` & `ai_recommender.py` score outfits `/100` across `Occasion` (`WORK`, `CASUAL`, `WEEKEND`, `FORMAL`, `EVENING`) and `Vibe`, with `"Why this works"` bullets. Backend avoids recently worn items (`worn_logs` top 10). **Weather is hardcoded (`"68°F • Slightly Overcast"` in `DiscoverScreen.kt`).** | Shuffle/Dress Me + weather widget + occasion filtering; less transparent scoring. | Human stylist lookbooks + self-styled outfits; limited automated daily AI ranking. | Manual outfit creation + "Shuffle" generator; no AI explanation or weather-driven scoring. | **Best-in-class daily weather + capsule logic** ("Today's Outfits" tied to local temp/rain). | AI daily outfit recommendations using local weather + occasion + TPO tags. |
| **Outfit Calendar, Worn Logs & Wardrobe Analytics** | Backend has `POST /outfits/log-worn`, `GET /outfits/history`, and `public.worn_logs` (`sql/001_init.sql`). Android `OutfitDetailScreen.kt` only has `"Log as Worn Today"` button. **No Calendar UI, no Worn History viewer, no Cost-Per-Wear (`CPW`), no `brand`/`size`/`price` analytics.** | Full outfit calendar, wear stats, cost-per-wear, colour/brand breakdown, carbon/sustainability insights. | Calendar planner, CPW tracking, utilization rate, "most/least worn" analytics. | **Gold-standard calendar + analytics:** packing/wear calendar, CPW, most/least worn, size/brand stats. | Daily logged outfits + capsule utilization streaks. | Calendar log, style stats, CPW, color distribution, AI closet insights. |
| **Social Sharing, Packing Lists & Cross-Device Sync** | Firebase Auth + Google Credential Manager + FastAPI/Supabase sync (`users`, `wardrobe_items`, `worn_logs`). **No Room offline DB/sync queue, no avatar photo cloud sync, no Saved Collections, no packing lists, no social sharing.** | Shareable lookbooks, friend styling ("style each other's closets"), packing lists, full cloud sync. | Shareable lookbook links, paid stylist feedback, packing lists, full cloud sync. | Packing lists (with checklist), iCloud sync, image export for sharing. | Capsule travel lists + cross-device account sync. | Community OOTD feed, lookbook sharing, travel packing lists, cloud sync. |

### Key Strategic Takeaway
Lookbook's strongest differentiators today are **(1) strict ML-backed non-clothing gating** (preventing junk uploads from corrupting recommendations), **(2) transparent explainable scoring** (`ScoreBreakdown` + `"Why this works"`), and **(3) an instant zero-onboarding Virtual Try-On Studio** with the user's face and body proportions. Closing the table-stakes gaps in **background removal, live weather integration, Room offline persistence, garment edit/delete, true Saved Collections, and worn-history/CPW analytics** will bring Lookbook to feature parity with Whering/Acloset while preserving its higher data-quality bar.

---

## 2. Prioritized Feature-Upgrade Tips (`P0` / `P1` / `P2`)

### P0 — Critical Trust, Correctness & Production Parity

1. **Fix Garment Image Rendering on `DiscoverScreen` & `OutfitDetailScreen`**
   - **Gap:** `DiscoverScreen.kt` (lines 149–156) and `OutfitDetailScreen.kt` (lines 88–95, 132–137) render `painterResource(item.fallbackRes)` unconditionally instead of checking `ImageCache` or `item.imageUri` (unlike `WardrobeScreen.StoreImage`). User-uploaded garments show the default `R.drawable.crisp_linen_shirt` asset instead of their actual photo.
   - **Action:** Extract `StoreImage(item: ClothingItem)` from `WardrobeScreen.kt` into `ui/components/GarmentImage.kt` and reuse it across `WardrobeScreen`, `DiscoverScreen` (multi-piece collage thumbnail or hero image), `OutfitDetailScreen`, and `VirtualTryOnAvatar` slot previews.

2. **Add Local Room/SQLite Persistence + Offline Sync Queue**
   - **Gap:** `WardrobeStore` (`WardrobeData.kt`) stores `userShelves` in memory only, and `ImageCache` holds at most 24 bitmaps in RAM. Offline/local additions vanish when Android kills the process, and `logWorn` (`OutfitDetailScreen.kt:151`) fails silently offline.
   - **Action:** Introduce Room (`wardrobe_items`, `worn_logs`, `pending_sync_ops`) keyed by `owner_email`, persist cropped local garment JPEGs under `context.filesDir/garments/{id}.jpg`, and schedule a `WorkManager` `OneTimeWorkRequest` (`NetworkType.CONNECTED`) to replay queued uploads (`POST /media/upload` -> `POST /wardrobe`), profile updates (`PATCH /users/me`), and worn logs (`POST /outfits/log-worn`).

3. **Wire Existing Backend Garment Edit & Delete UI (`PATCH` / `DELETE /wardrobe/{id}`)**
   - **Gap:** `LookbookBackend/app/api/wardrobe.py` already implements `PATCH /wardrobe/{item_id}` and `DELETE /wardrobe/{item_id}` (including ImageKit CDN cleanup), and `WardrobeScreen.kt` renders an inspect icon (`wardrobe_inspect_${item.id}`), but `MainActivity.kt:128-131` routes `onItemClick` to `Routes.OUTFIT_DETAIL` instead of a garment detail/edit screen, and `LookbookApi` (`BackendClient.kt`) omits `@PATCH` and `@DELETE`.
   - **Action:** Add `Routes.GARMENT_DETAIL_WITH_ARG = "garment_detail/{itemId}"`, create `GarmentDetailScreen.kt` (view photo, edit name/brand/size/category/colour/pattern/formality/vibes, delete with confirmation), and expose `updateWardrobeItem` + `deleteWardrobeItem` in `BackendRepository`.

4. **Separate "Upload Review" from True Saved Collections (`CollectionsScreen.kt`)**
   - **Gap:** The bottom-bar `"Review"` tab points to `CollectionsScreen.kt`, which shows `LegacyReview` (a static sage blazer demo card) whenever `PendingUpload` is empty. Users cannot save outfits from `VirtualTryOnAvatar` or `DiscoverScreen` into lookbooks/capsules.
   - **Action:** Move the upload tag-review UI to a dedicated `Routes.REVIEW_UPLOAD` screen (entered only from `WardrobeScreen` scan/pick), and repurpose `Routes.COLLECTIONS` into **Saved Lookbooks & Capsules** backed by a new `saved_collections` Postgres table + `/collections` FastAPI router, with a `"Save Look"` action on both `VirtualTryOnAvatar` (`WardrobeScreen`) and `OutfitDetailScreen`.

5. **Wire Live Weather Integration into `DiscoverScreen` & Recommendation Scoring**
   - **Gap:** `DiscoverScreen.kt:83-87` displays a static `"68°F • Slightly Overcast"` chip (`onClick = {}`), and neither `OutfitRecommender.recommend` nor `POST /recommendations` considers temperature or rain.
   - **Action:** Fetch current forecast via Open-Meteo (free, no API key) or OpenWeather proxied/cached in a backend `GET /weather` endpoint (with coarse location or user city in `UserProfile`), render live temperature + condition in `DiscoverScreen.kt`, and add a 5th scoring dimension (or dynamic completeness/layering modifier) that boosts `OUTERWEAR` + `BOTTOMS` in cold/rainy weather and penalizes heavy knits/coats above `78°F`.

6. **Enable ProGuard/R8 Rules, Split Debug/Release URLs & Fix Vercel ML Packaging**
   - **Gap:** `app/build.gradle` sets `minifyEnabled = false` and hardcodes `BACKEND_BASE_URL` for both debug/release; `app/proguard-rules.pro` lacks Gson/Retrofit DTO keep rules; `AndroidManifest.xml` has `usesCleartextTraffic="true"`; `LookbookBackend` bundles `torch` + `torchvision` in `requirements.txt` while `vercel.json` targets `@vercel/python` (which has a 250 MB unzipped serverless limit).
   - **Action:** Add `@Keep` / `proguard-rules.pro` keep rules for all `*Dto` classes in `BackendClient.kt` and `ImageTagger.GarmentLiteWeights`, scope cleartext traffic to `src/debug/res/xml/network_security_config.xml`, configure `debug`/`release` `buildConfigField` URLs, and export `GarmentDualHeadNet` to **ONNX** (`onnxruntime`, ~15 MB vs >800 MB PyTorch+CUDA/CPU wheels) or deploy the PyTorch backend to Cloud Run / Fly.io Docker.

---

### P1 — High-Impact Feature Upgrades (Retention & Daily Utility)

7. **Automatic Background Removal / Cutout Segmentation (`Media` + `Wardrobe`)**
   - **Action:** Run on-device **Google ML Kit Subject Segmentation** (or backend ONNX `u2netp` / `rembg` worker before ImageKit upload) during garment capture to produce a clean transparent PNG/WebP cutout. Store both original and cutout URLs so cards look editorial (like Whering/Indyx) and flat-lay collages in `DiscoverScreen` / `CollectionsScreen` can overlap pieces cleanly.

8. **Outfit Calendar, Worn History & Cost-Per-Wear Analytics (`GET /outfits/history`)**
   - **Action:** Wire `GET /outfits/history` in `BackendClient.kt` and build an **Outfit Calendar & Insights** view (accessible from `ProfileScreen` or a Studio sub-tab) showing monthly worn logs, repeat-wear streak avoidance, wardrobe utilization %, colour-palette distribution, and **Cost-Per-Wear (`price / wear_count`)** once `purchase_price` is added to `ClothingModels.kt` & `wardrobe_items`.

9. **Upgrade On-Device `ImageTagger` Category Prediction to TFLite / ONNX**
   - **Gap:** Offline `ImageTagger.analyzeWithAssets` uses `LiteWearableMLP` for binary `isWearable` gating, while `suggestCategory` (`ImageTagger.kt:713-726`) still relies on aspect-ratio/denim heuristics that return `Category.UNKNOWN` for most items.
   - **Action:** Export the 5-class `category_head` (and a lightweight MobileNetV3-Small `int8` TFLite/LiteRT model) from `scripts/train_garment_classifier.py` so offline scans auto-fill `TOPS`, `BOTTOMS`, `OUTERWEAR`, `DRESSES`, and `SHOES` with calibrated confidence—matching backend accuracy without network access.

10. **Richer Garment Metadata & Avatar Rendering Upgrades**
    - **Action:** Surface `brand`, `size`, `season` (`SPRING/SUMMER/FALL/WINTER`), and `purchase_price` inputs in `CollectionsScreen` (review) and `GarmentDetailScreen`. Enhance `VirtualTryOnAvatar.kt` to composite actual segmented garment thumbnails onto body landmarks (neck/shoulders/hips/ankles) with fallback to the existing crisp Canvas vector layers, and add a `"Wear This Outfit Today"` button directly inside `VirtualTryOnAvatar` wired to `logWorn`.

11. **Cloud Sync for User Face Avatar & `PATCH /users/me` Partial Updates**
    - **Action:** Upload the 256×256 face portrait from `ProfileScreen` / `CompleteProfileScreen` to ImageKit (`/lookbook/{uid}/avatar.jpg`), add `avatar_url` to `public.users` (`sql/001_init.sql`) and `UserProfileResponse` (`models.py`), and call `PATCH /users/me` for incremental profile edits.

---

### P2 — Growth, Ecosystem & Long-Term Moat

12. **Photorealistic Generative Virtual Try-On (Async Cloud VTON)**
    - **Action:** Add an optional `"Generate Photo Try-On"` action inside `VirtualTryOnAvatar` backed by an async job queue (`POST /tryon/jobs`, `GET /tryon/jobs/{id}`) running a diffusion VTON model (e.g., CatVTON / IDM-VTON) over the user's full-body/face photo and selected garment cutouts, caching generated looks in ImageKit.

13. **Travel Packing Lists & Capsule Gap Recommendations**
    - **Action:** Add a **Trip Planner** mode in `DiscoverScreen` / `CollectionsScreen`: input destination, trip duration, and occasion mix -> `OutfitRecommender` selects a minimal interchangeable capsule (maximizing outfit permutations per garment) and outputs a checkable packing list + gap insights (e.g., *"Add a neutral blazer to unlock 6 more Work outfits"*).

14. **Retailer URL / Share-Sheet Importer & Social Lookbook Sharing**
    - **Action:** Register an Android `ACTION_SEND` share target in `AndroidManifest.xml` so users can share product images/URLs from shopping apps straight into Lookbook's garment gating + review pipeline, and generate shareable lookbook cards (`FileProvider` image export / read-only web link) for friend feedback.

---

## 3. Replacement Startup Experience Rationale (R3)

### Why `"Get Started"` (`OnboardingScreen.kt`) Was Removed
The original launch flow routed unauthenticated users to `Routes.ONBOARDING` (`OnboardingScreen.kt`), a static marketing screen containing only a hero card and a `"Get Started"` button that pushed users into `LoginScreen.kt`. In consumer wardrobe apps, forcing a passive splash screen followed by mandatory account creation *before* showing any product utility creates severe Day-0 drop-off:
1. **Zero perceived value before friction:** Users could not see how Lookbook organizes garments, renders outfits, or tries looks on an avatar until completing signup + profile setup.
2. **Broken bottom-bar navigation loop:** As documented in `SPEC.md`, `AppScaffold.kt` previously checked `currentRoute == Routes.ONBOARDING` for the Home tab even though the bottom bar was hidden on Onboarding.

### How the Implemented "Immediate Value Capsule Studio" Works (`Routes.WARDROBE`)
Lookbook now launches directly into `Routes.WARDROBE` via `resolveStartDestination` (`Routes.kt:20-25`):
- **Signed-in users with complete profiles** land immediately on their personal Home shelf (`WardrobeScreen`) hydrated from `BackendRepository.fetchWardrobe()` (`MainActivity.kt:66-72`).
- **Signed-in users with incomplete profiles** route directly to `Routes.COMPLETE_PROFILE` (`MainActivity.kt:80-84, 194-198`) to finish measurements and face scan.
- **Signed-out users** land immediately in **Capsule Preview Mode** (`requireAuth = false` in `MainActivity.kt:135`):
  - **0-tap activation:** `WardrobeStore` (`WardrobeData.kt:14-60`) seeds `"guest"` with 4 curated capsule pieces (*Crisp Linen Shirt*, *Tailored Trousers*, *Chunky Knit Sweater*, *Classic Trench*), auto-equipped on `VirtualTryOnAvatar` via `defaultForWardrobe(storeItems)` (`WardrobeScreen.kt:129`). Users can tap cards to dress/undress the avatar and open `DiscoverScreen` to inspect live 100-point outfit scoring right away.
  - **Non-intrusive conversion:** A compact `StudioPreviewBanner` (`WardrobeScreen.kt:542-597`) invites users to `"Sign In"` (`Routes.LOGIN`) or `"Create Account"` (`Routes.BUILD_WARDROBE`) to digitize their own wardrobe.
  - **Strict per-user isolation preserved:** Tapping the `+` FAB (`wardrobe_add_fab`) while `sessionEmail == null` triggers `showGuestUploadPrompt` (`WardrobeScreen.kt:246-248, 447-476`), preventing guest uploads from leaking into signed-in accounts or hitting authenticated backend routes without a token. Signed-in shelves (`WardrobeStore.switchUser(email)`) still start empty (`emptyList()`) and sync exclusively from the authenticated user's Supabase rows.

---

## 4. Verified Remaining Unfinished Work Audit

Every item below was verified directly against the current files in `LookbookNative` and `LookbookBackend`.

### 4.1 `LookbookNative` Remaining Work

| Area | Verified Gap in Codebase | Affected Files & Symbols |
|---|---|---|
| **Offline Persistence & Sync** | `WardrobeStore` (`WardrobeData.kt:45-73`) uses an in-memory `mutableMapOf` (`userShelves`); `ImageCache` (`WardrobeData.kt:76-87`) is an in-memory LRU of 24 bitmaps. No Room database, DataStore, or WorkManager sync queue exists—offline items/edits/worn logs do not survive process death or sync on reconnect. | `data/WardrobeData.kt` (`WardrobeStore`, `ImageCache`), `app/build.gradle` (no `room-*` or `work-runtime-ktx`) |
| **Live Weather Signal** | Weather chip is hardcoded to `"68°F • Slightly Overcast"` with `onClick = {}`. `OutfitRecommender.recommend` accepts only `wardrobe`, `occasion`, and `vibe`. | `ui/screens/DiscoverScreen.kt:83-87`, `ai/OutfitRecommender.kt:33-38` |
| **Discover & Detail Image Rendering** | `DiscoverScreen` and `OutfitDetailScreen` render `painterResource(item.fallbackRes)` instead of `ImageCache` / Coil `AsyncImage(item.imageUri)`, so user-uploaded garments show the default shirt drawable on those screens. | `ui/screens/DiscoverScreen.kt:149-156`, `ui/screens/OutfitDetailScreen.kt:88-95, 132-137` |
| **Garment Detail / Edit / Delete UI** | `WardrobeScreen` inspect icon (`wardrobe_inspect_${item.id}`) calls `onItemClick(item.id)`, which `MainActivity` routes to `Routes.OUTFIT_DETAIL` ignoring `itemId`. `LookbookApi` lacks `@PATCH("wardrobe/{item_id}")` and `@DELETE("wardrobe/{item_id}")`. | `MainActivity.kt:128-131`, `ui/screens/WardrobeScreen.kt:412-417`, `data/BackendClient.kt` (`LookbookApi`) |
| **Saved Collections vs. Review Tab** | Bottom bar `"Review"` tab navigates to `Routes.COLLECTIONS`, which displays `LegacyReview` (static sage blazer) when `PendingUpload` is empty. No saved lookbooks or outfit collections exist. | `ui/components/AppScaffold.kt:84-89`, `ui/screens/CollectionsScreen.kt:85-89, 327-373` |
| **Worn History / Calendar & Analytics** | `OutfitDetailScreen` calls `BackendRepository.logWorn(outfit)` without checking its `Boolean` return value or showing confirmation/error. `GET /outfits/history` is not wired in `LookbookApi`, and no Calendar or CPW analytics screen exists. | `ui/screens/OutfitDetailScreen.kt:148-157`, `data/BackendClient.kt:409-424` |
| **Garment Metadata Inputs** | `ClothingItem` defines `brand` and `size`, but `CollectionsScreen` has no UI fields for them (`brand = ""`, `size = ""`), and `ClothingModels.kt` lacks `price`, `season`, and `material`. | `data/ClothingModels.kt:42-55`, `ui/screens/CollectionsScreen.kt:216-225` |
| **Background Removal & Full On-Device CNN** | Uploaded garments retain full background; `ImageTagger.analyzeWithAssets` only runs `LiteWearableMLP` (32×32 128-feature MLP) for binary `isWearable` while `suggestCategory` remains an aspect-ratio/denim heuristic (`UNKNOWN` for most garments). | `ai/ImageTagger.kt:124-158, 713-726`, `data/BackendClient.kt:314-322` |
| **On-Device Model Packaging & CI** | `app/src/main/assets/garment_classifier_lite.json` (149,348 bytes; held-out test accuracy `0.9132`, `non_clothing_fpr = 0.0681`, `dress_recall = 0.9354`) is **generated and verified** in the workspace. Remaining work: upgrade the offline 128-dim `LiteWearableMLP` to a TFLite/LiteRT CNN for multi-class category prediction and automate retraining/asset verification in CI. | `ai/ImageTagger.kt:30, 85-97`, `app/src/main/assets/garment_classifier_lite.json`, `LookbookBackend/scripts/train_garment_classifier.py:46` |
| **Release Build, ProGuard & Security** | `app/build.gradle` has `minifyEnabled = false`, no `signingConfigs`, and hardcoded `BACKEND_BASE_URL`; `proguard-rules.pro` lacks Gson/Retrofit DTO keep rules; `AndroidManifest.xml` has global `usesCleartextTraffic="true"` and `allowBackup="true"`; `Session.kt` stores local passwords with unsalted `sha256(password)` in plain `SharedPreferences("lookbook_users")`. | `app/build.gradle:22-30`, `app/proguard-rules.pro:1-3`, `AndroidManifest.xml:16-21`, `data/Session.kt:198-210` |
| **Auth Token Refresh & `PATCH /users/me`** | `BackendRepository.bearerToken()` calls `getIdToken(false)` with no `401` retry using `getIdToken(true)`; `BackendRepository.syncUser` calls `POST /users/sync` rather than `PATCH /users/me`; `currentFacePhoto` is local-only and not synced to cloud. | `data/BackendClient.kt:220-245`, `data/Session.kt:121-160` |

### 4.2 `LookbookBackend` Remaining Work

| Area | Verified Gap in Codebase | Affected Files & Symbols |
|---|---|---|
| **Model Artifact Versioning & Registry** | `app/ml/artifacts/garment_classifier.pt` (4,438,887 bytes), `garment_classifier_meta.json`, and `reports/garment_eval_metrics.json` (19,114 total samples / 2,868 held-out test: accuracy `0.9997`, precision `1.0`, recall `0.9993`, `non_clothing_fpr = 0.0`, `dress_recall = 1.0`, category accuracy `0.906`) are **generated and verified** in the workspace. Remaining work: track/bundle binary `.pt`/ONNX weights via Git LFS, Docker image bake, or artifact registry for reproducible CI/CD releases. | `app/services/garment_classifier.py:76-79`, `app/core/config.py:43-44`, `reports/garment_eval_metrics.json`, `scripts/train_garment_classifier.py`, `scripts/evaluate_garment_classifier.py` |
| **Vercel Serverless Bundle Size & Cold Starts** | `vercel.json` deploys `app/main.py` via `@vercel/python`, while `requirements.txt` includes `torch>=2.5.0` and `torchvision>=0.20.0`, which exceed Vercel's 250 MB unzipped serverless function limit and cause multi-second cold starts. Needs ONNX Runtime (`onnxruntime`) export or containerized hosting (Cloud Run / Fly.io). | `vercel.json`, `requirements.txt:12-13`, `app/services/garment_classifier.py:11, 95` |
| **Async Event-Loop Blocking** | `async def analyze_garment` calls synchronous `httpx.post` (`_analyze_with_gemini`) and synchronous PyTorch inference; `async def upload_image` calls synchronous `imagekit.upload_file`, blocking FastAPI's asyncio event loop under concurrent traffic. | `app/api/media.py:96, 123, 162, 209, 233` |
| **Background Removal & Avatar Cloud Persistence** | `POST /media/upload` stores raw uploaded image bytes without foreground segmentation; `public.users` (`sql/001_init.sql`) and `UserSyncRequest`/`UserProfileResponse` (`models.py`) lack an `avatar_url` column for syncing the user's face portrait across devices. | `app/api/media.py:95-131`, `sql/001_init.sql:7-19`, `app/schemas/models.py:63-92` |
| **Collections, Weather & Analytics Endpoints** | No `saved_collections` table or `/collections` router; `RecommendationRequest` lacks weather/temperature context (`ai_recommender.py` ignores weather); no analytics/CPW aggregation endpoint and no `purchase_price`/`seasons` columns in `public.wardrobe_items`. | `sql/001_init.sql:40-84`, `app/api/recommendations.py:14-18`, `app/services/ai_recommender.py:34-91` |
| **API Security, Rate Limiting & Observability** | `app/main.py` has no `CORSMiddleware`, no rate limiting (e.g., on `/media/analyze-garment`, `/media/upload`, `/recommendations`), no structured request/error logging middleware, and no `/health` deep dependency check or CI/CD pipeline (`.github/workflows`). | `app/main.py:17-39` |
| **Database Migrations & CI** | Schema exists only as a manual idempotent script (`sql/001_init.sql`) with no Alembic/Supabase CLI migration versioning and no automated CI running `pytest` + Gradle tests. | `sql/001_init.sql` |

---

## 5. Recommended Next Execution Order

1. **Immediate (Before Public Beta):** Fix `DiscoverScreen` / `OutfitDetailScreen` image loading via shared `StoreImage`; migrate backend inference from PyTorch to ONNX Runtime (or bake the verified `garment_classifier.pt` / `garment_classifier_meta.json` artifacts into a Dockerized Cloud Run/Fly.io image) and convert blocking calls in `app/api/media.py` to `httpx.AsyncClient` / threadpool offload; add ProGuard keep rules and debug/release `BuildConfig` separation; automate CI checks for `garment_eval_metrics.json` and `garment_classifier_lite.json`.
2. **Milestone Next (Core Retention):** Implement Room offline persistence + `WorkManager` sync queue; add `GarmentDetailScreen` wired to `PATCH`/`DELETE /wardrobe/{id}`; replace `LegacyReview` on `Routes.COLLECTIONS` with Saved Lookbooks; wire live weather into `DiscoverScreen` and `OutfitRecommender`.
3. **Growth Milestone:** Add ML Kit / ONNX background removal for garment cutouts, `GET /outfits/history` calendar + Cost-Per-Wear analytics, on-device TFLite multi-class garment tagging, and async VTON image generation.
