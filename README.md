# LOOKBOOK — AI Fashion & Wardrobe (Android)

**LOOKBOOK** is a native Android fashion and digital-wardrobe application built with **Kotlin** and **Jetpack Compose**, backed by a **FastAPI** server (`LookbookBackend/`), **Firebase Authentication**, **Supabase** (Postgres), **ImageKit** (media CDN), and **AI-powered outfit recommendations** (Gemini / OpenAI / Claude with on-device rule-based fallback).

> Documentation language: **English**. The existing docs and all code comments are written in English.

---

## App Features

### 1. Authentication & Two-Step Profile Setup
- **Firebase Email/Password & Google Sign-In:** Sign up or log in using Email/Password or **Continue with Google** (Android Credential Manager + Firebase Auth).
- **Complete Your Profile (`CompleteProfileScreen`):** After creating an account or signing in with Google for the first time, users enter their **Full Name**, **Height (cm)**, **Weight (kg)**, **Style preference** (`Minimalist & Neutral`, `Smart Casual`, `Streetwear`, `Cozy`), and complete a **Face Colour Scan** (camera or gallery photo → skin-tone label + hex).
- **Per-User Isolation:** Every user's profile, wardrobe, and worn history are isolated by their Firebase UID / normalized email.

### 2. Automated Wardrobe Digitization
- **Camera & Gallery Import:** Capture a garment photo with the camera or pick one from the gallery from the **Wardrobe** screen.
- **On-Device Auto-Tagging (`ImageTagger`):** Automatically detects dominant **Colour**, **Pattern** (Solid, Striped, Checked, Floral, Graphic, Denim), and **Category** with confidence scores and a human-readable explanation.
- **Tag Review & Cloud Storage (`CollectionsScreen`):** Review or edit the garment's name, category, colour, pattern, formality, and vibe, then save. Photos are uploaded to **ImageKit** (`/lookbook/{firebase_uid}/`) and metadata is persisted in **Supabase** (`wardrobe_items`), with offline local caching in `WardrobeStore`.

### 3. Explainable AI Outfit Recommendations
- **Occasion & Vibe Filtering (`DiscoverScreen`):** Filter outfits by **Occasion** (`Work`, `Casual`, `Weekend`, `Formal`, `Evening`) and optional **Vibe** (`Minimalist`, `Smart`, `Streetwear`, `Cozy`).
- **AI + Rule-Based Scoring:** Calls the FastAPI `POST /recommendations` endpoint (powered by **Gemini**, **OpenAI**, or **Anthropic**, avoiding recently worn outfits) and seamlessly falls back to the on-device `OutfitRecommender` when offline.
- **Transparent Score Breakdown (`OutfitDetailScreen`):** Every recommended outfit displays a 100-point breakdown (**Completeness /40**, **Colour Harmony /20**, **Formality Fit /25**, **Vibe Match /15**) and bulleted **"Why this works"** explanations.

### 4. Worn-Outfit History & Theme Support
- **Log as Worn Today:** Records the selected outfit (`outfit_id`, `item_ids`, `occasion`, `worn_date`) to **Supabase** (`worn_logs`) via `POST /outfits/log-worn`.
- **Light & Dark Mode:** Full Material 3 Light and Dark themes with Playfair Display headings and Inter body typography.

---

## Do Not Change

These are hard constraints the current code relies on. Each entry states **why** it matters so a future agent can decide whether the constraint still applies.

