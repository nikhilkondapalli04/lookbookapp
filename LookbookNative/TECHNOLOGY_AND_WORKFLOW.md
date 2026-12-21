# LOOKBOOK Native — Technology, Workflow & Build History

## 1. What this app is

LOOKBOOK Native (`LookbookNative/`) is a **native Android app** that implements two objectives:

- **Objective 1 — Automated Wardrobe Digitization:** the user uploads a clothing photo,
  the app auto-identifies attributes (category, colour, pattern), the user reviews/corrects
  them, and the item is stored in a structured digital wardrobe.
- **Objective 2 — Explainable Outfit Recommendation:** a rule-based engine generates outfit
  combinations from the user's own wardrobe, ranks them for a chosen occasion + vibe, and
  explains every score (colour compatibility, formality, completeness, vibe).

## 2. Technology used

| Layer | Technology | Why |
|---|---|---|
| Language | Kotlin (JVM 17) | Official Android language, null-safe, coroutines-ready |
| UI | Jetpack Compose + Material 3 | Declarative UI, theming, dark-mode support |
| Navigation | Navigation Compose (`navigation-compose:2.8.5`) | 7 routes mirroring the original `app.html` SPA |
| State | `StateFlow` + `collectAsState()` | Single source of truth (`WardrobeStore`), no extra deps |
| Image picking | Activity Result API (`GetContent`) via `activity-compose` | System gallery picker, no custom permission flow needed |
| Image analysis | `BitmapFactory` downsampling + HSV bucketing (on-device) | Zero network, zero model download; colour detection runs locally |
| Image rendering | `Image` + `asImageBitmap()` / `painterResource()` | Gallery URIs decoded to bitmaps; bundled samples from `res/drawable` |
| Fonts | Font resources (`res/font`: Inter, Playfair Display) wired into Material3 `Typography` | Matches the web prototype's Google Fonts |
| Persistence (current) | In-memory `StateFlow` store seeded with 4 samples | Offline-first; survives navigation, resets on process death (Room is the planned upgrade) |
| Build | Gradle 8 + Android Gradle Plugin 8.13, `compileSdk/targetSdk 36`, `minSdk 26` | Modern toolchain, adaptive icons, edge-to-edge |
| Tests | JUnit4 (`OutfitRecommenderTest`, 3 tests) | Pure-Kotlin recommender is fully unit-testable |

No ML model, no backend, and no new third-party SDKs were added — both objectives run
100% on-device with the dependencies already in `app/build.gradle`.

## 3. Project structure (files that matter)

```
LookbookNative/app/src/main/java/com/lookbook/app/
├── MainActivity.kt                  # NavHost with 7 routes + outfit_detail/{outfitId}
├── data/
│   ├── ClothingModels.kt            # Category, ColourFamily, Pattern, Formality,
│   │                                # Vibe, Occasion, ClothingItem, AutoTags,
│   │                                # ScoreBreakdown, ScoredOutfit
│   ├── WardrobeData.kt              # Legacy preview models + WardrobeStore
│   │                                # (StateFlow) + PendingUpload (upload handoff)
│   └── RecommendationSession.kt     # Holds last ranked list for detail lookup
├── ai/
│   ├── ImageTagger.kt               # Objective 1: Bitmap → AutoTags (colour real,
│   │                                # category/pattern stubbed with confidence)
│   └── OutfitRecommender.kt         # Objective 2: pure rule-based ranker
├── ui/screens/
│   ├── WardrobeScreen.kt            # Store grid + filter chips + digitize FAB
│   ├── CollectionsScreen.kt         # Tag review editor → Save to WardrobeStore
│   ├── DiscoverScreen.kt            # Occasion/vibe filters + ranked cards + reasons
│   ├── OutfitDetailScreen.kt        # Score bars + "Why this works" + item attributes
│   ├── OnboardingScreen.kt / LoginScreen.kt / BuildWardrobeScreen.kt
├── ui/components/AppScaffold.kt    # Top bar + bottom nav (4 main tabs)
└── ui/theme/Theme.kt                # Brand palette + Inter/Playfair typography
```

## 4. Workflow — Objective 1 (digitization)