1. **Package identity `com.lookbook.app`.** Set in `LookbookNative/app/build.gradle` (`namespace`, `applicationId`), `AndroidManifest.xml` (`.MainActivity`), and referenced by the Firebase setup comments in `data/Session.kt`. Changing it breaks the launcher activity, manifest resolution, and any future `google-services.json`.
2. **Route string values in `ui/navigation/Routes.kt`:** `onboarding`, `wardrobe`, `collections`, `discover`, `outfit_detail`, `outfit_detail/{outfitId}`, `login`, `build_wardrobe`. `MainActivity.kt` registers these exact strings and `ui/components/AppScaffold.kt` compares `currentRoute` against them. Renaming one without updating every call site breaks navigation and tab selection.
3. **Navigation argument name `outfitId`.** Used by `navArgument("outfitId")` and `backStackEntry.arguments?.getString("outfitId")` in `MainActivity.kt`, and built by `Routes.outfitDetail(outfitId)`. Renaming it makes `OutfitDetailScreen` fall back to the top Work outfit instead of the tapped one.
4. **`ScoreBreakdown` shape and point budgets:** `completeness` /40, `colour` /20, `formality` /25, `vibe` /15; `total` is their sum. The labels appear in `ui/screens/OutfitDetailScreen.kt` (`ScoreBar`) and `ui/screens/DiscoverScreen.kt`, and `OutfitRecommenderTest` asserts totals. Change weights only by updating the UI denominators and tests together.
5. **Completeness base values:** 30 for a Top+Bottom pair or a standalone Dress, +5 for an Outerwear layer, +5 for Shoes, capped at 40. These exact numbers are asserted by `OutfitRecommenderTest`.
6. **`ClothingItem` fields and enum semantics:** `Category`, `ColourFamily` (including `isNeutral`), `Pattern`, `Formality` (levels 1/3/5), `Vibe`, `Occasion` (target formality 2–5), and `ClothingItem` itself in `data/ClothingModels.kt`. `OutfitRecommender` matches colour **constant names** as strings (`harmonyPairs`, `neutral()`), so renaming enum constants changes scoring. UI displays the `.label` values.
7. **`AutoTags` contract:** `category`, `categoryConfidence`, `colour`, `colourConfidence`, `pattern`, `patternConfidence`, `explanation`. `ImageTagger.analyze()` produces it and `CollectionsScreen` reads every field. A replacement classifier must preserve this type.
8. **`WardrobeStore` API and shelf behaviour:** `items: StateFlow<List<ClothingItem>>`, `add(item)`, `switchUser(email)`, `count()`. `WardrobeScreen`, `DiscoverScreen`, `OutfitDetailScreen`, and `UserProfileTest` depend on it. Shelves are keyed by normalized email; `guest` is seeded with 4 sample items; new accounts start empty.
9. **`PendingUpload` handoff contract:** `imageUri`, `bitmap`, `tags`, `clear()`. `WardrobeScreen` fills it, `CollectionsScreen` consumes it, and both save and discard paths must call `clear()` to avoid a stale upload.
10. **`RecommendationSession.lastResults`:** `DiscoverScreen` writes the ranked list; `OutfitDetailScreen` reads it by id. Removing this singleton breaks detail lookup after navigation because `ScoredOutfit` is computed, not stored.
11. **Auth storage contract in `AuthSession`:** `SharedPreferences` file `lookbook_users`, keys `last_email` and `user_<normalizeEmail(email)>`, JSON fields `name,email,height,weight,faceLabel,faceHex,style,pass,google`. Passwords are SHA-256 hex. Changing `normalizeEmail()` (trim + lowercase) or these keys invalidates existing local accounts and shelf lookup.
12. **Brand theme values:** primary `#486730`, primary container `#87A96B`, on-primary container `#213D0B`, light surface `#FAF9F6`, dark surface `#181816`, card cream `#F5F5DC`, card dark `#22221F`; fonts Inter (body) and Playfair Display (headings). Mirrored in `ui/theme/Theme.kt`, `res/values/colors.xml`, and the Android theme. The design intentionally mirrors `app.html`.
13. **Bundled resource names:** drawables `hero_bg`, `sage_green_blazer`, `crisp_linen_shirt`, `tailored_trousers`, `chunky_knit_sweater`, `classic_trench`; fonts `inter_regular`, `inter_medium`, `inter_semibold`, `playfairdisplay_regular`, `playfairdisplay_medium`, `playfairdisplay_semibold`. `seedStore()`, `OnboardingScreen`, `CollectionsScreen`, and `Theme.kt` reference these by name.
14. **Build toolchain:** `minSdk 26`, `compileSdk/targetSdk 36`, JVM 17, Kotlin 2.0.21, Android Gradle Plugin 8.13.0, Gradle 8.14.3, Compose BOM 2024.10.00, Navigation Compose 2.8.5. These versions are wired together in the wrapper, root `build.gradle`, and `app/build.gradle`; change them as a set.
15. **`local.properties` is machine-specific.** It contains `sdk.dir` and is gitignored. Do not commit it and do not hardcode its path in source.
16. **`Theme.Lookbook` style name** in `res/values/themes.xml` is referenced by `AndroidManifest.xml`. Rename both or neither.

---

## 1. Status Snapshot

**Working now (verified in this codebase):**

- 8 Compose screens: Onboarding, Login, BuildWardrobe (Account Creation), CompleteProfile, Wardrobe, Collections, Discover, OutfitDetail.
- Navigation with `NavHost` and a parameterized detail route (`outfit_detail/{outfitId}`).
- Firebase Authentication (Email/Password + Google Sign-In via Credential Manager) with local `SharedPreferences` fallback and per-email wardrobe shelves.
- FastAPI backend (`LookbookBackend/`) integrating **Firebase Admin** token verification, **Supabase** Postgres (`users`, `wardrobe_items`, `worn_logs`), **ImageKit** media uploads, and **Gemini / OpenAI / Anthropic** outfit recommendations.
- On-device image tagging for colour, pattern, and category, plus review-and-correct flow.
- Explainable outfit ranking with four score components (`/40`, `/20`, `/25`, `/15`) and human-readable reasons.
- Worn-outfit logging (`POST /outfits/log-worn`).
- Unit tests passing on both Android (`:app:testDebugUnitTest`) and FastAPI (`pytest`).

**Partially done / future improvements:**

- Category/pattern tagging uses a heuristic on-device baseline (`ImageTagger`), not a trained ML vision model.
- Weather chip (`68°F • Slightly Overcast`) is currently static; no weather API is connected yet.
- The "Saved" bottom tab opens `Collections`; with no pending upload it shows the `LegacyReview` fallback.
- The bottom-bar Home item checks `Routes.ONBOARDING` for selection, but the bar is hidden on Onboarding.

---

## 2. Setup and Run

### Prerequisites

- JDK 17.
- Android SDK with `compileSdk 36` installed.
- Android Studio (recommended) or the Gradle wrapper.
- A valid `LookbookNative/local.properties` containing `sdk.dir=...`, or `ANDROID_HOME`/`ANDROID_SDK_ROOT` set.
- No Node.js, npm, or web toolchain is required. The Gradle wrapper downloads Gradle 8.14.3 on first run.

### Commands

From the repository root:

```powershell
cd LookbookNative

# Compile Kotlin only
.\gradlew.bat :app:compileDebugKotlin

# Run all JVM unit tests
.\gradlew.bat :app:testDebugUnitTest

# Build the debug APK
.\gradlew.bat :app:assembleDebug
# Output: app/build/outputs/apk/debug/app-debug.apk
```

If you are already inside `LookbookNative/`, skip the `cd` and run the `.\gradlew.bat` commands directly.

### Android Studio

1. `File > Open` and select the `LookbookNative` folder.
2. Let Gradle sync.
3. Run the `app` configuration on an emulator/device with API 34+ recommended (`minSdk` is 26).
4. Open any file under `ui/screens/` in Split/Design view to use the Light/Dark `@Preview` variants. `MainActivity.kt` exposes `LookbookAppPreviewLight`.

---

## 3. Project Structure