```
Wardrobe (+) → Gallery picker → decode sampled Bitmap
      → ImageTagger.analyze(bitmap)
            ├── colour:  32px downscale → centre-crop average → HSV → bucket
            │            (White/Black/Grey/Beige/Navy/Green/Blue/Brown/Red/…)
            │            + confidence from saturation decisiveness
            ├── pattern: defaults to SOLID (user confirms)
            └── category: UNKNOWN @ 0.30 confidence (explicit user confirmation required)
      → PendingUpload(uri, tags) → Collections review screen
            ├── photo preview, editable name
            ├── chip pickers: Category / Colour / Pattern / Formality / Vibe
            ├── AI suggestion shown in each section header with confidence %
            └── Save (enabled only when name + category + colour are set)
                  → WardrobeStore.add(ClothingItem) → grid updates instantly
```

Swap-in point for a real classifier: replace the body of `ImageTagger.suggestCategory`
with an ML Kit / TFLite call. Contracts (`AutoTags`, `WardrobeStore`, review UI)
do not change.

## 5. Workflow — Objective 2 (recommendation)

```
Discover: pick Occasion (Work/Casual/Weekend/Formal/Evening, each with a
          formality target 2–5) + optional Vibe (Minimalist/Smart/Streetwear/Cozy)
      → OutfitRecommender.recommend(wardrobe, occasion, vibe)
            ├── candidate generation: every Top × Bottom pair,
            │   each optionally layered with every Outerwear piece
            ├── scoring (0–100, always sums its parts):
            │     Completeness /40  Top+Bottom = 30, +Outerwear layer = 40
            │     Colour       /20  all-neutral = 20, tonal = 18, known harmony
            │                       pair = 17, neutral anchor = 16, bold clash = 10
            │     Formality    /25  25 − 6 × |avg formality − occasion target| (min 4)
            │     Vibe         /15  5 pts per piece carrying the selected vibe tag
            │                       (10 neutral when no vibe filter)
            ├── each rule appends a human sentence to `whyItWorks`
            └── sort desc, take top 5 → RecommendationSession.lastResults
      → cards show % match; tap "Why this works" expands the score split + bullets
      → tap card → OutfitDetail shows progress bars per rule + item attributes
```

## 6. What was done from the start (build history)

1. **Web prototype (`app.html`, repo root):** 7-view vanilla SPA (Tailwind CDN,
   inline CSS/JS) — onboarding, wardrobe, collections, discover, outfit-detail,
   login, build-wardrobe.
2. **Hybrid track (`lookbook/`):** Capacitor wrapper — local Tailwind build,
   self-hosted fonts/images, 8 native plugins, platform configs. Preserved untouched.
3. **Native shell (`LookbookNative/`):** Kotlin + Compose port of all 7 screens with
   `@Preview` variants, `Routes` + `NavHost`, `AppScaffold`, brand theme, sample data.
4. **Completion pass:** copied 6 wardrobe photos to `res/drawable`, 6 brand fonts to
   `res/font` + `Typography`; parameterized detail route (`outfit_detail/{outfitId}`);
   added scroll safety to all form/detail screens; login validation (email format,
   min 6-char password, inline errors); camera/gallery permissions; FAB entry point.
5. **Objective 1 implementation:** `ClothingModels`, `WardrobeStore` + `PendingUpload`,
   `ImageTagger` (real HSV colour pipeline), review-editor `CollectionsScreen`,
   gallery-picker FAB in `WardrobeScreen`.
6. **Objective 2 implementation:** `OutfitRecommender` (4-rule scorer with explanations),
   filter-driven `DiscoverScreen` with expandable reasons, breakdown UI in
   `OutfitDetailScreen`, `RecommendationSession` for detail lookup,
   `OutfitRecommenderTest` (3 unit tests).
7. **Verification:** `:app:compileDebugKotlin` clean (zero warnings),
   `:app:testDebugUnitTest` 3/3 pass, `:app:assembleDebug` produces `app-debug.apk`.

## 7. How to run / verify

- Open `LookbookNative/` in Android Studio → let Gradle sync → Run `app` on a
  Pixel emulator (API 34+), or open any screen file in Split view for `@Preview`.
- Command line: `.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug`
- Try the flows: Wardrobe **+** → pick a photo → confirm tags → Save → see it in the
  grid; Discover → change Occasion/Vibe → expand "Why this works" → open detail.

## 8. Known limits & next steps

- Category/pattern tagging is a stub (UNKNOWN/SOLID + user confirm) — bundle a TFLite
  fashion classifier to make it fully automatic.
- Store is in-memory — migrate `WardrobeStore` to Room + DataStore for persistence.
- Weather is a static chip — feed a weather API into the recommender as a 5th signal.
- Auth is mock navigation — connect Firebase Auth / backend when available.