```text
open code/                              # repository root
├── README.md                           # authoritative project README (mirrored by this file)
├── app.html                            # original single-page web prototype; reference only, not built
├── PROJECT_DOCS.md                     # older Capacitor plan; stale (see Open Questions)
├── Mini_Project_8Slides.pptx           # presentation deliverable
├── Mini_Project_Review-I.pptx          # presentation deliverable
└── LookbookNative/                     # the actual Android application
    ├── build.gradle                    # root build script: AGP 8.13.0, Kotlin 2.0.21, Compose compiler plugin
    ├── settings.gradle                 # repositories + `include(":app")`
    ├── gradle.properties               # AndroidX, 2 GB JVM args, official Kotlin style
    ├── gradle/wrapper/                 # Gradle wrapper (distribution 8.14.3)
    ├── gradlew, gradlew.bat            # wrapper scripts
    ├── local.properties                # machine-specific SDK path; gitignored
    ├── .gitignore                      # build/IDE/local config exclusions
    ├── README.md                       # full project README (this file; mirrors the root copy)
    ├── README-ANDROID-STUDIO.md        # older Android Studio notes; partly stale
    ├── TECHNOLOGY_AND_WORKFLOW.md      # older technology/workflow notes; partly stale
    └── app/
        ├── build.gradle                # module config: com.lookbook.app, SDK 36, dependencies
        ├── proguard-rules.pro          # keeps annotations/signatures for Compose readability
        └── src/
            ├── main/
            │   ├── AndroidManifest.xml # CAMERA + media permissions, MainActivity, Theme.Lookbook
            │   ├── java/com/lookbook/app/
            │   │   ├── MainActivity.kt          # entry point, auth restore, NavHost, preview
            │   │   ├── ai/
            │   │   │   ├── ImageTagger.kt       # colour/pattern/category + face colour tagging
            │   │   │   └── OutfitRecommender.kt # candidate generation, 4-rule scoring, reasons
            │   │   ├── data/
            │   │   │   ├── ClothingModels.kt    # enums + ClothingItem, AutoTags, ScoreBreakdown, ScoredOutfit
            │   │   │   ├── WardrobeData.kt      # WardrobeStore, ImageCache, PendingUpload, seed data
            │   │   │   ├── RecommendationSession.kt # last ranked results for detail lookup
            │   │   │   ├── Session.kt           # AuthSession: local accounts + SharedPreferences
            │   │   │   └── UserProfile.kt       # UserProfile + email/sign-up validation
            │   │   ├── ui/
            │   │   │   ├── navigation/Routes.kt # 8 route constants + outfitDetail() builder
            │   │   │   ├── components/AppScaffold.kt # top bar, theme toggle, bottom nav
            │   │   │   ├── theme/Theme.kt       # brand palette + Inter/Playfair typography
            │   │   │   └── screens/
            │   │   │       ├── OnboardingScreen.kt    # hero + Get Started
            │   │   │       ├── LoginScreen.kt         # email login + Google stub + sign-up link
            │   │   │       ├── BuildWardrobeScreen.kt # sign-up profile + face-colour scan
            │   │   │       ├── WardrobeScreen.kt      # home shelf, filters, camera/gallery FAB
            │   │   │       ├── CollectionsScreen.kt   # tag review/editor + LegacyReview fallback
            │   │   │       ├── DiscoverScreen.kt      # occasion/vibe filters + ranked cards
            │   │   │       └── OutfitDetailScreen.kt  # score bars, reasons, featured items
            │   ├── res/
            │   │   ├── drawable/                # 6 bundled JPGs used by seed data and screens
            │   │   ├── font/                    # 3 Inter + 3 Playfair Display TTFs
            │   │   └── values/                  # colors.xml, strings.xml, themes.xml
            └── test/java/com/lookbook/app/
                ├── ImageTaggerTest.kt           # 6 tests
                ├── OutfitRecommenderTest.kt     # 5 tests
                └── UserProfileTest.kt           # 5 tests
```

### Generated / local-only paths (do not commit)

- `LookbookNative/app/build/`, `LookbookNative/build/`, `LookbookNative/.gradle/`, `LookbookNative/.kotlin/`, `LookbookNative/.idea/` — build and IDE artifacts, all covered by `.gitignore`.
- `LookbookNative/local.properties` — machine-specific `sdk.dir`.
- `LookbookNative/app/build/outputs/apk/debug/app-debug.apk` — reproducible via `assembleDebug`.

---

## 4. Pipeline (Current State)

### Compact flow

```text
Process start
  → AuthSession.init() + AuthSession.restoreLast()
  → NavHost start: Wardrobe if a session was restored, else Onboarding
  → Onboarding "Get Started"
      → signed in? Wardrobe : Login
  → Login ⇄ BuildWardrobe (sign-up + profile)
  → Wardrobe (per-email shelf)
      → FAB → Camera or Gallery
      → ImageTagger.analyze(bitmap) → PendingUpload
  → Collections (review/edit tags)
      → Save → WardrobeStore.add(ClothingItem) → Wardrobe
  → Discover (Occasion + optional Vibe)
      → OutfitRecommender.recommend() → RecommendationSession.lastResults
      → tap card → OutfitDetail (score bars + reasons + items)
      → "Log as Worn Today" → Wardrobe (no history persisted)
  → Sign out → Login + guest shelf
```

### Numbered stages

1. **Process start and session restore — complete.**
   `MainActivity.onCreate()` calls `AuthSession.init(applicationContext)`, then `AuthSession.restoreLast()`, enables edge-to-edge, and calls `LookbookApp(startLoggedIn = loggedIn)`. `restoreLast()` reads the `last_email` key, loads the saved profile, sets `AuthSession.currentEmail`/`currentProfile`, and calls `WardrobeStore.switchUser(email)`.

2. **App shell and navigation — complete, with one UI caveat.**
   `LookbookApp` owns `darkTheme`, `rememberNavController()`, and `AppScaffold`. `AppScaffold` always renders the top app bar (`LOOKBOOK`, theme toggle, profile button) and renders the bottom navigation only on `wardrobe`, `discover`, and `collections`. Caveat: the Home item compares `currentRoute == Routes.ONBOARDING`, but the bar is hidden on Onboarding, so Home is never highlighted.

3. **Auth gate — complete.**
   The start destination is `wardrobe` when a session was restored, otherwise `onboarding`. Onboarding's `onGetStarted` goes to `wardrobe` if `AuthSession.currentEmail.value != null`, otherwise to `login`. After login/sign-up the back stack pops Onboarding so it is not shown again.

4. **Sign-up and profile creation — complete.**
   `BuildWardrobeScreen` collects name, email, password, height (cm), weight (kg), style (fixed to `"Minimalist & Neutral"`), and a face-colour scan. The face scan uses `TakePicturePreview` (after requesting `CAMERA`) or `GetContent("image/*")`, then `ImageTagger.estimateFaceColour(bitmap)` returns a skin-tone label and hex value. `validateSignup(...)` enforces name length, email shape, password ≥ 6, height 100–250 cm, weight 25–300 kg, and a non-blank face hex. `AuthSession.signUp(profile, password)` rejects duplicates, writes a JSON document to `SharedPreferences`, stores `sha256(password)`, sets the current session, and calls `WardrobeStore.switchUser(email)`; a new email gets an empty shelf.

5. **Login — complete for email/password; partial for Google.**
   `LoginScreen` requires an email containing `@` and `.` and a password of at least 6 characters. `AuthSession.signIn(email, password)` normalizes the email, loads the saved profile, rejects a Google-only account, compares the SHA-256 hash, writes `last_email`, sets the session, and switches the shelf. The "Continue with Google" button calls `onGoogle` (wired to `{}` in `MainActivity`) and displays a Firebase setup note.

6. **Wardrobe (home shelf) — complete, with persistence caveat.**
   `WardrobeScreen` requires authentication (`requireAuth = true`) and collects `WardrobeStore.items`. Category chips are built from `Category.entries` excluding `UNKNOWN`, so the visible chips are All, Tops, Bottoms, Outerwear, Dresses, Shoes. The FAB opens an `AlertDialog` with Camera and Gallery. Camera requests `android.permission.CAMERA` and uses `TakePicturePreview`; Gallery uses `GetContent("image/*")` and decodes with `inSampleSize = 2`. Both paths call `ImageTagger.analyze(bitmap)`, fill `PendingUpload`, and call `onReviewUpload()` (navigate to Collections). Gallery also stores the `content://` URI in `PendingUpload.imageUri`.

7. **On-device tagging — complete baseline; not an ML classifier.**
   `ImageTagger.analyze(bitmap)` downscales to 32×32, averages the centre 16×16 pixels, converts RGB to HSV, and buckets the colour into `ColourFamily` with a confidence. It downscales to 48×48, computes horizontal/vertical edge rates plus hue diversity, and classifies `Pattern` as Solid, Striped, Checked, Denim, Floral, or Graphic with a confidence. `suggestCategory(colour, pattern, aspectRatio)` returns Bottoms for denim, Dresses for very tall/floral-tall images, Outerwear for wide images, and otherwise `UNKNOWN` at 0.30 confidence. The returned `AutoTags.explanation` is shown on the review screen.

8. **Review, correct, and save — complete.**
   `CollectionsScreen` reads `PendingUpload`. When an upload exists, it shows the preview, the AI explanation, and editable chips for name, category, colour, pattern, formality, and vibe. Each attribute chip header shows the AI label and confidence. Save is enabled only when the name is non-blank and both category and colour are not `UNKNOWN`. On save it builds a `ClothingItem` with `id = System.currentTimeMillis().toString()`, caches a camera bitmap in `ImageCache`, calls `WardrobeStore.add(item)`, calls `PendingUpload.clear()`, and navigates to Wardrobe. If there is no pending upload, it renders `LegacyReview`, a static sample review card with a "Go to Wardrobe" action.

9. **Recommendation — complete.**
   `DiscoverScreen` defaults to `Occasion.WORK` and an optional `Vibe` (`null` means Any). On any change of wardrobe, occasion, or vibe, it calls `OutfitRecommender.recommend(wardrobe, occasion, vibe)`, stores the list in `RecommendationSession.lastResults`, and renders up to 5 cards. Each card shows `matchPercent`, the item names and colours, the occasion, and an expandable "Why this works" section containing the score split and every string in `whyItWorks`. The weather chip is static.

10. **Outfit detail — complete UI; partial behaviour.**
    `OutfitDetailScreen` looks up `RecommendationSession.lastResults.find { it.id == outfitId }`. If the id is missing or unknown it falls back to `OutfitRecommender.recommend(wardrobe, Occasion.WORK).firstOrNull()`. It shows the first item as the hero image, `ScoreBar` progress for Completeness /40, Colour harmony /20, Formality fit /25, and Vibe match /15, all `whyItWorks` bullets, every featured item with category/colour/pattern/formality, and a "Log as Worn Today" button that only navigates back to Wardrobe.

11. **Sign out — complete.**
    On the Wardrobe screen, `AuthSession.signOut()` clears `last_email`, `currentEmail`, and `currentProfile`, calls `WardrobeStore.switchUser(null)` (guest shelf), and navigates to Login with the Wardrobe back stack popped.

### Recommendation scoring (exact rules)

- **Completeness /40:** base 30 for a Top+Bottom pair or a standalone Dress; +5 for an Outerwear layer; +5 for Shoes; capped at 40.
- **Colour /20:** a single distinct colour scores 18; all-neutral scores 20; a neutral anchor scores 16; a known harmony pair scores 17; anything else scores 10. Neutrals are `WHITE`, `BLACK`, `BEIGE`, `GREY`, `NAVY`.
- **Formality /25:** `25 - 6 × |averageFormality - occasion.targetFormality|`, floored at 4.
- **Vibe /15:** no vibe filter scores 10; otherwise 5 points per piece carrying the selected vibe, capped at 15.
- Results are sorted by `score.total` descending and limited to `maxResults` (default 5).

---

## 5. Complete vs Partial (Quick Reference)

| Area | State | Notes |
|---|---|---|
| 7 screens + navigation | Complete | `MainActivity.kt`, `Routes.kt`, `AppScaffold.kt` |
| Local sign-up/login | Complete | `Session.kt`, `UserProfile.kt`; SHA-256 + `SharedPreferences` |
| Google sign-in | Partial | UI stub; Firebase not configured |
| Face-colour scan | Complete baseline | `ImageTagger.estimateFaceColour()`; centre-average, not face-mesh |
| Camera/gallery capture | Complete | `WardrobeScreen`; camera bitmap is memory-only |
| On-device tagging | Complete baseline | `ImageTagger`; category often `UNKNOWN` |
| Review/edit/save | Complete | `CollectionsScreen` + `WardrobeStore` |
| Wardrobe persistence | Partial | In-memory `StateFlow`; resets on process death |
| Recommendation engine | Complete | `OutfitRecommender`; 4 rules + explanations |
| Recommendation surfaces | Complete | `DiscoverScreen`, `OutfitDetailScreen` |
| Weather signal | Partial | Static chip; no API |
| "Log as Worn" history | Partial | Button navigates only; nothing is stored |
| Saved/Collections tab | Partial | Review screen when upload exists; static fallback otherwise |
| Unit tests | Complete | 16 tests, 0 failures |
| Build | Complete | `assembleDebug` produces an APK |

---

## 6. Next Steps (Priority Order)

These are **suggestions derived from the codebase**, not confirmed product requirements unless stated by the project itself.

1. **Persist the wardrobe and images.** Migrate `WardrobeStore` from in-memory `MutableStateFlow` to Room + DataStore, copy gallery `content://` images and camera bitmaps into app storage, and keep the existing `ClothingItem` and `WardrobeStore` API so the UI contracts do not change.
2. **Fix the bottom navigation and the "Saved" tab.** Make the Home item selection consistent (the bar is hidden on Onboarding), and decide whether the Collection tab is a real collections browser or the review screen. The current `LegacyReview` fallback is misleading when no upload is pending.
3. **Implement worn-history.** Make "Log as Worn Today" write an outfit id + date to a new store, and surface recent wears on Wardrobe or Discover.
4. **Replace the static weather chip with a weather API** and feed temperature/conditions into `OutfitRecommender` as a fifth scoring signal while keeping the four current score fields unless the UI and tests are updated together.
5. **Add a real on-device classifier behind the existing seams.** Replace the bodies of `ImageTagger.suggestCategory()` and, if desired, `detectPattern()` with a TFLite/ML Kit fashion classifier, preserving the `AutoTags` contract and confidence fields.
6. **Replace mock Google sign-in and local auth** with Firebase Auth/backend behind `AuthSession.signUp`/`signIn`, or hide the Google UI until it works.
7. **Add wardrobe management:** edit/delete/search, image downscaling/compression, and a persistent image cache. `ImageCache` is capped at 24 entries and is memory-only.
8. **Harden for release:** accessibility labels and focus order, loading/error states, release signing, `minifyEnabled`, and app icon/splash configuration.
9. **Consolidate stale documentation** (`PROJECT_DOCS.md`, `TECHNOLOGY_AND_WORKFLOW.md`, `README-ANDROID-STUDIO.md`) after confirming which files should remain. The root `README.md` is authoritative.
10. **Clarify the legacy root assets.** Decide whether `app.html` and the `.pptx` decks stay in the repository, move to a `docs/` or `archive/` folder, or are removed.

---

## 7. Removed Files and Code

All removals below were verified with repository-wide search and followed by a successful build and test run.

| Removed | Location | Reason |
|---|---|---|
| `package-lock.json` | repository root | Empty 88-byte lockfile (`{"packages":{}}`) with no `package.json` anywhere and no Node tooling in the Gradle build. |
| `Mini_Project_Review-I_backup.pptx` | repository root | Older backup copy of `Mini_Project_Review-I.pptx` (different size and date). Explicit backup file, not referenced by the app or build. |
| `WardrobeItem`, `OutfitRecommendation`, `sampleWardrobe`, `sampleOutfits`, `filterChips` | `LookbookNative/app/src/main/java/com/lookbook/app/data/WardrobeData.kt` | Unreferenced legacy preview models and sample lists. Grep found no imports/usages; all screens now use `ClothingItem`/`WardrobeStore`. |
| Unused imports `Color`, `ImageVector`, `Icons`, `Icons.Filled.Checkroom`, `Icons.Filled.DryCleaning`, `Icons.Filled.Iron`, `Icons.Filled.Style` | same `WardrobeData.kt` | Only used by the removed legacy models. |
| `AuthSession.updateFace(label, hex)` | `LookbookNative/app/src/main/java/com/lookbook/app/data/Session.kt` | Public function with no callers. Face data is written only during sign-up; no post-sign-up profile editor exists. |
| Short pointer stub in `LookbookNative/README.md` | `LookbookNative/README.md` | Replaced by this full project README; the root and native copies are kept in sync manually. |

**Verification after removal:**

```text
.\gradlew.bat :app:compileDebugKotlin :app:testDebugUnitTest
BUILD SUCCESSFUL
ImageTaggerTest 6/6 passed
OutfitRecommenderTest 5/5 passed
UserProfileTest 5/5 passed
Total: 16 tests, 0 failures
```

**Generated files intentionally not removed** (they are gitignored and/or reproducible): `LookbookNative/app/build/`, `LookbookNative/build/`, `LookbookNative/.gradle/`, `LookbookNative/.kotlin/`, `LookbookNative/.idea/`, and `LookbookNative/local.properties`. The debug APK at `LookbookNative/app/build/outputs/apk/debug/app-debug.apk` is reproducible with `:app:assembleDebug`.

---

## 8. Open Questions

1. **`PROJECT_DOCS.md`** describes a `lookbook/` Capacitor project (Tailwind build, `www/`, iOS/Android wrapper) that does not exist in this workspace. It is stale. Should it be deleted, archived, or rewritten?
2. **`LookbookNative/TECHNOLOGY_AND_WORKFLOW.md`** and **`LookbookNative/README-ANDROID-STUDIO.md`** overlap with this README and contain stale statements (for example, test counts of 3 and 11 versus the current 16, and "placeholder icons" while screens now use real drawables). Should they be retired?
3. **`app.html`** is the original web prototype (Tailwind CDN, external image URLs). It is not built or referenced by Gradle. Keep it as a design reference or archive it?
4. **Presentation decks** `Mini_Project_8Slides.pptx` and `Mini_Project_Review-I.pptx` are deliverables, not source. Keep them at the repository root?
5. **`LookbookNative/.git`** is in an unusual snapshot state: tracked source files are staged as deleted while copies exist as untracked files. Which directory is intended to be the Git repository root, and should the root workspace be a repository?
6. **"Log as Worn Today"** currently loses data. Should it persist history, or be removed from the UI until the feature exists?
7. **"Saved" bottom tab** currently routes to `Collections`, which is a review screen. Should it become a true collections feature, be relabeled, or be removed?
8. **Google sign-in** is visible but does nothing until Firebase is configured. Hide it, disable it with an explanation, or implement it?
9. **Camera-captured items** store only an in-memory `ImageCache` bitmap and no durable URI. After process death they fall back to the default drawable. Should camera captures be written to app storage as part of the persistence work?
